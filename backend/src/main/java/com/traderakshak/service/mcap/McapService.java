package com.traderakshak.service.mcap;

import com.traderakshak.service.AppConfigService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.security.MessageDigest;
import java.sql.Date;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.*;

/**
 * Turns one segment's files for one trading day into a checked, released market-cap list.
 *
 * <p>A day is released only when every company's close x issue size is within the tolerance of NSE's own
 * market cap, coverage is at least the minimum, the row count did not jump, and the ranking has exactly
 * 100 large and 150 mid caps with AMFI's official categories copied unchanged. Otherwise the run is
 * FAILED and the screens keep showing the last released day. Each segment is processed on its own; a
 * failure in one never touches another.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class McapService {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final AppConfigService config;
    private final McapDayIsins dayIsins;

    public record Result(long runId, String status, String errorCode, String message, int stored, BigDecimal coveragePct) {}

    /** Thrown when a segment may not be processed at all: nothing is written. */
    public static final class Refused extends RuntimeException {
        public final String code;
        public Refused(String code, String message) { super(message); this.code = code; }
    }

    // ---------------------------------------------------------------- segments

    /** "NSE_CASH" -> {exchange, segment, reader, enabled}. */
    public Map<String, Object> segment(String segmentCode) {
        String[] p = split(segmentCode);
        List<Map<String, Object>> r = jdbc.queryForList(
            "SELECT s.exchange_code, s.code, s.label, (s.is_enabled AND e.is_enabled) AS enabled, s.mcap_reader,"
                + " s.mcap_validation_source, s.mcap_test_passed_at, s.note"
                + " FROM market_segment s JOIN exchange e ON e.code = s.exchange_code WHERE s.exchange_code = ? AND s.code = ?",
            p[0], p[1]);
        if (r.isEmpty()) throw new Refused("E400", "No such segment: " + segmentCode);
        return r.get(0);
    }

    /** Segments whose market cap is calculated: switched on (with their exchange) and given a reader. */
    public List<String> activeSegments() {
        return jdbc.queryForList(
            "SELECT s.exchange_code || '_' || s.code FROM market_segment s JOIN exchange e ON e.code = s.exchange_code"
                + " WHERE s.is_enabled AND e.is_enabled AND s.mcap_reader IS NOT NULL ORDER BY s.sort_order", String.class);
    }

    /** Refuses a disabled segment, or one with no reader: it does nothing at all. */
    public void requireActive(String segmentCode, boolean test) {
        Map<String, Object> s = segment(segmentCode);
        if (s.get("mcap_reader") == null)
            throw new Refused("E401", segmentCode + " has no market-cap file reader. Nothing is downloaded or calculated for it.");
        if (!test && !Boolean.TRUE.equals(s.get("enabled")))
            throw new Refused("E402", segmentCode + " is switched off. Nothing is downloaded, calculated or shown for it.");
    }

    // ---------------------------------------------------------------- files received

    public record FileRow(Long id, boolean alreadyLoaded, String message) {}

    /** Records a file by its fingerprint. A file already LOADED is reported, not read again. */
    public FileRow recordFile(String segmentCode, String kind, String name, byte[] bytes, LocalDate tradeDate,
                              String via, Long userId) {
        String sha = sha256(bytes);
        List<Map<String, Object>> old = jdbc.queryForList(
            "SELECT id, status, trade_date FROM mcap_source_file WHERE segment_code = ? AND sha256 = ?", segmentCode, sha);
        if (!old.isEmpty()) {
            Map<String, Object> o = old.get(0);
            if ("LOADED".equals(o.get("status")))
                return new FileRow(((Number) o.get("id")).longValue(), true, "Already loaded (same file, " + o.get("trade_date") + ").");
            jdbc.update("DELETE FROM mcap_source_file WHERE id = ?", o.get("id"));
        }
        Long id = jdbc.queryForObject(
            "INSERT INTO mcap_source_file (segment_code, file_kind, file_name, sha256, size_bytes, trade_date, received_via, received_by, status)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'RECEIVED') RETURNING id",
            Long.class, segmentCode, kind, name, sha, (long) bytes.length, tradeDate == null ? null : Date.valueOf(tradeDate), via, userId);
        return new FileRow(id, false, null);
    }

    public void markFile(Long fileId, String status, String message, Long runId, LocalDate tradeDate) {
        if (fileId == null) return;
        jdbc.update("UPDATE mcap_source_file SET status = ?, message = ?, run_id = COALESCE(?, run_id),"
                + " trade_date = COALESCE(?, trade_date) WHERE id = ?",
            status, message, runId, tradeDate == null ? null : Date.valueOf(tradeDate), fileId);
    }

    // ---------------------------------------------------------------- one day

    /**
     * Processes NSE's market-cap file (and optionally sec_bhavdata_full) for {@code date}.
     * A test run is checked exactly like a real one but is never released.
     */
    /** Our released close for a company on an earlier trade date; null when that day is not released here. */
    BigDecimal earlierClose(String segmentCode, String isin, LocalDate tradeDate) {
        List<BigDecimal> c = jdbc.queryForList("SELECT d.close_price FROM mcap_daily d JOIN mcap_run r ON r.id = d.run_id"
            + " WHERE r.segment_code = ? AND r.trade_date = ? AND r.status = 'RELEASED' AND d.isin = ?",
            BigDecimal.class, segmentCode, Date.valueOf(tradeDate), isin);
        return c.isEmpty() ? null : c.get(0);
    }

    public Result process(String segmentCode, LocalDate date, byte[] mcapCsv, byte[] bhavCsv, boolean test, Long userId) {
        requireActive(segmentCode, test);
        long runId = jdbc.queryForObject(
            "INSERT INTO mcap_run (segment_code, trade_date, status, is_test, started_by) VALUES (?, ?, 'STARTED', ?, ?) RETURNING id",
            Long.class, segmentCode, Date.valueOf(date), test, userId);
        try {
            McapFiles.McapFile file = McapFiles.parseMcap(mcapCsv, date);
            McapFiles.BhavFile bhav = bhavCsv == null ? null : McapFiles.parseBhav(bhavCsv, date);
            Map<String, Object> prev = previousReleased(segmentCode, date);
            Map<String, BigDecimal> prevRs = prev == null ? Map.of() : mcapByIsin(((Number) prev.get("id")).longValue());

            McapRules.Day day = McapRules.build(file, isinsFor(file, date), bhav, allowedSeries(), tolerance(),
                decimal("mcap.daily_move_pct", "25"), prevRs, (isin, last) -> earlierClose(segmentCode, isin, last));

            List<McapRules.Issue> issues = new ArrayList<>(day.issues());
            String error = null, why = null;
            if (prev != null && prev.get("rows_in_file") != null) {
                int before = ((Number) prev.get("rows_in_file")).intValue();
                BigDecimal change = before == 0 ? BigDecimal.ZERO : McapRules.pct(BigDecimal.valueOf(day.rowsInFile()), BigDecimal.valueOf(before));
                int companiesBefore = prev.get("rows_stored") == null ? 0 : ((Number) prev.get("rows_stored")).intValue();
                if (McapRules.rowCountStops(before, day.rowsInFile(), companiesBefore, day.records().size(), decimal("mcap.row_change_pct", "5"))) {
                    error = "E103";
                    why = "Row count changed " + change.setScale(2, java.math.RoundingMode.HALF_UP) + "% from the previous released day ("
                        + before + " to " + day.rowsInFile() + ").";
                    issues.add(new McapRules.Issue("E103", null, null, BigDecimal.valueOf(day.rowsInFile()), BigDecimal.valueOf(before), change, false, why));
                }
            }
            if (error == null && day.sourceFailures() > 0) {
                error = "E301";
                why = day.sourceFailures() + " compan" + (day.sourceFailures() == 1 ? "y differs" : "ies differ") + " from NSE's market cap by more than "
                    + tolerance().toPlainString() + "%.";
            }
            BigDecimal minCov = decimal("mcap.min_coverage_pct", "99.5");
            if (error == null && day.coveragePct().compareTo(minCov) < 0) {
                error = "E302";
                why = "Coverage " + day.coveragePct().toPlainString() + "% is below " + minCov.toPlainString() + "% ("
                    + day.records().size() + " of " + day.inScope() + " companies).";
                issues.add(new McapRules.Issue("E302", null, null, day.coveragePct(), minCov, null, false, why));
            }
            storeDay(runId, day, issues);

            if (test) {
                String st = error == null ? "TEST_PASSED" : "TEST_FAILED";
                finish(runId, st, error, error == null ? "Test run passed every check." : why, day);
                if (error == null) {
                    String[] p = split(segmentCode);
                    jdbc.update("UPDATE market_segment SET mcap_test_passed_at = now() WHERE exchange_code = ? AND code = ?", p[0], p[1]);
                }
                return new Result(runId, st, error, error == null ? "Test run passed every check." : why, day.records().size(), day.coveragePct());
            }
            if (error != null) {
                finish(runId, "FAILED", error, why + " The last released day stays on screen.", day);
                return new Result(runId, "FAILED", error, why, day.records().size(), day.coveragePct());
            }

            // Ranking, then its own checks, then the release in one transaction.
            RankSummary rs = rankRun(runId);
            String rankError = rs.problem();
            if (rankError != null) {
                String code = rankError.startsWith("E304") ? "E304" : "E303";
                jdbc.update("INSERT INTO mcap_validation (run_id, code, passed, message) VALUES (?, ?, FALSE, ?)", runId, code, rankError);
                finish(runId, "FAILED", code, rankError + " The last released day stays on screen.", day);
                return new Result(runId, "FAILED", code, rankError, day.records().size(), day.coveragePct());
            }
            release(runId, segmentCode, date, day);
            reRankLatestIfOlder(segmentCode, date);
            return new Result(runId, "RELEASED", null, "Released: " + day.records().size() + " companies, coverage "
                + day.coveragePct().toPlainString() + "%, largest difference from NSE "
                + day.maxDiffPct().setScale(6, java.math.RoundingMode.HALF_UP).toPlainString() + "%.", day.records().size(), day.coveragePct());
        } catch (McapFiles.FileError e) {
            jdbc.update("INSERT INTO mcap_validation (run_id, code, passed, message) VALUES (?, ?, FALSE, ?)", runId, e.code, e.getMessage());
            jdbc.update("UPDATE mcap_run SET status = ?, error_code = ?, message = ?, finished_at = now() WHERE id = ?",
                test ? "TEST_FAILED" : "FAILED", e.code, e.getMessage(), runId);
            return new Result(runId, test ? "TEST_FAILED" : "FAILED", e.code, e.getMessage(), 0, null);
        } catch (RuntimeException e) {
            log.warn("market cap run {} for {} {} failed", runId, segmentCode, date, e);
            jdbc.update("UPDATE mcap_run SET status = ?, error_code = 'E500', message = ?, finished_at = now() WHERE id = ?",
                test ? "TEST_FAILED" : "FAILED", "Stopped by an error: " + e.getMessage(), runId);
            return new Result(runId, test ? "TEST_FAILED" : "FAILED", "E500", e.getMessage(), 0, null);
        }
    }

    private void storeDay(long runId, McapRules.Day day, List<McapRules.Issue> issues) {
        List<Object[]> rows = new ArrayList<>();
        for (McapRules.Record r : day.records())
            rows.add(new Object[]{runId, r.isin(), r.symbol(), r.series(), r.close(),
                r.lastTradeDate() == null ? null : Date.valueOf(r.lastTradeDate()), r.issuedShares(), r.faceValue(),
                r.publishedRs(), r.bhavClose(), r.diffPct()});
        jdbc.batchUpdate("INSERT INTO mcap_daily (run_id, isin, symbol, series, close_price, last_trade_date, issued_shares, face_value,"
            + " published_mcap_rs, bhav_close, diff_pct) VALUES (?,?,?,?,?,?,?,?,?,?,?)", rows);
        List<Object[]> v = new ArrayList<>();
        for (McapRules.Issue i : issues)
            v.add(new Object[]{runId, i.code(), i.isin(), i.symbol(), i.ours(), i.published(), i.diffPct(), i.passed(), i.message()});
        if (issues.stream().noneMatch(i -> !i.passed()))
            v.add(new Object[]{runId, "PASS", null, null, day.maxDiffPct(), null, null, true,
                "All " + day.records().size() + " companies within the tolerance of NSE's market cap; coverage " + day.coveragePct().toPlainString() + "%."});
        jdbc.batchUpdate("INSERT INTO mcap_validation (run_id, code, isin, symbol, ours, published, diff_pct, passed, message)"
            + " VALUES (?,?,?,?,?,?,?,?,?)", v);
    }

    private void finish(long runId, String status, String code, String message, McapRules.Day day) {
        jdbc.update("UPDATE mcap_run SET status = ?, error_code = ?, message = ?, rows_in_file = ?, rows_stored = ?,"
                + " rows_failed = ?, coverage_pct = ?, max_diff_pct = ?, finished_at = now() WHERE id = ?",
            status, code, message, day.rowsInFile(), day.records().size(), day.sourceFailures(), day.coveragePct(), day.maxDiffPct(), runId);
    }

    private void release(long runId, String segmentCode, LocalDate date, McapRules.Day day) {
        tx.executeWithoutResult(s -> {
            jdbc.update("UPDATE mcap_run SET status = 'SUPERSEDED' WHERE segment_code = ? AND trade_date = ? AND status = 'RELEASED'",
                segmentCode, Date.valueOf(date));
            finish(runId, "RELEASED", null, "Released.", day);
        });
    }

    // ---------------------------------------------------------------- ranking

    public record RankSummary(int companies, int large, int mid, int small, int amfiOnly, int days, int periodDays,
                              Long amfiListId, String problem) {}

    /**
     * Ranks every company for the run's half-year: the average of its daily market caps over the released
     * days of the period (this run counted in place of any earlier run for the same day), plus AMFI's own
     * average for companies not listed on NSE. Writes mcap_ranking for the run.
     */
    public RankSummary rankRun(long runId) {
        Map<String, Object> run = jdbc.queryForMap("SELECT segment_code, trade_date FROM mcap_run WHERE id = ?", runId);
        String seg = (String) run.get("segment_code");
        LocalDate date = ((Date) run.get("trade_date")).toLocalDate();
        LocalDate ps = McapRules.periodStart(date);

        List<Map<String, Object>> avgs = jdbc.queryForList(
            "WITH runs AS (SELECT id FROM mcap_run WHERE segment_code = ? AND trade_date BETWEEN ? AND ?"
                + " AND ((status = 'RELEASED' AND trade_date <> ?) OR id = ?))"
                + " SELECT d.isin, MAX(d.symbol) AS symbol, AVG(d.mcap_rs) AS avg_rs, COUNT(*) AS days"
                + " FROM mcap_daily d WHERE d.run_id IN (SELECT id FROM runs) GROUP BY d.isin",
            seg, Date.valueOf(ps), Date.valueOf(date), Date.valueOf(date), runId);
        int runDays = jdbc.queryForObject("SELECT COUNT(*) FROM mcap_run WHERE segment_code = ? AND trade_date BETWEEN ? AND ?"
            + " AND ((status = 'RELEASED' AND trade_date <> ?) OR id = ?)", Integer.class,
            seg, Date.valueOf(ps), Date.valueOf(date), Date.valueOf(date), runId);
        int periodDays = tradingDays(ps, date).size();

        Map<String, String> names = new HashMap<>();
        jdbc.query("SELECT isin, MAX(company_name) FROM stock_master WHERE exchange = 'NSE' AND COALESCE(isin, '') <> '' GROUP BY isin",
            rs -> { names.put(rs.getString(1).trim().toUpperCase(Locale.ROOT), rs.getString(2)); });

        List<McapRules.Average> list = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Map<String, Object> a : avgs) {
            String isin = ((String) a.get("isin")).trim();
            seen.add(isin);
            list.add(new McapRules.Average(isin, (String) a.get("symbol"), names.get(isin),
                McapRules.crore((BigDecimal) a.get("avg_rs")), ((Number) a.get("days")).intValue(), "DAILY_PRICE"));
        }

        Long listId = amfiListFor(date);
        Map<String, Map<String, Object>> amfi = new HashMap<>();
        int amfiOnly = 0;
        if (listId != null) {
            for (Map<String, Object> e : jdbc.queryForList(
                "SELECT isin, rank, company_name, nse_symbol, avg_mcap_cr, category FROM amfi_mcap WHERE list_id = ?", listId))
                amfi.put(((String) e.get("isin")).trim().toUpperCase(Locale.ROOT), e);
            for (Map.Entry<String, Map<String, Object>> e : amfi.entrySet()) {
                if (seen.contains(e.getKey()) || names.containsKey(e.getKey())) continue;   // listed on NSE: our own figure, or none
                Object avg = e.getValue().get("avg_mcap_cr");
                if (!(avg instanceof BigDecimal b) || b.signum() <= 0) continue;
                list.add(new McapRules.Average(e.getKey(), (String) e.getValue().get("nse_symbol"),
                    (String) e.getValue().get("company_name"), b, 0, "AMFI_AVERAGE"));
                amfiOnly++;
            }
        }

        List<McapRules.Ranked> ranked = McapRules.rank(list);
        List<Object[]> rows = new ArrayList<>();
        int large = 0, mid = 0, small = 0;
        String mismatch = null;
        for (McapRules.Ranked r : ranked) {
            Map<String, Object> a = amfi.get(r.avg().isin());
            String official = a == null ? null : (String) a.get("category");
            Integer officialRank = a == null || a.get("rank") == null ? null : ((Number) a.get("rank")).intValue();
            switch (r.category()) { case "LARGE" -> large++; case "MID" -> mid++; default -> small++; }
            rows.add(new Object[]{runId, r.avg().isin(), r.avg().symbol(), r.avg().company(), Date.valueOf(ps), r.avg().avgCr(),
                r.avg().days(), periodDays, r.avg().basis(), r.rank(), r.category(), officialRank, official, listId});
        }
        tx.executeWithoutResult(s -> {
            jdbc.update("DELETE FROM mcap_ranking WHERE run_id = ?", runId);
            jdbc.batchUpdate("INSERT INTO mcap_ranking (run_id, isin, symbol, company_name, period_start, avg_mcap_cr, days, period_days,"
                + " basis, rank, category, official_rank, official_category, amfi_list_id) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)", rows);
        });
        // Check 4: every official category stored equals AMFI's entry for that ISIN.
        if (listId != null) {
            Integer bad = jdbc.queryForObject("SELECT COUNT(*) FROM mcap_ranking r JOIN amfi_mcap a ON a.list_id = r.amfi_list_id AND a.isin = r.isin"
                + " WHERE r.run_id = ? AND r.official_category IS DISTINCT FROM a.category", Integer.class, runId);
            if (bad != null && bad > 0) mismatch = "E304: " + bad + " official categories differ from the AMFI list.";
        }
        String problem = mismatch;
        if (problem == null && ranked.size() >= 250 && (large != 100 || mid != 150))
            problem = "E303: the ranking has " + large + " large and " + mid + " mid caps, not 100 and 150.";
        if (problem == null && ranked.size() < 250)
            problem = "E303: only " + ranked.size() + " companies could be ranked; 250 are needed for 100 large and 150 mid caps.";
        return new RankSummary(ranked.size(), large, mid, small, amfiOnly, runDays, periodDays, listId, problem);
    }

    /** After an older day is released, the newest released day's ranking must include it. */
    private void reRankLatestIfOlder(String seg, LocalDate date) {
        List<Long> later = jdbc.queryForList("SELECT id FROM mcap_run WHERE segment_code = ? AND status = 'RELEASED' AND trade_date > ?"
            + " AND trade_date <= ? ORDER BY trade_date DESC LIMIT 1", Long.class, seg, Date.valueOf(date),
            Date.valueOf(McapRules.periodStart(date).plusMonths(6).minusDays(1)));
        if (!later.isEmpty()) rankRun(later.get(0));
    }

    /** Re-ranks the newest released day; used by "Recompute" after a backfill. */
    public RankSummary recompute(String segmentCode) {
        requireActive(segmentCode, false);
        List<Long> id = jdbc.queryForList("SELECT id FROM mcap_run WHERE segment_code = ? AND status = 'RELEASED'"
            + " ORDER BY trade_date DESC LIMIT 1", Long.class, segmentCode);
        if (id.isEmpty()) throw new Refused("E403", "No released day yet in " + segmentCode + ".");
        return rankRun(id.get(0));
    }

    // ---------------------------------------------------------------- lookups

    public Long amfiListFor(LocalDate date) {
        List<Long> l = jdbc.queryForList("SELECT id FROM amfi_mcap_list WHERE as_on <= ? ORDER BY as_on DESC, uploaded_at DESC LIMIT 1",
            Long.class, Date.valueOf(date));
        return l.isEmpty() ? null : l.get(0);
    }

    /** The stock master's ISINs, with that day's own NSE bhavcopy filling in symbols the master no longer has. */
    private Map<String, String> isinsFor(McapFiles.McapFile file, LocalDate date) {
        Map<String, String> known = isinBySymbol();
        Set<String> series = new HashSet<>();
        for (String x : allowedSeries()) series.add(x.toUpperCase(Locale.ROOT));
        boolean unknown = file.rows().stream().anyMatch(r -> series.contains(r.series()) && !known.containsKey(r.symbol()));
        if (unknown) dayIsins.of(date).forEach(known::putIfAbsent);
        return known;
    }

    Map<String, String> isinBySymbol() {
        Map<String, String> m = new HashMap<>();
        jdbc.query("SELECT UPPER(TRIM(symbol)), UPPER(TRIM(isin)) FROM stock_master WHERE exchange = 'NSE' AND COALESCE(isin, '') <> ''",
            rs -> { m.putIfAbsent(rs.getString(1), rs.getString(2)); });
        return m;
    }

    private Map<String, Object> previousReleased(String seg, LocalDate date) {
        List<Map<String, Object>> r = jdbc.queryForList("SELECT id, rows_in_file, rows_stored FROM mcap_run WHERE segment_code = ? AND status = 'RELEASED'"
            + " AND trade_date < ? ORDER BY trade_date DESC LIMIT 1", seg, Date.valueOf(date));
        return r.isEmpty() ? null : r.get(0);
    }

    private Map<String, BigDecimal> mcapByIsin(long runId) {
        Map<String, BigDecimal> m = new HashMap<>();
        jdbc.query("SELECT isin, mcap_rs FROM mcap_daily WHERE run_id = ?", rs -> { m.put(rs.getString(1).trim(), rs.getBigDecimal(2)); }, runId);
        return m;
    }

    /** Weekdays from {@code from} to {@code to} that are not NSE cash-market holidays. */
    public List<LocalDate> tradingDays(LocalDate from, LocalDate to) {
        Set<LocalDate> hol = new HashSet<>(jdbc.queryForList(
            "SELECT DISTINCT holiday_date FROM market_holidays WHERE exchange = 'NSE' AND segment = 'CM' AND holiday_date BETWEEN ? AND ?",
            LocalDate.class, Date.valueOf(from), Date.valueOf(to)));
        List<LocalDate> out = new ArrayList<>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1))
            if (d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY && !hol.contains(d)) out.add(d);
        return out;
    }

    List<String> allowedSeries() {
        return Arrays.stream(config.getString("mcap.allowed_series", "EQ,BE,BZ").split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    BigDecimal tolerance() { return decimal("mcap.tolerance_pct", "0.01"); }

    private BigDecimal decimal(String key, String def) {
        try { return new BigDecimal(config.getString(key, def).trim()); } catch (Exception e) { return new BigDecimal(def); }
    }

    static String[] split(String segmentCode) {
        int i = segmentCode == null ? -1 : segmentCode.indexOf('_');
        if (i <= 0) throw new Refused("E400", "Segment codes look like NSE_CASH, not '" + segmentCode + "'.");
        return new String[]{segmentCode.substring(0, i).toUpperCase(Locale.ROOT), segmentCode.substring(i + 1).toUpperCase(Locale.ROOT)};
    }

    static String sha256(byte[] b) {
        try {
            StringBuilder s = new StringBuilder();
            for (byte x : MessageDigest.getInstance("SHA-256").digest(b)) s.append(String.format("%02x", x));
            return s.toString();
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
}
