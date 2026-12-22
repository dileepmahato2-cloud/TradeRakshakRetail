package com.traderakshak.service.mcap;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Date;
import java.time.LocalDate;
import java.util.*;

/** What the screens read. Only released days are shown; a disabled segment returns nothing. */
@Service
@RequiredArgsConstructor
public class McapQuery {

    private final JdbcTemplate jdbc;
    private final McapService mcap;

    private static final Map<String, String> SORTS = Map.of(
        "symbol", "d.symbol", "company", "company", "close", "d.close_price", "mcap", "d.mcap_rs",
        "official", "official_order", "indicative", "r.rank", "date", "run_date");

    /** The released run shown for a date: the newest released day on or before it. */
    public Map<String, Object> releasedRun(String seg, LocalDate date) {
        List<Map<String, Object>> r = rows(
            "SELECT id, trade_date, finished_at, rows_stored, coverage_pct, max_diff_pct FROM mcap_run WHERE segment_code = ? AND status = 'RELEASED'"
                + (date == null ? "" : " AND trade_date <= ?") + " ORDER BY trade_date DESC LIMIT 1",
            date == null ? new Object[]{seg} : new Object[]{seg, Date.valueOf(date)});
        return r.isEmpty() ? null : r.get(0);
    }

    public Map<String, Object> list(String seg, LocalDate date, String category, String categoryType, String search,
                                    String sort, int page, int size) {
        mcap.requireActive(seg, false);
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> run = releasedRun(seg, date);
        out.put("segment", seg);
        out.put("run", run);
        out.put("latestFailure", latestFailure(seg));
        if (run == null) { out.put("rows", List.of()); out.put("total", 0); return out; }
        long runId = ((Number) run.get("id")).longValue();
        out.put("ranking", rankingSummary(runId));

        StringBuilder where = new StringBuilder(" WHERE d.run_id = ?");
        List<Object> args = new ArrayList<>(List.of(runId));
        if (search != null && !search.isBlank()) {
            where.append(" AND (d.symbol ILIKE ? OR r.company_name ILIKE ? OR d.isin ILIKE ?)");
            String s = "%" + search.trim().replace("%", "") + "%";
            args.add(s); args.add(s); args.add(s);
        }
        if (category != null && List.of("LARGE", "MID", "SMALL").contains(category.toUpperCase(Locale.ROOT))) {
            where.append("indicative".equalsIgnoreCase(categoryType) ? " AND r.category = ?" : " AND r.official_category = ?");
            args.add(category.toUpperCase(Locale.ROOT));
        }
        String[] sp = (sort == null || sort.isBlank() ? "mcap,desc" : sort).split(",");
        String col = SORTS.getOrDefault(sp[0].trim().toLowerCase(Locale.ROOT), "d.mcap_rs");
        String dir = sp.length > 1 && "asc".equalsIgnoreCase(sp[1].trim()) ? "ASC" : "DESC";
        size = Math.max(1, Math.min(size, 200));
        page = Math.max(0, page);

        String from = " FROM mcap_daily d LEFT JOIN mcap_ranking r ON r.run_id = d.run_id AND r.isin = d.isin";
        Integer total = jdbc.queryForObject("SELECT COUNT(*)" + from + where, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size); pageArgs.add(page * size);
        out.put("rows", rows(
            "SELECT d.symbol, d.isin, COALESCE(r.company_name, d.symbol) AS company, d.series, d.close_price, d.last_trade_date,"
                + " ROUND(d.mcap_rs / 10000000, 2) AS mcap_cr, r.official_category, r.category AS indicative_category, r.rank,"
                + " CASE r.official_category WHEN 'LARGE' THEN 1 WHEN 'MID' THEN 2 WHEN 'SMALL' THEN 3 ELSE 4 END AS official_order,"
                + " CAST(? AS DATE) AS run_date" + from + where + " ORDER BY " + col + " " + dir + " NULLS LAST, d.symbol LIMIT ? OFFSET ?",
            prepend(Date.valueOf((String) run.get("trade_date")), pageArgs)));
        out.put("total", total == null ? 0 : total);
        out.put("page", page);
        out.put("size", size);
        return out;
    }

