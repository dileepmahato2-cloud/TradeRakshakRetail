package com.traderakshak.service;

import jakarta.persistence.EntityManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Transactional;

import com.traderakshak.util.DateUtil;
import java.time.LocalDate;
import java.util.*;

/**
 * The two conditions added on top of Eligible Stocks (0% to 5%).
 *
 * <p>The existing eligibility test is untouched: this reads the list
 * {@link StockTrackerService#getEligibleStocks} already produces - the base-price crossing, the
 * 0-5% return band and the volume rule - and removes from it the stocks that fail either of two
 * further conditions:
 *
 * <ul>
 *   <li><b>Daily RSI(14) between 45 and 65, inclusive.</b> Read from the same indicator the rest
 *       of the application uses, computed on completed daily candles.</li>
 *   <li><b>Current month return strictly above 0% and strictly below 10%</b>, measured from the
 *       close of the last trading session of the PREVIOUS month to the latest completed close.</li>
 * </ul>
 *
 * <h2>Trading sessions, not calendar dates</h2>
 *
 * <p>"The previous month's last trading session" is found by asking the stored candles for the
 * newest session strictly before the first of the qualification month - never by taking the 31st,
 * or the last weekday, or subtracting a month. October 2026 ended on a Friday; a month ending on
 * a Saturday, or on an exchange holiday, would quietly give the wrong reference price to every
 * stock at once, and a uniformly wrong denominator is the kind of error that looks like a market
 * move rather than a bug.
 *
 * <p>The same applies to "the previous trading day": it is the session before the one being
 * qualified, taken from the sessions that exist, so a Monday's previous day is the Friday.
 *
 * <h2>Boundaries</h2>
 *
 * <p>RSI is inclusive at both ends (45 and 65 both pass) and the monthly return is exclusive at
 * both (0% and 10% both fail), because that is what the specification says. They differ, so they
 * are written out separately rather than through one shared helper that would invite them to
 * drift together.
 */
@Service
public class EligibleStockQualificationService {

    private static final Logger log = LoggerFactory.getLogger(EligibleStockQualificationService.class);

    static final double RSI_MIN = 45.0;
    static final double RSI_MAX = 65.0;
    static final double MONTH_RETURN_MIN = 0.0;
    static final double MONTH_RETURN_MAX = 10.0;

    private final EntityManager em;
    private final StockTrackerService tracker;

    public EligibleStockQualificationService(EntityManager em, StockTrackerService tracker) {
        this.em = em;
        this.tracker = tracker;
    }

    /** Inclusive at both ends: 45.0 and 65.0 qualify. */
    static boolean rsiQualifies(Double rsi) {
        return rsi != null && rsi >= RSI_MIN && rsi <= RSI_MAX;
    }

    /** Exclusive at both ends: exactly 0% or exactly 10% does NOT qualify. */
    static boolean monthReturnQualifies(Double pct) {
        return pct != null && pct > MONTH_RETURN_MIN && pct < MONTH_RETURN_MAX;
    }

    /**
     * The close of the last trading session before {@code monthStart}, per symbol.
     *
     * <p>Asked of the sessions that actually exist, so a month ending on a weekend or a holiday
     * resolves to the last day the exchange really traded.
     */
    @SuppressWarnings("unchecked")
    static Map<String, Double> previousMonthEndCloses(EntityManager em,
                                                      Collection<String> symbols,
                                                      LocalDate monthStart) {
        Map<String, Double> out = new HashMap<>();
        if (symbols == null || symbols.isEmpty()) return out;
        try {
            List<Object[]> rows = em.createNativeQuery(
                "SELECT sym, close FROM ("
              + "  SELECT UPPER(TRIM(symbol)) AS sym, close,"
              + "         ROW_NUMBER() OVER (PARTITION BY UPPER(TRIM(symbol))"
              + "                            ORDER BY trade_date DESC) AS rn"
              + "  FROM broker_market_candles"
              + "  WHERE UPPER(COALESCE(candle_mode,'')) = 'DAILY' AND close > 0"
              + "    AND trade_date < :monthStart"
              + "    AND UPPER(TRIM(symbol)) IN (:syms)"
              + ") z WHERE rn = 1")
                .setParameter("monthStart", monthStart.toString())
                .setParameter("syms", symbols)
                .getResultList();
            for (Object[] r : rows) {
                if (r[0] == null || !(r[1] instanceof Number n)) continue;
                double v = n.doubleValue();
                if (v > 0) out.put(String.valueOf(r[0]), v);
            }
        } catch (Exception e) {
            log.warn("[Eligible] Previous month-end close lookup failed: {}", e.getMessage());
        }
        return out;
    }

