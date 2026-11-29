package com.traderakshak.service;

import jakarta.persistence.EntityManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Finds and describes data-quality problems. It does not fix them.
 *
 * <p>That split is the whole design. The brief forbids automatically deleting unusual but
 * potentially valid market or financial values, and that is not timidity: a 40% single-day move
 * looks like bad data and is sometimes a real event, while a missing session looks like a gap
 * and is sometimes a stock that had not listed yet. Both need a person. So a detector's output
 * is a described issue with a recommended action, and the fixing goes through the manual
 * correction path with its validation, approval and audit trail.
 *
 * <p>Symbol predicates use {@code upper(coalesce(symbol,''))}, not {@code UPPER(TRIM(symbol))}.
 * That is not cosmetic: {@code idx_bmc_daily_usym_date} is built on the first form, and the
 * second does not match it. Measured on this database, the same single-row lookup runs in
 * 0.076 ms against the index and 3.594 ms without it - 47x slower, because it falls back to
 * scanning a whole trading day via the date index. Every reader in the application already
 * uses this form, which is why the index has that shape.
 *
 * <p>Grains were taken from the data rather than assumed, and getting them wrong produces
 * spectacular false alarms. Grouping candles by (symbol, trade_date) across ALL modes reports
 * 321,613 "duplicate groups" on this database - every one of them an intraday series with many
 * legitimate bars per day. The true grain is (symbol, trade_date) for DAILY and (symbol,
 * candle_time) for INTRADAY, and at those grains this database has none.
 */
@Service
public class DataQualityService {

    private static final Logger log = LoggerFactory.getLogger(DataQualityService.class);
    private static final DateTimeFormatter CODE_STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    /** Beyond this, a scan reports the count and a sample rather than filing thousands of rows. */
    private static final int MAX_ISSUE_ROWS_PER_TYPE = 500;

    private final EntityManager em;