    public Map<String, Object> detail(String seg, String symbol) {
        mcap.requireActive(seg, false);
        Map<String, Object> run = releasedRun(seg, null);
        if (run == null) throw new McapService.Refused("E403", "No released day yet in " + seg + ".");
        long runId = ((Number) run.get("id")).longValue();
        List<Map<String, Object>> d = rows(
            "SELECT d.*, ROUND(d.mcap_rs / 10000000, 2) AS mcap_cr, ROUND(d.published_mcap_rs / 10000000, 2) AS published_mcap_cr,"
                + " r.company_name, r.avg_mcap_cr, r.days, r.period_days, r.period_start, r.basis, r.rank, r.category, r.official_rank,"
                + " r.official_category, l.as_on AS amfi_as_on"
                + " FROM mcap_daily d LEFT JOIN mcap_ranking r ON r.run_id = d.run_id AND r.isin = d.isin"
                + " LEFT JOIN amfi_mcap_list l ON l.id = r.amfi_list_id WHERE d.run_id = ? AND UPPER(d.symbol) = UPPER(?)",
            runId, symbol);
        if (d.isEmpty()) throw new McapService.Refused("E404", symbol + " has no market cap on " + run.get("trade_date") + " in " + seg + ".");
        Map<String, Object> out = new LinkedHashMap<>(d.get(0));
        out.put("trade_date", run.get("trade_date"));
        out.put("validation", rows(
            "SELECT code, ours, published, diff_pct, passed, message FROM mcap_validation WHERE run_id = ? AND (isin = ? OR (isin IS NULL AND code IN ('PASS','E302','E303','E304')))"
                + " ORDER BY passed, code", runId, d.get(0).get("isin")));
        out.put("run", run);
        return out;
    }

    /** Files received are paged here, not on the screen: one long backfill brings hundreds. */
    static final int FILES_PER_PAGE = 10;

    /** The page to show: a page past the end becomes the last one. */
    static int clampPage(int page, long total, int size) {
        long last = total <= 0 ? 0 : (total - 1) / size;
        return (int) Math.max(0, Math.min(page, last));
    }