    /**
     * Company names for the symbols being qualified.
     *
     * <p>Same sources, in the same order, as the tracker's own name attachment:
     * {@code tracked_stocks.company_name} first, then the broker instrument master. The uploaded
     * list is frequently blank in that column, so without the fallback the Stock Name column is
     * empty on every row - which is what the export shipped with until this was added.
     */
    @SuppressWarnings("unchecked")
    static Map<String, String> stockNames(EntityManager em, Collection<String> symbols) {
        Map<String, String> out = new HashMap<>();
        if (symbols == null || symbols.isEmpty()) return out;
        try {
            List<Object[]> rows = em.createNativeQuery(
                "SELECT UPPER(TRIM(t.symbol)), "
              + "COALESCE(NULLIF(TRIM(t.company_name),''), NULLIF(TRIM(d.display_name),''), "
              + "         NULLIF(TRIM(d.symbol_name),''), NULLIF(TRIM(d.trading_symbol),''), '') "
              + "FROM tracked_stocks t "
              + "LEFT JOIN (SELECT UPPER(TRIM(underlying_symbol)) sym, "
              + "                  MIN(display_name) display_name, MIN(symbol_name) symbol_name, "
              + "                  MIN(trading_symbol) trading_symbol "
              + "           FROM dhan_instruments GROUP BY UPPER(TRIM(underlying_symbol))) d "
              + "  ON d.sym = UPPER(TRIM(t.symbol)) "
              + "WHERE UPPER(TRIM(t.symbol)) IN (:syms)")
                .setParameter("syms", symbols).getResultList();
            for (Object[] r : rows) {
                if (r[0] == null) continue;
                String n = r[1] == null ? "" : String.valueOf(r[1]).trim();
                if (!n.isEmpty()) out.put(String.valueOf(r[0]), n);
            }
        } catch (Exception e) {
            log.debug("[Eligible] Stock name lookup failed: {}", e.getMessage());
        }
        return out;
    }

    /** The session before {@code date}, taken from sessions that exist. */
    String previousTradingSession(String date) {
        try {
            Object v = em.createNativeQuery(
                "SELECT MAX(trade_date) FROM broker_market_candles "
              + "WHERE UPPER(COALESCE(candle_mode,'')) = 'DAILY' AND close > 0 "
              + "AND trade_date < :d")
                .setParameter("d", date).getSingleResult();
            return v == null ? null : String.valueOf(v).substring(0, 10);
        } catch (Exception e) {
            log.debug("[Eligible] Previous session lookup failed: {}", e.getMessage());
            return null;
        }
    }

    /** The newest session that has stored closes. */
    /**
     * The session these verdicts belong to.
     *
     * <p>Taken from the screening path, NOT from MAX(trade_date). Those differ whenever the
     * newest stored session is too thin to screen on: the candles held 2026-11-27 with about
     * 1,300 symbols while the screens evaluated 2026-11-26, so labelling by the newest row
     * dated every verdict to a day that was never screened - and wrote that wrong date into the
     * permanent qualification record, where it would outlast the mistake.
     */
    String latestCompletedSession() {
        try {
            String usable = tracker.usableScreeningSession();
            if (usable != null && !usable.isBlank()) return usable;
            Object v = em.createNativeQuery(
                "SELECT MAX(trade_date) FROM broker_market_candles "
              + "WHERE UPPER(COALESCE(candle_mode,'')) = 'DAILY' AND close > 0").getSingleResult();
            return v == null ? null : String.valueOf(v).substring(0, 10);
        } catch (Exception e) {
            log.debug("[Eligible] Latest session lookup failed: {}", e.getMessage());
            return null;
        }
    }