    public DataQualityService(EntityManager em) {
        this.em = em;
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Severity and recommended action - pure, so they are testable
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * How confident is the detector that this is actually WRONG?
     *
     * <p>Severity is about certainty, not magnitude. An OHLC bar whose High is below its Low is
     * arithmetically impossible, so it is CRITICAL however small the numbers. A symbol missing
     * a handful of sessions is probably a listing or suspension, so it is LOW however many
     * symbols share the pattern. Ranking by magnitude instead would bury the impossible under
     * the merely unusual.
     */
    static String severityFor(String issueType, int occurrences) {
        switch (issueType == null ? "" : issueType) {
            // Arithmetically impossible: no market can produce these.
            case "INVALID_OHLC":
            case "INCORRECT_DATE":
                return "CRITICAL";
            // Two rows for one session means every reader silently picks one of them.
            case "DUPLICATE_RECORD":
                return "HIGH";
            // A figure with no publication date cannot be used point-in-time at all.
            case "MISSING_PUBLICATION_DATE":
            case "STATEMENT_BASIS_MISMATCH":
                return "HIGH";
            case "INSTRUMENT_MAPPING":
            case "FINANCIAL_PERIOD_MISMATCH":
            case "INCORRECT_UNITS":
                return "MEDIUM";
            case "SOURCE_MISMATCH":
                return "LOW";
            case "MISSING_SESSION":
            case "INCOMPLETE_HISTORY":
                // Many missing sessions across one symbol is more likely a fetch that never
                // covered it than a long suspension, so it earns attention - but it is still
                // not evidence of WRONG data, only of absent data.
                return occurrences >= 20 ? "MEDIUM" : "LOW";
            case "MISSING_TECHNICAL":
            case "MISSING_FUNDAMENTAL":
                return "MEDIUM";
            // A candle that arrived with a price but no volume is the worst kind of gap,
            // because the row LOOKS present. Every volume-dependent screen silently drops
            // those stocks: on the 2026-11-27 session, 23 stocks that had genuinely crossed
            // their base price were discarded before the volume, RSI or stochastic tests ran,
            // and the screen reported "no stock met the entry test" as though they had been
            // judged and failed.
            case "MISSING_VOLUME":
                return occurrences >= 10 ? "HIGH" : "MEDIUM";
            default:
                return "MEDIUM";
        }
    }

    /**
     * What should a person do about it?
     *
     * <p>Absent data is a fetching problem and routes to the recovery path that already exists;
     * wrong data is a correction problem and routes to the manual path with its approval. Those
     * are different machines and sending an issue to the wrong one wastes the reviewer's time.
     */
    static String actionFor(String issueType) {
        switch (issueType == null ? "" : issueType) {
            case "MISSING_SESSION":
            case "INCOMPLETE_HISTORY":
            case "MISSING_TECHNICAL":
                // Absent, not wrong: ask the provider again before asking a human to type it.
                return "FETCH_REMAINING";
            case "MISSING_FUNDAMENTAL":
            case "MISSING_PUBLICATION_DATE":
                return "CORRECT_MANUALLY";
            // Re-fetch rather than hand-type: the provider has the volume, the row just
            // arrived without it.
            case "MISSING_VOLUME":
                return "FETCH_REMAINING";
            case "INVALID_OHLC":
            case "INCORRECT_DATE":
            case "INCORRECT_UNITS":
            case "FINANCIAL_PERIOD_MISMATCH":
            case "STATEMENT_BASIS_MISMATCH":
                return "CORRECT_MANUALLY";
            case "DUPLICATE_RECORD":
                // Never auto-pick a survivor: which row is right is a judgement, and the manual
                // path records who made it.
                return "RESOLVE_DUPLICATES";
            case "INSTRUMENT_MAPPING":
                return "CHECK_MAPPING";
            case "SOURCE_MISMATCH":
                return "REVIEW";
            default:
                return "REVIEW";
        }
    }

    /** Stable fingerprint, so a re-scan updates one row instead of filing a copy each time. */
    static String fingerprint(String issueType, String exchange, String symbol,
                              String dataType, String affected) {
        return String.join("|",
            nz(issueType), nz(exchange), nz(symbol), nz(dataType), nz(affected))
            .toUpperCase(Locale.ROOT);
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Scanning
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Run the detectors and record what they find.
     *
     * <p>A scan row is written whatever the outcome, because "nothing was found" and "nothing
     * has run" look identical on a dashboard and mean opposite things.
     */
    @Transactional
    public Map<String, Object> scan(Long userId, Long institutionId, String fromDate) {
        String scanCode = nextCode("QS", "dw_quality_scan", "scan_code");
        long started = System.currentTimeMillis();
        String from = fromDate == null || fromDate.isBlank() ? "2026-01-01" : fromDate.trim();

        Long scanId = ((Number) em.createNativeQuery(
            "INSERT INTO dw_quality_scan (scan_code, institution_id, started_by, scope,"
          + " from_date, status) VALUES (?1,?2,?3,'TECHNICAL_CORE',?4,'RUNNING') RETURNING id")
            .setParameter(1, scanCode).setParameter(2, institutionId)
            .setParameter(3, userId).setParameter(4, from)
            .getSingleResult()).longValue();

        int found = 0;
        List<String> ran = new ArrayList<>();
        try {
            found += detectInvalidOhlc(institutionId, from); ran.add("INVALID_OHLC");
            found += detectDuplicateDaily(institutionId, from); ran.add("DUPLICATE_RECORD");
            found += detectDuplicateIntraday(institutionId, from); ran.add("DUPLICATE_RECORD/INTRADAY");
            found += detectMissingSessions(institutionId, from); ran.add("MISSING_SESSION");
            found += detectMissingVolume(institutionId, from); ran.add("MISSING_VOLUME");

            em.createNativeQuery(
                "UPDATE dw_quality_scan SET status='COMPLETED', issues_found=?2,"
              + " completed_at=CURRENT_TIMESTAMP, duration_ms=?3, message=?4 WHERE id=?1")
                .setParameter(1, scanId).setParameter(2, found)
                .setParameter(3, System.currentTimeMillis() - started)
                .setParameter(4, "Detectors run: " + String.join(", ", ran))
                .executeUpdate();
        } catch (Exception e) {
            // A failed scan must say so rather than leaving a RUNNING row that looks live.
            em.createNativeQuery(
                "UPDATE dw_quality_scan SET status='FAILED', completed_at=CURRENT_TIMESTAMP,"
              + " duration_ms=?2, message=?3 WHERE id=?1")
                .setParameter(1, scanId)
                .setParameter(2, System.currentTimeMillis() - started)
                .setParameter(3, "Scan failed: " + e.getMessage())
                .executeUpdate();
            log.error("[Quality] Scan {} failed: {}", scanCode, e.getMessage(), e);
            throw new IllegalStateException("The quality scan failed: " + e.getMessage());
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("scan_code", scanCode);
        out.put("scan_id", scanId);
        out.put("issues_found", found);
        out.put("detectors", ran);
        out.put("from_date", from);
        out.put("duration_ms", System.currentTimeMillis() - started);
        return out;
    }

    /**
     * Arithmetically impossible bars.
     *
     * <p>Deliberately narrow: only relationships that cannot hold in any market. A large move,
     * a zero volume or a thin session are all unusual and all legitimately occur, and flagging
     * them would bury the genuinely impossible under noise nobody reads.
     */
    @SuppressWarnings("unchecked")
    private int detectInvalidOhlc(Long institutionId, String from) {
        List<Object[]> rows = em.createNativeQuery(
            "SELECT upper(coalesce(symbol,'')), trade_date, UPPER(COALESCE(candle_mode,'')),"
          + "       open, high, low, close, volume, COALESCE(exchange,'NSE')"
          + " FROM broker_market_candles"
          + " WHERE trade_date >= ?1"
          + "   AND (high < low"
          + "        OR open > high OR open < low"
          + "        OR close > high OR close < low"
          + "        OR open <= 0 OR high <= 0 OR low <= 0 OR close <= 0"
          + "        OR volume < 0)"
          + " ORDER BY trade_date DESC, symbol")
            .setParameter(1, from)
            .setMaxResults(MAX_ISSUE_ROWS_PER_TYPE)
            .getResultList();

        int n = 0;
        for (Object[] r : rows) {
            String sym = s(r[0]), date = s(r[1]), mode = s(r[2]);
            String why = describeOhlc(d(r[3]), d(r[4]), d(r[5]), d(r[6]), d(r[7]));
            n += upsert(institutionId, "INVALID_OHLC", "TECHNICAL", mode, s(r[8]), sym, date, null,
                sym + " on " + date + " (" + mode + "): " + why,
                String.format(Locale.ROOT, "O=%s H=%s L=%s C=%s V=%s",
                    r[3], r[4], r[5], r[6], r[7]), 1);
        }
        return n;
    }

    static String describeOhlc(Double o, Double h, Double l, Double c, Double v) {
        List<String> parts = new ArrayList<>();
        if (h != null && l != null && h < l) parts.add("High " + h + " is below Low " + l);
        if (o != null && h != null && l != null && (o > h || o < l))
            parts.add("Open " + o + " is outside the High-Low range");
        if (c != null && h != null && l != null && (c > h || c < l))
            parts.add("Close " + c + " is outside the High-Low range");
        for (Object[] pair : new Object[][]{{"Open", o}, {"High", h}, {"Low", l}, {"Close", c}}) {
            Double val = (Double) pair[1];
            if (val != null && val <= 0) parts.add(pair[0] + " is not a positive price");
        }
        if (v != null && v < 0) parts.add("Volume is negative");
        return parts.isEmpty() ? "fails an OHLC relationship check" : String.join("; ", parts);
    }

    /**
     * More than one DAILY bar for one symbol and session.
     *
     * <p>The grain is (symbol, trade_date) and that is correct ONLY for daily. Applying it
     * across every mode reports an intraday series as 321,613 duplicates.
     */
    @SuppressWarnings("unchecked")
    private int detectDuplicateDaily(Long institutionId, String from) {
        List<Object[]> rows = em.createNativeQuery(
            "SELECT upper(coalesce(symbol,'')), trade_date, count(*),"
          + "       string_agg(DISTINCT COALESCE(broker_name,'?'), ', '),"
          + "       MIN(COALESCE(exchange,'NSE'))"
          + " FROM broker_market_candles"
          + " WHERE UPPER(COALESCE(candle_mode,'')) = 'DAILY' AND trade_date >= ?1"
          + " GROUP BY 1,2 HAVING count(*) > 1"
          + " ORDER BY count(*) DESC, 2 DESC")
            .setParameter(1, from)
            .setMaxResults(MAX_ISSUE_ROWS_PER_TYPE)
            .getResultList();
        int n = 0;
        for (Object[] r : rows) {
            int count = ((Number) r[2]).intValue();
            n += upsert(institutionId, "DUPLICATE_RECORD", "TECHNICAL", "DAILY", s(r[4]),
                s(r[0]), s(r[1]), null,
                count + " daily bars exist for " + s(r[0]) + " on " + s(r[1])
              + ". Every reader looks this session up by symbol and date, so one of them is "
              + "being picked silently.",
                "brokers: " + s(r[3]), count);
        }
        return n;
    }

    /** More than one INTRADAY bar for one symbol and candle time. */
    @SuppressWarnings("unchecked")
    private int detectDuplicateIntraday(Long institutionId, String from) {
        List<Object[]> rows = em.createNativeQuery(
            "SELECT upper(coalesce(symbol,'')), candle_time, count(*), MIN(trade_date),"
          + "       MIN(COALESCE(exchange,'NSE'))"
          + " FROM broker_market_candles"
          + " WHERE UPPER(COALESCE(candle_mode,'')) = 'INTRADAY' AND trade_date >= ?1"
          + " GROUP BY 1,2 HAVING count(*) > 1"
          + " ORDER BY count(*) DESC"
            )
            .setParameter(1, from)
            .setMaxResults(MAX_ISSUE_ROWS_PER_TYPE)
            .getResultList();
        int n = 0;
        for (Object[] r : rows) {
            int count = ((Number) r[2]).intValue();
            n += upsert(institutionId, "DUPLICATE_RECORD", "TECHNICAL", "INTRADAY", s(r[4]),
                s(r[0]), s(r[3]), s(r[1]),
                count + " intraday bars exist for " + s(r[0]) + " at " + s(r[1]) + ".",
                null, count);
        }
        return n;
    }

    /**
     * Symbols missing sessions that other symbols have.
     *
     * <p>Measured against the sessions actually stored, not a calendar, because the stored
     * sessions are the only thing that proves the exchange traded and the fetch ran. Reported
     * as LOW or MEDIUM and never as evidence of wrong data: a newly listed, suspended or
     * delisted stock legitimately has fewer sessions, which is why this recommends asking the
     * provider again rather than asking a person to type bars in.
     */
    @SuppressWarnings("unchecked")
    private int detectMissingSessions(Long institutionId, String from) {
        Object totalObj = em.createNativeQuery(
            "SELECT count(DISTINCT trade_date) FROM broker_market_candles"
          + " WHERE UPPER(COALESCE(candle_mode,'')) = 'DAILY' AND trade_date >= ?1")
            .setParameter(1, from).getSingleResult();
        long sessions = ((Number) totalObj).longValue();
        if (sessions < 5) return 0;   // too little history to call anything missing

        List<Object[]> rows = em.createNativeQuery(
            "SELECT upper(coalesce(symbol,'')), count(DISTINCT trade_date), MIN(trade_date),"
          + "       MAX(trade_date), MIN(COALESCE(exchange,'NSE'))"
          + " FROM broker_market_candles"
          + " WHERE UPPER(COALESCE(candle_mode,'')) = 'DAILY' AND trade_date >= ?1"
          + " GROUP BY 1 HAVING count(DISTINCT trade_date) < ?2"
          + " ORDER BY count(DISTINCT trade_date) ASC")
            .setParameter(1, from)
            .setParameter(2, sessions)
            .setMaxResults(MAX_ISSUE_ROWS_PER_TYPE)
            .getResultList();

        int n = 0;
        for (Object[] r : rows) {
            long have = ((Number) r[1]).longValue();
            int gap = (int) (sessions - have);
            // A symbol whose first stored session is AFTER the window opened most likely
            // listed during it. Said in the description rather than silently excluded, so a
            // reviewer can tell the two apart without re-querying.
            boolean startsLate = s(r[2]).compareTo(from) > 0;
            n += upsert(institutionId, "MISSING_SESSION", "TECHNICAL", "DAILY", s(r[4]),
                s(r[0]), null, from + ".." + s(r[3]),
                s(r[0]) + " has " + have + " of " + sessions + " daily sessions since " + from
              + " (" + gap + " missing)."
              + (startsLate
                    ? " Its first stored session is " + s(r[2]) + ", after the window opened, so"
                    + " this may be a stock that listed or resumed during the period rather than"
                    + " a fetch gap."
                    : " Its history starts at the window open, so the gaps are inside the"
                    + " period and more likely a fetch that did not cover it."),
                "first=" + s(r[2]) + " last=" + s(r[3]) + " have=" + have + " expected=" + sessions,
                gap);
        }
        return n;
    }

    /**
     * Sessions whose candles carry a price but no volume.
     *
     * <p>This is the gap that produced the 2026-11-27 failure, and it is nastier than an
     * absent candle because the row is present: the stock reaches the screen, passes the
     * price tests, and is then dropped at the volume test having never been judged on it.
     * The screen then reports "no stock met the entry test", which is a statement about the
     * strategy and not about the data.
     *
     * <p>Reported per SESSION rather than per symbol. One session arriving without volume
     * affects every volume-dependent screen at once, and filing 2,900 separate issues for one
     * bad fetch would bury the single fact that matters.
     */
    @SuppressWarnings("unchecked")
    private int detectMissingVolume(Long institutionId, String from) {
        List<Object[]> rows = em.createNativeQuery(
            "SELECT trade_date, count(*),"
          + "       count(*) FILTER (WHERE volume IS NULL OR volume <= 0),"
          + "       MIN(COALESCE(exchange,'NSE'))"
          + " FROM broker_market_candles"
          + " WHERE upper(coalesce(candle_mode,'')) = 'DAILY' AND trade_date >= ?1 AND close > 0"
          + " GROUP BY trade_date"
          + " HAVING count(*) FILTER (WHERE volume IS NULL OR volume <= 0) > 0"
          + " ORDER BY trade_date DESC")
            .setParameter(1, from)
            .setMaxResults(MAX_ISSUE_ROWS_PER_TYPE)
            .getResultList();

        int n = 0;
        for (Object[] r : rows) {
            String date = s(r[0]);
            long total = ((Number) r[1]).longValue();
            long noVol = ((Number) r[2]).longValue();
            n += upsert(institutionId, "MISSING_VOLUME", "TECHNICAL", "DAILY", s(r[3]),
                null, date, null,
                noVol + " of " + total + " daily candles on " + date + " have a price but no "
              + "volume. Those stocks are dropped by every volume-dependent screen BEFORE the "
              + "volume, RSI or stochastic tests run, so they are reported as not having met "
              + "the entry test when in truth they were never judged on it.",
                "session=" + date + " priced=" + total + " without_volume=" + noVol,
                (int) Math.min(Integer.MAX_VALUE, noVol));
        }
        return n;
    }

    /**
     * File or refresh one issue.
     *
     * <p>ON CONFLICT on the fingerprint, so a daily scan keeps one row per real problem and
     * moves its last_detected_at forward. Without that the register fills with copies and
     * becomes the kind of dashboard people stop opening.
     *
     * <p>A RESOLVED or IGNORED issue that is detected again is deliberately reopened: the
     * problem is evidently still there, and leaving it closed would hide a regression behind
     * an old decision.
     */
    private int upsert(Long institutionId, String issueType, String category, String dataType,
                       String exchange, String symbol, String affectedDate, String affectedPeriod,
                       String description, String detail, int occurrences) {
        String affected = affectedDate != null ? affectedDate : nz(affectedPeriod);
        String fp = fingerprint(issueType, exchange, symbol, dataType, affected);
        String code = issueType.substring(0, Math.min(4, issueType.length()))
                    + "-" + Math.abs(fp.hashCode());
        try {
            em.createNativeQuery(
                "INSERT INTO dw_quality_issue (issue_code, institution_id, fingerprint,"
              + " issue_type, data_category, data_type, exchange, symbol, affected_date,"
              + " affected_period, description, severity, recommended_action, detail,"
              + " occurrences, status)"
              + " VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15,'OPEN')"
              + " ON CONFLICT (fingerprint) DO UPDATE SET"
              + "   last_detected_at = CURRENT_TIMESTAMP,"
              + "   updated_at = CURRENT_TIMESTAMP,"
              + "   occurrences = EXCLUDED.occurrences,"
              + "   severity = EXCLUDED.severity,"
              + "   description = EXCLUDED.description,"
              + "   detail = EXCLUDED.detail,"
              + "   status = CASE WHEN dw_quality_issue.status IN ('RESOLVED','IGNORED')"
              + "                 THEN 'OPEN' ELSE dw_quality_issue.status END,"
              + "   resolved_at = CASE WHEN dw_quality_issue.status IN ('RESOLVED','IGNORED')"
              + "                      THEN NULL ELSE dw_quality_issue.resolved_at END")
                .setParameter(1, code)
                .setParameter(2, institutionId)
                .setParameter(3, fp)
                .setParameter(4, issueType)
                .setParameter(5, category)
                .setParameter(6, dataType)
                .setParameter(7, exchange == null ? "NSE" : exchange)
                .setParameter(8, symbol)
                .setParameter(9, affectedDate)
                .setParameter(10, affectedPeriod)
                .setParameter(11, description)
                .setParameter(12, severityFor(issueType, occurrences))
                .setParameter(13, actionFor(issueType))
                .setParameter(14, detail)
                .setParameter(15, occurrences)
                .executeUpdate();
            return 1;
        } catch (Exception e) {
            log.warn("[Quality] Could not file issue {} for {}: {}", issueType, symbol, e.getMessage());
            return 0;
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Reads and triage
    // ═══════════════════════════════════════════════════════════════════════════

    @SuppressWarnings("unchecked")
    public Map<String, Object> list(Long institutionId, String status, String issueType,
                                    String severity, String symbol, int page, int size) {
        StringBuilder w = new StringBuilder(
            " WHERE (CAST(?1 AS BIGINT) IS NULL OR institution_id = CAST(?1 AS BIGINT))");
        if (notAll(status))   w.append(" AND status = '").append(safe(status)).append("'");
        if (notAll(issueType))w.append(" AND issue_type = '").append(safe(issueType)).append("'");
        if (notAll(severity)) w.append(" AND severity = '").append(safe(severity)).append("'");
        if (symbol != null && !symbol.isBlank())
            w.append(" AND symbol = '").append(safe(symbol)).append("'");

        int p = Math.max(1, page);
        int sz = size <= 0 ? 50 : Math.min(size, 200);
        Object total = em.createNativeQuery("SELECT count(*) FROM dw_quality_issue" + w)
            .setParameter(1, institutionId).getSingleResult();

        List<Object[]> rows = em.createNativeQuery(
            "SELECT id, issue_code, issue_type, data_category, data_type, exchange, symbol,"
          + " affected_date, affected_period, description, severity, recommended_action,"
          + " detail, occurrences, status, assigned_to, ignore_reason, resolution_note,"
          + " first_detected_at, last_detected_at FROM dw_quality_issue" + w
          // Worst first, by certainty then recency - a CRITICAL from last week outranks a LOW
          // from this morning.
          + " ORDER BY CASE severity WHEN 'CRITICAL' THEN 0 WHEN 'HIGH' THEN 1"
          + "          WHEN 'MEDIUM' THEN 2 WHEN 'LOW' THEN 3 ELSE 4 END, last_detected_at DESC")
            .setParameter(1, institutionId)
            .setFirstResult((p - 1) * sz).setMaxResults(sz).getResultList();

        String[] keys = {"id","issue_code","issue_type","data_category","data_type","exchange",
                         "symbol","affected_date","affected_period","description","severity",
                         "recommended_action","detail","occurrences","status","assigned_to",
                         "ignore_reason","resolution_note","first_detected_at","last_detected_at"};
        List<Map<String, Object>> items = new ArrayList<>(rows.size());
        for (Object[] r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (int i = 0; i < keys.length && i < r.length; i++) {
                Object v = r[i];
                m.put(keys[i], v instanceof java.sql.Timestamp t ? t.toString() : v);
            }
            items.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("page", p); out.put("size", sz);
        out.put("total", ((Number) total).longValue());
        out.put("issues", items);
        return out;
    }

    /** Counts for the dashboard, plus when a scan last ran. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> summary(Long institutionId) {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> bySeverity = new LinkedHashMap<>();
        Map<String, Object> byType = new LinkedHashMap<>();
        try {
            for (Object[] r : (List<Object[]>) em.createNativeQuery(
                "SELECT severity, count(*) FROM dw_quality_issue WHERE status='OPEN'"
              + " AND (CAST(?1 AS BIGINT) IS NULL OR institution_id = CAST(?1 AS BIGINT))"
              + " GROUP BY severity").setParameter(1, institutionId).getResultList()) {
                bySeverity.put(String.valueOf(r[0]), ((Number) r[1]).longValue());
            }
            for (Object[] r : (List<Object[]>) em.createNativeQuery(
                "SELECT issue_type, count(*) FROM dw_quality_issue WHERE status='OPEN'"
              + " AND (CAST(?1 AS BIGINT) IS NULL OR institution_id = CAST(?1 AS BIGINT))"
              + " GROUP BY issue_type").setParameter(1, institutionId).getResultList()) {
                byType.put(String.valueOf(r[0]), ((Number) r[1]).longValue());
            }
            List<Object[]> scan = em.createNativeQuery(
                "SELECT scan_code, status, issues_found, started_at, completed_at, duration_ms,"
              + " COALESCE(message,'') FROM dw_quality_scan"
              + " WHERE (CAST(?1 AS BIGINT) IS NULL OR institution_id = CAST(?1 AS BIGINT))"
              + " ORDER BY id DESC").setParameter(1, institutionId)
                .setMaxResults(1).getResultList();
            if (scan.isEmpty()) {
                // The distinction that matters: a clean register because nothing is wrong, or
                // because nothing has ever looked.
                out.put("last_scan", null);
                out.put("never_scanned", true);
            } else {
                Object[] r = scan.get(0);
                Map<String, Object> last = new LinkedHashMap<>();
                last.put("scan_code", r[0]); last.put("status", r[1]);
                last.put("issues_found", r[2]);
                last.put("started_at", String.valueOf(r[3]));
                last.put("completed_at", r[4] == null ? null : String.valueOf(r[4]));
                last.put("duration_ms", r[5]); last.put("message", r[6]);
                out.put("last_scan", last);
                out.put("never_scanned", false);
            }
        } catch (Exception e) {
            log.warn("[Quality] Summary read failed: {}", e.getMessage());
            out.put("never_scanned", true);
        }
        out.put("open_by_severity", bySeverity);
        out.put("open_by_type", byType);
        out.put("open_total", bySeverity.values().stream()
            .mapToLong(v -> v instanceof Number n ? n.longValue() : 0).sum());
        return out;
    }

    /**
     * Triage an issue.
     *
     * <p>IGNORED demands a reason. An issue dismissed without one is indistinguishable later
     * from one nobody looked at, and the next reviewer has to redo the whole judgement.
     */
    @Transactional
    public Map<String, Object> triage(Long userId, long issueId, String status,
                                      String note, Long assignTo) {
        String st = status == null ? "" : status.trim().toUpperCase(Locale.ROOT);
        List<String> allowed = List.of("OPEN", "ACKNOWLEDGED", "IN_PROGRESS", "RESOLVED", "IGNORED");
        if (!allowed.contains(st)) {
            throw new IllegalArgumentException(
                "Status must be one of " + String.join(", ", allowed) + "; got \"" + status + "\".");
        }
        if ("IGNORED".equals(st) && (note == null || note.isBlank())) {
            throw new IllegalArgumentException(
                "Ignoring an issue needs a reason, so a later reviewer can tell it was a "
              + "decision rather than an oversight.");
        }
        int n = em.createNativeQuery(
            "UPDATE dw_quality_issue SET status=?2,"
          + " ignore_reason = CASE WHEN ?2 = 'IGNORED' THEN ?3 ELSE ignore_reason END,"
          + " resolution_note = CASE WHEN ?2 = 'RESOLVED' THEN ?3 ELSE resolution_note END,"
          + " resolved_at = CASE WHEN ?2 IN ('RESOLVED','IGNORED') THEN CURRENT_TIMESTAMP ELSE NULL END,"
          + " resolved_by = CASE WHEN ?2 IN ('RESOLVED','IGNORED') THEN ?4 ELSE resolved_by END,"
          + " assigned_to = COALESCE(?5, assigned_to),"
          + " updated_at = CURRENT_TIMESTAMP WHERE id=?1")
            .setParameter(1, issueId).setParameter(2, st).setParameter(3, note)
            .setParameter(4, userId).setParameter(5, assignTo)
            .executeUpdate();
        if (n == 0) throw new IllegalArgumentException("No quality issue with id " + issueId + ".");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("issue_id", issueId);
        out.put("status", st);
        return out;
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Plumbing
    // ═══════════════════════════════════════════════════════════════════════════

    private String nextCode(String prefix, String table, String col) {
        String stamp = LocalDateTime.now().format(CODE_STAMP);
        for (int i = 1; i <= 99; i++) {
            String candidate = prefix + "-" + stamp + "-" + String.format("%02d", i);
            Object n = em.createNativeQuery(
                "SELECT count(*) FROM " + table + " WHERE " + col + " = ?1")
                .setParameter(1, candidate).getSingleResult();
            if (((Number) n).longValue() == 0) return candidate;
        }
        return prefix + "-" + stamp + "-" + (System.nanoTime() % 10000);
    }

    private static boolean notAll(String v) {
        return v != null && !v.isBlank() && !"ALL".equalsIgnoreCase(v);
    }

    /** Applied only to enum-like filter tokens this service compares against. */
    private static String safe(String s) {
        return s == null ? "" : s.trim().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9_]", "");
    }

    private static String nz(String s) { return s == null ? "" : s; }
    private static String s(Object o) { return o == null ? "" : String.valueOf(o); }
    private static Double d(Object o) { return o instanceof Number n ? n.doubleValue() : null; }
}