    public Map<String, Object> backfill(String seg, LocalDate from, LocalDate to, int filePage) {
        mcap.requireActive(seg, false);
        LocalDate today = LocalDate.now(McapIntake.IST);
        if (to == null) to = today;
        if (from == null) from = McapRules.periodStart(to);
        if (from.isAfter(to)) throw new McapService.Refused("E400", "The From date is after the To date.");
        if (from.plusYears(5).isBefore(to)) throw new McapService.Refused("E400", "Choose a period of five years or less.");
        Map<LocalDate, String> status = new HashMap<>();
        Map<LocalDate, String> why = new HashMap<>();
        for (Map<String, Object> r : rows(
            "SELECT DISTINCT ON (trade_date) trade_date, status, error_code, message FROM mcap_run WHERE segment_code = ? AND NOT is_test"
                + " AND trade_date BETWEEN ? AND ? AND status IN ('RELEASED','FAILED')"
                + " ORDER BY trade_date, (status = 'RELEASED') DESC, started_at DESC", seg, Date.valueOf(from), Date.valueOf(to))) {
            LocalDate d = LocalDate.parse((String) r.get("trade_date"));
            status.put(d, "RELEASED".equals(r.get("status")) ? "LOADED" : "FAILED");
            if (!"RELEASED".equals(r.get("status"))) why.put(d, r.get("error_code") + ": " + r.get("message"));
        }
        List<Map<String, Object>> days = new ArrayList<>();
        int loaded = 0, failed = 0, missing = 0;
        for (LocalDate d : mcap.tradingDays(from, to)) {
            String s = status.getOrDefault(d, "MISSING");
            switch (s) { case "LOADED" -> loaded++; case "FAILED" -> failed++; default -> missing++; }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("date", d.toString());
            m.put("status", s);
            if (why.containsKey(d)) m.put("reason", why.get(d));
            days.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("segment", seg);
        out.put("from", from.toString());
        out.put("to", to.toString());
        out.put("days", days);
        out.put("loaded", loaded);
        out.put("failed", failed);
        out.put("missing", missing);
        Long files = jdbc.queryForObject("SELECT count(*) FROM mcap_source_file WHERE segment_code = ?", Long.class, seg);
        long filesTotal = files == null ? 0 : files;
        int page = clampPage(filePage, filesTotal, FILES_PER_PAGE);
        out.put("filesTotal", filesTotal);
        out.put("filesPage", page);
        out.put("filesSize", FILES_PER_PAGE);
        out.put("files", rows("SELECT id, file_name, file_kind, received_via, received_at, trade_date, status, message, run_id"
            + " FROM mcap_source_file WHERE segment_code = ? ORDER BY received_at DESC, id DESC LIMIT ? OFFSET ?", seg, FILES_PER_PAGE, (long) page * FILES_PER_PAGE));
        List<Map<String, Object>> job = rows("SELECT id, status, from_date, to_date, days_total, days_done, days_loaded, days_failed,"
            + " current_day, stop_requested, message, started_at, finished_at FROM mcap_backfill_job WHERE segment_code = ?"
            + " ORDER BY started_at DESC LIMIT 1", seg);
        out.put("job", job.isEmpty() ? null : job.get(0));
        out.put("dropFolder", null);
        return out;
    }

    /** Every segment with its switch, reader and latest market-cap state. Nothing is hidden. */
    public List<Map<String, Object>> segments() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> s : rows(
            "SELECT s.exchange_code, s.code, s.label, s.is_enabled AS segment_enabled, e.is_enabled AS exchange_enabled,"
                + " s.mcap_reader, s.mcap_validation_source, s.mcap_test_passed_at, s.note, e.name AS exchange_name"
                + " FROM market_segment s JOIN exchange e ON e.code = s.exchange_code ORDER BY s.sort_order, s.code")) {
            String code = s.get("exchange_code") + "_" + s.get("code");
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", code);
            m.put("exchange", s.get("exchange_code"));
            m.put("segment", s.get("code"));
            m.put("label", s.get("exchange_code") + " · " + cap((String) s.get("label")));
            boolean enabled = Boolean.TRUE.equals(s.get("segment_enabled")) && Boolean.TRUE.equals(s.get("exchange_enabled"));
            m.put("enabled", enabled);
            m.put("mcapReader", s.get("mcap_reader"));
            m.put("validationSource", s.get("mcap_validation_source"));
            m.put("testPassedAt", s.get("mcap_test_passed_at"));
            m.put("note", s.get("note"));
            m.put("mcapActive", enabled && s.get("mcap_reader") != null);
            if (enabled && s.get("mcap_reader") != null) {
                Map<String, Object> run = releasedRun(code, null);
                m.put("lastReleased", run == null ? null : run.get("trade_date"));
            }
            out.add(m);
        }
        return out;
    }

    private Map<String, Object> rankingSummary(long runId) {
        return row("SELECT COUNT(*) AS companies, COUNT(*) FILTER (WHERE basis = 'AMFI_AVERAGE') AS amfi_only,"
            + " MAX(days) AS days, MAX(period_days) AS period_days, MIN(period_start) AS period_start,"
            + " MAX(amfi_list_id) AS amfi_list_id, (SELECT as_on FROM amfi_mcap_list WHERE id = MAX(r.amfi_list_id)) AS amfi_as_on"
            + " FROM mcap_ranking r WHERE run_id = ?", runId);
    }

    private Map<String, Object> latestFailure(String seg) {
        List<Map<String, Object>> f = rows("SELECT trade_date, error_code, message, finished_at FROM mcap_run"
            + " WHERE segment_code = ? AND status = 'FAILED' AND NOT is_test AND trade_date > COALESCE((SELECT MAX(trade_date) FROM mcap_run"
            + " WHERE segment_code = ? AND status = 'RELEASED'), DATE '1900-01-01') ORDER BY trade_date DESC LIMIT 1", seg, seg);
        return f.isEmpty() ? null : f.get(0);
    }

    private static Object[] prepend(Object first, List<Object> rest) {
        List<Object> l = new ArrayList<>(rest.size() + 1);
        l.add(first);
        l.addAll(rest);
        return l.toArray();
    }

    /**
     * Database reads for the API, with dates and times turned into text (yyyy-MM-dd, and yyyy-MM-dd HH:mm:ss for
     * times). This app's JSON mapper writes a java.sql.Date as epoch milliseconds, which showed on screen as
     * "Trade date 1796322600000".
     */
    private List<Map<String, Object>> rows(String sql, Object... args) {
        List<Map<String, Object>> in = jdbc.queryForList(sql, args);
        List<Map<String, Object>> out = new ArrayList<>(in.size());
        for (Map<String, Object> m : in) out.add(text(m));
        return out;
    }

    private Map<String, Object> row(String sql, Object... args) {
        return text(jdbc.queryForMap(sql, args));
    }

    /** The clock time in India, whatever zone the server runs in: the live server is on UTC and showed 18:08 for 23:38. */
    static String istText(java.sql.Timestamp t) {
        return t.toInstant().atZone(McapIntake.IST).toLocalDateTime().withNano(0).toString().replace('T', ' ');
    }

    private static Map<String, Object> text(Map<String, Object> m) {
        Map<String, Object> out = new LinkedHashMap<>(m.size());
        for (Map.Entry<String, Object> e : m.entrySet()) {
            Object v = e.getValue();
            if (v instanceof java.sql.Date d) v = d.toLocalDate().toString();
            else if (v instanceof java.sql.Timestamp t) v = istText(t);
            else if (v instanceof java.time.temporal.TemporalAccessor ta) v = ta.toString().replace('T', ' ');
            out.put(e.getKey(), v);
        }
        return out;
    }

    private static String cap(String s) { return s == null || s.isEmpty() ? "" : Character.toUpperCase(s.charAt(0)) + s.substring(1); }
}