    /**
     * Qualify the existing eligible list against the two new conditions.
     *
     * <p>Every stock from the base list is returned, passing or not, each carrying the three
     * condition verdicts and the figures behind them. The caller filters. Returning the failures
     * too is deliberate: "no stock qualified" and "forty were tested and all failed on the
     * monthly return" look identical once the losers are dropped, and only one of them is a
     * reason to look at the data.
     */
    public Map<String, Object> qualify(Long userId, Long institutionId, String qualificationDate) {
        Map<String, Object> out = new LinkedHashMap<>();

        List<Map<String, Object>> base = tracker.getEligibleStocks(userId, institutionId);
        String asOf = qualificationDate != null && !qualificationDate.isBlank()
            ? qualificationDate : latestCompletedSession();

        out.put("qualification_date", asOf);
        out.put("rsi_band", RSI_MIN + " to " + RSI_MAX + " inclusive");
        out.put("month_return_band", "above " + MONTH_RETURN_MIN + "% and below " + MONTH_RETURN_MAX + "%");

        if (base.isEmpty() || asOf == null) {
            out.put("tested", 0);
            out.put("qualified", 0);
            out.put("stocks", List.of());
            out.put("message", base.isEmpty()
                ? "No stock passed the existing Eligible Stocks test, so there was nothing to "
                + "qualify further."
                : "No completed trading session is stored, so no qualification date could be set.");
            return out;
        }

        List<String> syms = base.stream()
            .map(s -> String.valueOf(s.get("symbol")).trim().toUpperCase(Locale.ROOT))
            .filter(s -> !s.isEmpty()).distinct().toList();

        LocalDate monthStart;
        try {
            monthStart = LocalDate.parse(asOf).withDayOfMonth(1);
        } catch (Exception e) {
            monthStart = LocalDate.now().withDayOfMonth(1);
        }
        Map<String, Double> monthEnd = previousMonthEndCloses(em, syms, monthStart);
        Map<String, String> names = stockNames(em, syms);

        List<Map<String, Object>> rows = new ArrayList<>(base.size());
        int passed = 0, failRsi = 0, failMonth = 0, noMonthRef = 0;

        for (Map<String, Object> s : base) {
            String sym = String.valueOf(s.get("symbol")).trim().toUpperCase(Locale.ROOT);
            Double rsi = num(s.get("rsi14"));
            double close = dbl(s.get("current_price"));
            Double ref = monthEnd.get(sym);

            Double monthRet = (ref != null && ref > 0 && close > 0)
                ? Math.round(((close - ref) / ref) * 10000.0) / 100.0 : null;

            boolean rsiOk = rsiQualifies(rsi);
            boolean monthOk = monthReturnQualifies(monthRet);
            boolean eligible = rsiOk && monthOk;

            if (!rsiOk) failRsi++;
            if (ref == null) noMonthRef++; else if (!monthOk) failMonth++;
            if (eligible) passed++;

            Map<String, Object> r = new LinkedHashMap<>(s);
            r.put("stock_name", names.get(sym));
            r.put("qualification_date", asOf);
            r.put("daily_rsi14", rsi);
            r.put("prev_month_end_close", ref);
            r.put("prev_month_end_reference", monthStart.minusDays(1).toString()
                + " or earlier - the last session actually traded before " + monthStart);
            r.put("current_month_return_pct", monthRet);
            r.put("existing_conditions_status", "PASS");   // it is in the base list, so it passed
            r.put("rsi_condition_status", rsiOk ? "PASS" : "FAIL");
            r.put("month_return_condition_status",
                ref == null ? "NO_REFERENCE_PRICE" : (monthOk ? "PASS" : "FAIL"));
            r.put("final_eligibility_status", eligible ? "ELIGIBLE" : "NOT_ELIGIBLE");
            r.put("qualification_reason", reason(rsi, rsiOk, monthRet, monthOk, ref));
            rows.add(r);
        }

        out.put("tested", rows.size());
        out.put("qualified", passed);
        out.put("failed_rsi", failRsi);
        out.put("failed_month_return", failMonth);
        out.put("no_month_reference", noMonthRef);
        out.put("stocks", rows);
        return out;
    }

    // ── daily qualification record ───────────────────────────────────────────

    /**
     * Store one session's verdicts, so the day can be read back as it was judged.
     *
     * <p>Idempotent per session: re-running a date corrects that date's own rows and touches no
     * other. That is what lets a day be re-qualified after a data fix without destroying the
     * sessions around it - the specification's "do not overwrite previous trading day's results"
     * is enforced by the key, not by remembering to be careful.
     *
     * <p>Failures are stored alongside passes. A day where forty stocks were tested and all
     * failed on the monthly return is a different fact from a day where nothing was tested, and
     * storing only the winners makes the two indistinguishable forever after.
     */
    @Transactional
    public int record(Long userId, Long institutionId, Map<String, Object> qualification) {
        Object rows = qualification == null ? null : qualification.get("stocks");
        if (!(rows instanceof List<?> list) || list.isEmpty()) return 0;
        String date = String.valueOf(qualification.get("qualification_date"));
        if (date == null || date.isBlank() || "null".equals(date)) return 0;

        int written = 0;
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> m)) continue;
            try {
                em.createNativeQuery(
                    "INSERT INTO eligible_stock_qualification ("
                  + " user_id, institution_id, qualification_date, symbol, stock_name, sector,"
                  + " previous_close, current_close, base_price, eligibility_return_pct,"
                  + " daily_rsi14, prev_month_end_close, current_month_return_pct,"
                  + " existing_conditions_status, rsi_condition_status,"
                  + " month_return_condition_status, final_eligibility_status,"
                  + " qualification_reason, created_at, updated_at)"
                  + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)"
                  + " ON CONFLICT (COALESCE(user_id,-1), COALESCE(institution_id,-1), symbol,"
                  + "              qualification_date) DO UPDATE SET"
                  + " stock_name=EXCLUDED.stock_name, sector=EXCLUDED.sector,"
                  + " previous_close=EXCLUDED.previous_close, current_close=EXCLUDED.current_close,"
                  + " base_price=EXCLUDED.base_price,"
                  + " eligibility_return_pct=EXCLUDED.eligibility_return_pct,"
                  + " daily_rsi14=EXCLUDED.daily_rsi14,"
                  + " prev_month_end_close=EXCLUDED.prev_month_end_close,"
                  + " current_month_return_pct=EXCLUDED.current_month_return_pct,"
                  + " existing_conditions_status=EXCLUDED.existing_conditions_status,"
                  + " rsi_condition_status=EXCLUDED.rsi_condition_status,"
                  + " month_return_condition_status=EXCLUDED.month_return_condition_status,"
                  + " final_eligibility_status=EXCLUDED.final_eligibility_status,"
                  + " qualification_reason=EXCLUDED.qualification_reason,"
                  + " updated_at=CURRENT_TIMESTAMP")
                    .setParameter(1, userId)
                    .setParameter(2, institutionId)
                    .setParameter(3, date)
                    .setParameter(4, str(m.get("symbol")))
                    .setParameter(5, str(m.get("stock_name")))
                    .setParameter(6, str(m.get("sector")))
                    .setParameter(7, num(m.get("previous_close")))
                    .setParameter(8, num(m.get("current_price")))
                    .setParameter(9, num(m.get("base_price")))
                    .setParameter(10, num(m.get("return_pct")))
                    .setParameter(11, num(m.get("daily_rsi14")))
                    .setParameter(12, num(m.get("prev_month_end_close")))
                    .setParameter(13, num(m.get("current_month_return_pct")))
                    .setParameter(14, str(m.get("existing_conditions_status")))
                    .setParameter(15, str(m.get("rsi_condition_status")))
                    .setParameter(16, str(m.get("month_return_condition_status")))
                    .setParameter(17, str(m.get("final_eligibility_status")))
                    .setParameter(18, str(m.get("qualification_reason")))
                    .executeUpdate();
                written++;
            } catch (Exception e) {
                log.debug("[Eligible] Could not record {} for {}: {}",
                          m.get("symbol"), date, e.getMessage());
            }
        }
        return written;
    }

    /**
     * Read a stored session back.
     *
     * <p>This is the difference between history and a recomputation. The rows come back as that
     * day judged them, whatever has happened to prices since.
     */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> storedFor(Long userId, Long institutionId, String date,
                                               boolean eligibleOnly) {
        if (date == null || date.isBlank()) return List.of();
        try {
            List<Object[]> rows = em.createNativeQuery(
                "SELECT symbol, stock_name, sector, previous_close, current_close, base_price,"
              + " eligibility_return_pct, daily_rsi14, prev_month_end_close,"
              + " current_month_return_pct, existing_conditions_status, rsi_condition_status,"
              + " month_return_condition_status, final_eligibility_status, qualification_reason,"
              + " qualification_date"
              + " FROM eligible_stock_qualification"
              + " WHERE COALESCE(user_id,-1) = COALESCE(?,-1)"
              + "   AND COALESCE(institution_id,-1) = COALESCE(?,-1)"
              + "   AND qualification_date = ?"
              + (eligibleOnly ? " AND final_eligibility_status = 'ELIGIBLE'" : "")
              + " ORDER BY symbol")
                .setParameter(1, userId).setParameter(2, institutionId).setParameter(3, date)
                .getResultList();
            List<Map<String, Object>> out = new ArrayList<>(rows.size());
            for (Object[] r : rows) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("symbol", r[0]);
                m.put("stock_name", r[1]);
                m.put("sector", r[2]);
                m.put("previous_close", r[3]);
                m.put("current_price", r[4]);
                m.put("base_price", r[5]);
                m.put("return_pct", r[6]);
                m.put("daily_rsi14", r[7]);
                m.put("prev_month_end_close", r[8]);
                m.put("current_month_return_pct", r[9]);
                m.put("existing_conditions_status", r[10]);
                m.put("rsi_condition_status", r[11]);
                m.put("month_return_condition_status", r[12]);
                m.put("final_eligibility_status", r[13]);
                m.put("qualification_reason", r[14]);
                m.put("qualification_date", r[15]);
                out.add(m);
            }
            return out;
        } catch (Exception e) {
            log.debug("[Eligible] Stored qualification read failed for {}: {}", date, e.getMessage());
            return List.of();
        }
    }

    /** Sessions that have a stored record, newest first. */
    @SuppressWarnings("unchecked")
    public List<String> recordedSessions(Long userId, Long institutionId, int limit) {
        try {
            return em.createNativeQuery(
                "SELECT DISTINCT qualification_date FROM eligible_stock_qualification"
              + " WHERE COALESCE(user_id,-1) = COALESCE(?,-1)"
              + "   AND COALESCE(institution_id,-1) = COALESCE(?,-1)"
              + " ORDER BY qualification_date DESC LIMIT " + Math.max(1, limit))
                .setParameter(1, userId).setParameter(2, institutionId).getResultList();
        } catch (Exception e) {
            return List.of();
        }
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }
    private static Double numOrNull(Object o) { return o instanceof Number n ? n.doubleValue() : null; }

    // ── export ───────────────────────────────────────────────────────────────

    /**
     * The qualified list for one session, as CSV.
     *
     * <p>Built from the same rows the screen renders - the stored record when the session has
     * one, otherwise a fresh qualification - so the file and the table cannot disagree. The
     * previous export answered a different question: it read live prices through the old path
     * and applied neither of the two added conditions, so it listed stocks the screen had
     * already rejected, with no date on it to say which session it meant.
     *
     * @param date the trading session to export; null or blank means the latest recorded one,
     *             falling back to the latest completed session.
     */
    public byte[] exportCsv(Long userId, Long institutionId, String date, boolean includeFailed) {
        String session = (date == null || date.isBlank()) ? null : date.trim();
        if (session == null) {
            List<String> recorded = recordedSessions(userId, institutionId, 1);
            session = recorded.isEmpty() ? latestCompletedSession() : recorded.get(0);
        }

        List<Map<String, Object>> rows = storedFor(userId, institutionId, session, false);
        String source = "stored record";
        if (rows.isEmpty()) {
            Map<String, Object> computed = qualify(userId, institutionId, session);
            Object list = computed.get("stocks");
            rows = list instanceof List<?> l
                ? l.stream().filter(Map.class::isInstance)
                   .map(x -> (Map<String, Object>) x).toList()
                : List.of();
            source = "computed now";
        }
        if (!includeFailed) {
            rows = rows.stream()
                .filter(r -> "ELIGIBLE".equals(r.get("final_eligibility_status"))).toList();
        }

        StringBuilder csv = new StringBuilder();
        csv.append('\uFEFF');
        csv.append("TradeRakshak - Eligible Stocks (0% to 5%), qualified\n");
        // The session the verdicts belong to, not the moment the file was made. A file produced
        // on a Saturday from Friday's close is the normal case, and only one of those two dates
        // tells a reader which market day they are looking at.
        csv.append("Qualification Date (trading session): ")
           .append(session == null ? "unknown" : session).append("\n");
        csv.append("Source: ").append(source).append("\n");
        csv.append("Conditions: existing 0%-5% eligibility, AND daily RSI(14) 45-65 inclusive, "
                 + "AND current month return above 0% and below 10%\n");
        csv.append("Rows: ").append(rows.size())
           .append(includeFailed ? " (qualified and failed)" : " (qualified only)").append("\n");
        csv.append("Generated: ").append(DateUtil.now()).append("\n");
        csv.append("DISCLAIMER: For educational purposes only. Not SEBI investment advice.\n\n");

        csv.append("Qualification Date,Symbol,Stock Name,Sector,Previous Close,Current Close,"
                 + "Eligibility Return %,Daily RSI(14),Previous Month End Close,"
                 + "Current Month Return %,Existing Conditions,RSI Condition,"
                 + "Month Return Condition,Final Status,Qualification Reason\n");

        for (Map<String, Object> r : rows) {
            csv.append(csvCell(r.get("qualification_date"))).append(',')
               .append(csvCell(r.get("symbol"))).append(',')
               .append(csvCell(r.get("stock_name"))).append(',')
               .append(csvCell(r.get("sector"))).append(',')
               .append(csvCell(r.get("previous_close"))).append(',')
               .append(csvCell(r.get("current_price"))).append(',')
               .append(csvCell(r.get("return_pct"))).append(',')
               .append(csvCell(r.get("daily_rsi14"))).append(',')
               .append(csvCell(r.get("prev_month_end_close"))).append(',')
               .append(csvCell(r.get("current_month_return_pct"))).append(',')
               .append(csvCell(r.get("existing_conditions_status"))).append(',')
               .append(csvCell(r.get("rsi_condition_status"))).append(',')
               .append(csvCell(r.get("month_return_condition_status"))).append(',')
               .append(csvCell(r.get("final_eligibility_status"))).append(',')
               .append(csvCell(r.get("qualification_reason"))).append('\n');
        }
        if (rows.isEmpty()) {
            csv.append("No stock qualified on this session.");
            if (!includeFailed) {
                csv.append(" Add includeFailed=true to see which condition each one missed.");
            }
            csv.append('\n');
        }
        return csv.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    /** A value is never allowed to break the row it sits in. */
    private static String csvCell(Object v) {
        if (v == null) return "";
        String t = String.valueOf(v);
        if (t.indexOf(',') < 0 && t.indexOf('"') < 0 && t.indexOf('\n') < 0) return t;
        return '"' + t.replace("\"", "\"\"") + '"';
    }

    /**
     * Remove one session's stored verdicts.
     *
     * <p>For correcting a record written under a wrong date - which happened once, when the
     * qualification date was taken from MAX(trade_date) instead of the session the screens
     * actually evaluate, filing 26 Nov's verdicts under 27 Nov. Scoped to one owner and one
     * date, and nothing is lost by using it: the session regenerates on the next read.
     */
    @Transactional
    public int deleteRecord(Long userId, Long institutionId, String date) {
        if (date == null || date.isBlank()) return 0;
        try {
            return em.createNativeQuery(
                "DELETE FROM eligible_stock_qualification"
              + " WHERE COALESCE(user_id,-1) = COALESCE(?,-1)"
              + "   AND COALESCE(institution_id,-1) = COALESCE(?,-1)"
              + "   AND qualification_date = ?")
                .setParameter(1, userId).setParameter(2, institutionId).setParameter(3, date)
                .executeUpdate();
        } catch (Exception e) {
            log.warn("[Eligible] Could not delete the record for {}: {}", date, e.getMessage());
            return 0;
        }
    }

    static String reason(Double rsi, boolean rsiOk, Double monthRet, boolean monthOk,
                         Double ref) {
        List<String> parts = new ArrayList<>();
        parts.add("Passed the existing Eligible Stocks test");
        if (rsi == null)      parts.add("daily RSI(14) could not be measured");
        else if (rsiOk)       parts.add("daily RSI(14) " + rsi + " is within 45-65");
        else                  parts.add("daily RSI(14) " + rsi + " is outside 45-65");
        if (ref == null)      parts.add("no previous month-end close is stored, so the monthly "
                                      + "return could not be measured");
        else if (monthRet == null) parts.add("the monthly return could not be measured");
        else if (monthOk)     parts.add("month return " + monthRet + "% is between 0% and 10%");
        else                  parts.add("month return " + monthRet + "% is outside 0%-10%");
        return String.join("; ", parts) + ".";
    }

    private static Double num(Object o) { return o instanceof Number n ? n.doubleValue() : null; }
    private static double dbl(Object o) { return o instanceof Number n ? n.doubleValue() : 0; }
}
