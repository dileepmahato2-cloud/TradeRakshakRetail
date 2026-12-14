package com.traderakshak.service;

import com.traderakshak.entity.User;
import com.traderakshak.exception.TradeRakshakException;
import com.traderakshak.security.AccessGuard;
import com.traderakshak.util.DateUtil;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.streaming.SXSSFSheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.*;
import java.util.stream.Collectors;

/**
 * The Qualified Stocks screen and its files: what each list held at 3:15 PM, as stored by
 * {@link QualifiedStocksRecorder}. Reads only; nothing here decides which stock qualifies.
 *
 * <p>Screen and file use the same query and the same {@link #COLUMNS}, so they cannot differ. A column
 * marked admin never reaches anyone else: each query only selects the columns its reader may see.
 */
@Service
public class QualifiedStocksService {

    public static final int PAGE = 50;
    private static final int EXCEL_ROWS = 1_000_000;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd-MMM-yyyy", Locale.ENGLISH);

    /** @param type text, date, number (2 decimals) or whole */
    record Column(String key, String label, String type, boolean admin, String sql) {}

    private static String figure(String key) { return "CAST(q.admin_detail->>'" + key + "' AS double precision)"; }

    private static final List<Column> COLUMNS = List.of(
        new Column("date", "Date", "date", false, "q.qualified_date"),
        new Column("time", "Time (IST)", "text", false, "to_char(q.qualified_at AT TIME ZONE 'Asia/Kolkata','HH12:MI AM')"),
        new Column("symbol", "Symbol", "text", false, "q.symbol"),
        new Column("stock_name", "Stock name", "text", false, "COALESCE(q.stock_name,'')"),
        new Column("list", "List", "text", false, null),                      // the name depends on the reader
        new Column("signal", "Signal", "text", false, "COALESCE(q.signal_label,'')"),
        new Column("price", "Price", "number", false, "q.price"),
        new Column("change_pct", "Change %", "number", false, "q.change_pct"),
        new Column("volume", "Volume", "whole", false, "q.volume"),
        new Column("sector", "Sector", "text", false, "COALESCE(q.sector,'')"),
        new Column("prev_close", "Previous close", "number", true, "q.prev_close"),
        new Column("rank", "Rank", "whole", true, "q.rank_no"),
        new Column("base_price", "Base price", "number", true, figure("base_price")),
        new Column("volume_ratio", "Volume ratio", "number", true, figure("volume_ratio")),
        new Column("rsi14", "RSI", "number", true, figure("rsi14")),
        new Column("stoch_k", "%K", "number", true, figure("stoch_k")),
        new Column("stoch_d", "%D", "number", true, figure("stoch_d")),
        new Column("source", "Source", "text", true, "CASE q.source_type WHEN 'SYSTEM' THEN 'Platform' ELSE 'User logic' END"),
        new Column("owner", "Owner", "text", true, "COALESCE(u.name,'')"),
        new Column("owner_role", "Owner role", "text", true, "COALESCE(r.label,'')"),
        new Column("institute", "Institute", "text", true, "COALESCE(i.name,'')"),
        new Column("origin", "Stored", "text", true, "CASE q.origin WHEN 'LIVE' THEN 'At 3:15 PM' WHEN 'LATE' THEN 'Later' ELSE 'Copied from history' END"));

    private static final String TABLES = " FROM qualified_stocks q "
        + "LEFT JOIN qualified_lists l ON q.source_type='SYSTEM' AND l.id=q.logic_id "
        + "LEFT JOIN scanner_strategies s ON q.source_type='USER_LOGIC' AND s.id=q.logic_id "
        + "LEFT JOIN users u ON u.id=q.owner_user_id LEFT JOIN acl_roles r ON r.code=u.role_code "
        + "LEFT JOIN institutions i ON i.id=q.institution_id ";

    /**
     * What the reader asked for.
     *
     * @param range latest, today, yesterday, week, month, all or custom (then from and to)
     * @param list  L and a list's number, U and a saved strategy's number, or empty for all
     */
    public record Query(String range, String from, String to, String list, String search, String sort, String dir,
                        String source, String owner, String role, String institute) {}

    private record Span(LocalDate from, LocalDate to) {}
    private record Where(String sql, List<Object> args) {}

    private final JdbcTemplate jdbc;
    private final MarketCalendarService calendar;
    private final AuditLog audit;
    private final TransactionTemplate oneView;

    public QualifiedStocksService(JdbcTemplate jdbc, MarketCalendarService calendar, AuditLog audit, PlatformTransactionManager tm) {
        this.jdbc = jdbc;
        this.calendar = calendar;
        this.audit = audit;
        // Total, rows and summary of one answer must describe the same moment.
        this.oneView = new TransactionTemplate(tm);
        this.oneView.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.oneView.setReadOnly(true);
    }

    LocalDateTime now() { return LocalDateTime.now(DateUtil.IST); }

    // ── The screen ───────────────────────────────────────────────────────────

    public Map<String, Object> page(User reader, Query q, int page) {
        return oneView.execute(tx -> {
            boolean admin = AccessGuard.operator(reader);
            Span span = span(q);
            Where w = where(reader, q, span);
            List<Column> columns = columns(admin);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("from", span.from.toString());
            out.put("to", span.to.toString());
            out.put("total", count(w));
            out.put("page_size", PAGE);
            out.put("columns", columns.stream().map(c -> Map.of("key", c.key, "label", c.label, "type", c.type)).toList());
            List<Object> args = new ArrayList<>(w.args);
            args.add(PAGE);
            args.add((long) Math.max(0, page) * PAGE);
            out.put("rows", jdbc.query(select(columns, admin) + w.sql + order(q, admin) + " LIMIT ? OFFSET ?", (rs, n) -> {
                Map<String, Object> row = new LinkedHashMap<>();
                for (Column c : columns) row.put(c.key, value(rs, c));
                return row;
            }, args.toArray()));
            return out;
        });
    }

    /** The days of the range with their counts, and why a day has none. */
    public Map<String, Object> summary(User reader, Query q) {
        return oneView.execute(tx -> {
            boolean admin = AccessGuard.operator(reader);
            Span span = span(q);
            List<Map<String, Object>> days = days(reader, q, span, admin);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("from", span.from.toString());
            out.put("to", span.to.toString());
            out.put("days", days);
            out.put("total", days.stream().mapToLong(d -> (Long) d.get("count")).sum());
            LocalDate first = firstDay();
            out.put("records_from", first == null ? null : first.toString());
            out.put("lists", choices(reader, admin));
            if (admin) {
                out.put("settings", jdbc.queryForList("SELECT id,internal_name,public_name,non_admin_view FROM qualified_lists ORDER BY display_order"));
                out.put("roles", jdbc.queryForList("SELECT DISTINCT r.code,r.label FROM qualified_stocks q JOIN users u ON u.id=q.owner_user_id JOIN acl_roles r ON r.code=u.role_code ORDER BY 2"));
                out.put("owners", jdbc.queryForList("SELECT DISTINCT u.id,u.name FROM qualified_stocks q JOIN users u ON u.id=q.owner_user_id ORDER BY 2"));
                out.put("institutes", jdbc.queryForList("SELECT DISTINCT i.id,i.name FROM qualified_stocks q JOIN institutions i ON i.id=q.institution_id ORDER BY 2"));
            }
            return out;
        });
    }

    private List<Map<String, Object>> choices(User reader, boolean admin) {
        List<Map<String, Object>> out = new ArrayList<>(jdbc.queryForList("SELECT 'L'||id AS key," + (admin ? "internal_name" : "public_name")
            + " AS label FROM qualified_lists WHERE ? OR non_admin_view ORDER BY display_order", admin));
        out.addAll(jdbc.queryForList("SELECT DISTINCT 'U'||s.id AS key,s.name AS label FROM scanner_strategies s "
            + "JOIN qualified_stocks q ON q.source_type='USER_LOGIC' AND q.logic_id=s.id WHERE ? OR q.owner_user_id=? ORDER BY 2", admin, reader.getId()));
        return out;
    }

    // ── Which rows ───────────────────────────────────────────────────────────

    private Span span(Query q) {
        LocalDate today = now().toLocalDate();
        String range = q.range == null || q.range.isBlank() ? "latest" : q.range;
        return switch (range) {
            // Until today's lists are taken, the latest day is the one before: an empty page helps nobody.
            case "latest" -> one(calendar.isTradingDay(today) && !now().toLocalTime().isBefore(QualifiedStocksRecorder.CUT_OFF) ? today : tradingDayBefore(today));
            case "today" -> one(today);
            case "yesterday" -> one(tradingDayBefore(today));
            case "week" -> new Span(today.minusDays(6), today);
            case "month" -> new Span(today.withDayOfMonth(1), today);
            case "all" -> { LocalDate first = firstDay(); yield new Span(first == null ? today : first, today); }
            case "custom" -> {
                LocalDate from = date(q.from), to = q.to == null || q.to.isBlank() ? from : date(q.to);
                if (to.isBefore(from)) throw new TradeRakshakException("DATE-002", "The To date is before the From date.");
                yield new Span(from, to);
            }
            default -> throw new TradeRakshakException("DATE-003", "Unknown range.");
        };
    }

    private static Span one(LocalDate d) { return new Span(d, d); }

    private LocalDate tradingDayBefore(LocalDate d) {
        for (int i = 0; i < 30; i++) { d = d.minusDays(1); if (calendar.isTradingDay(d)) return d; }
        return d;
    }

    private static LocalDate date(String v) {
        try { return LocalDate.parse(String.valueOf(v).trim()); }
        catch (Exception e) { throw new TradeRakshakException("DATE-001", "Please choose a date."); }
    }

    /** The first day of which a list was kept. */
    private LocalDate firstDay() {
        Date d = jdbc.queryForObject("SELECT LEAST((SELECT MIN(run_date) FROM qualified_runs),(SELECT MIN(qualified_date) FROM qualified_stocks))", Date.class);
        return d == null ? null : d.toLocalDate();
    }

    private Where where(User reader, Query q, Span span) {
        boolean admin = AccessGuard.operator(reader);
        List<Object> args = new ArrayList<>(List.of(Date.valueOf(span.from), Date.valueOf(span.to)));
        StringBuilder w = new StringBuilder(" WHERE q.qualified_date BETWEEN ? AND ?");
        if (!admin) { w.append(" AND ((q.source_type='SYSTEM' AND l.non_admin_view) OR q.owner_user_id=?)"); args.add(reader.getId()); }
        if (q.list != null && !q.list.isBlank()) {
            w.append(" AND q.source_type=? AND q.logic_id=?");
            args.add(q.list.startsWith("L") ? "SYSTEM" : "USER_LOGIC");
            args.add(number(q.list.substring(1)));
        }
        if (q.search != null && !q.search.isBlank()) {
            w.append(" AND (q.symbol ILIKE ? OR q.stock_name ILIKE ? OR q.sector ILIKE ?)");
            for (int i = 0; i < 3; i++) args.add(AuditLog.like(q.search));
        }
        if (admin) {
            if ("SYSTEM".equals(q.source) || "USER_LOGIC".equals(q.source)) { w.append(" AND q.source_type=?"); args.add(q.source); }
            if (q.owner != null && !q.owner.isBlank()) { w.append(" AND q.owner_user_id=?"); args.add(number(q.owner)); }
            if (q.institute != null && !q.institute.isBlank()) { w.append(" AND q.institution_id=?"); args.add(number(q.institute)); }
            if (q.role != null && !q.role.isBlank()) { w.append(" AND u.role_code=?"); args.add(q.role); }
        }
        return new Where(w.toString(), args);
    }

    private static long number(String v) {
        try { return Long.parseLong(v.trim()); } catch (NumberFormatException e) { throw new TradeRakshakException("QS-001", "That choice does not exist."); }
    }

    private static List<Column> columns(boolean admin) { return COLUMNS.stream().filter(c -> admin || !c.admin).toList(); }

    private static String sql(Column c, boolean admin) {
        return !c.key.equals("list") ? c.sql : "COALESCE(" + (admin ? "l.internal_name" : "l.public_name") + ",s.name,'Deleted logic')";
    }

    private static String select(List<Column> columns, boolean admin) {
        return "SELECT " + columns.stream().map(c -> sql(c, admin) + " AS " + c.key).collect(Collectors.joining(",")) + TABLES;
    }

    /** Days stay together, newest first, whatever the rows inside a day are sorted by. */
    private static String order(Query q, boolean admin) {
        Column by = columns(admin).stream().filter(c -> c.key.equals(q.sort) && !c.key.equals("date")).findFirst().orElse(null);
        return " ORDER BY q.qualified_date DESC," + (by == null ? "" : sql(by, admin) + ("desc".equals(q.dir) ? " DESC NULLS LAST," : " ASC NULLS LAST,")) + "q.symbol,q.id";
    }

    private static Object value(ResultSet rs, Column c) throws SQLException {
        if (c.type.equals("date")) return rs.getDate(c.key).toLocalDate().toString();
        if (c.type.equals("text")) return rs.getString(c.key);
        double v = rs.getDouble(c.key);
        return rs.wasNull() ? null : (Object) v;
    }

    private long count(Where w) {
        Long n = jdbc.queryForObject("SELECT COUNT(*)" + TABLES + w.sql, Long.class, w.args.toArray());
        return n == null ? 0 : n;
    }

    // ── Day by day ───────────────────────────────────────────────────────────

    /**
     * Newest first. {@code state}: OK (has rows), NONE (checked, nothing qualified), PENDING (today, not
     * run yet), FAILED (no usable prices, or the scan did not run), BEFORE (the list was not kept yet), HOLIDAY. A day that has rows still
     * names in {@code missing} the lists it lacks, so a short day is not mistaken for a full one.
     */
    private List<Map<String, Object>> days(User reader, Query q, Span span, boolean admin) {
        Where w = where(reader, q, span);
        Map<LocalDate, Long> counts = new HashMap<>();
        jdbc.query("SELECT q.qualified_date,COUNT(*)" + TABLES + w.sql + " GROUP BY 1",
            (RowCallbackHandler) rs -> counts.put(rs.getDate(1).toLocalDate(), rs.getLong(2)), w.args.toArray());

        boolean filtered = !admin ? false : notBlank(q.owner) || notBlank(q.role) || notBlank(q.institute) || "USER_LOGIC".equals(q.source);
        Map<Long, String> lists = new LinkedHashMap<>();
        if (!filtered && (q.list == null || q.list.isBlank() || q.list.startsWith("L")))
            jdbc.query("SELECT id," + (admin ? "internal_name" : "public_name") + " FROM qualified_lists WHERE (? OR non_admin_view) ORDER BY display_order",
                (RowCallbackHandler) rs -> {
                    if (q.list == null || q.list.isBlank() || q.list.equals("L" + rs.getLong(1))) lists.put(rs.getLong(1), rs.getString(2));
                }, admin);
        Map<LocalDate, Map<Long, String[]>> runs = new HashMap<>();
        jdbc.query("SELECT run_date,list_id,status,COALESCE(note,'') FROM qualified_runs WHERE run_date BETWEEN ? AND ?",
            (RowCallbackHandler) rs -> runs.computeIfAbsent(rs.getDate(1).toLocalDate(), d -> new HashMap<>())
                .put(rs.getLong(2), new String[]{rs.getString(3), rs.getString(4)}), Date.valueOf(span.from), Date.valueOf(span.to));
        // A list is only missed on a day when it was already being kept by then.
        Map<Long, LocalDate> since = new HashMap<>();
        jdbc.query("SELECT list_id,MIN(run_date) FROM qualified_runs GROUP BY 1", (RowCallbackHandler) rs -> since.put(rs.getLong(1), rs.getDate(2).toLocalDate()));

        LocalDateTime now = now();
        LocalDate today = now.toLocalDate(), first = firstDay(), last = span.to.isAfter(today) ? today : span.to;
        List<Map<String, Object>> out = new ArrayList<>();
        boolean single = span.from.equals(span.to);
        if (span.from.isAfter(today)) { out.add(day(span.from, 0, "FUTURE", List.of())); return out; }
        for (LocalDate d = last; !d.isBefore(span.from); d = d.minusDays(1)) {
            long n = counts.getOrDefault(d, 0L);
            if (first != null && d.isBefore(first) && !single) break;
            if (!calendar.isTradingDay(d) && n == 0) { if (single) out.add(day(d, 0, "HOLIDAY", List.of())); continue; }
            Map<Long, String[]> ran = runs.getOrDefault(d, Map.of());
            boolean open = d.equals(today) && now.toLocalTime().isBefore(QualifiedStocksRecorder.DEADLINE);
            List<String> missing = new ArrayList<>(), waiting = new ArrayList<>();
            int finished = 0;
            for (var list : lists.entrySet()) {
                String[] run = ran.get(list.getKey());
                if (run != null && !run[0].equals("FAILED")) finished++;
                else if (open) waiting.add(list.getValue());
                else if (run != null) missing.add(list.getValue() + (admin && !run[1].isEmpty() ? ": " + run[1] : ""));
                else if (since.containsKey(list.getKey()) && !d.isBefore(since.get(list.getKey()))) missing.add(list.getValue());
            }
            String state = n > 0 ? "OK" : !waiting.isEmpty() ? "PENDING" : finished > 0 || lists.isEmpty() ? "NONE" : missing.isEmpty() ? "BEFORE" : "FAILED";
            Map<String, Object> row = day(d, n, state, missing);
            if (n > 0 && !waiting.isEmpty()) row.put("waiting", waiting);
            out.add(row);
        }
        return out;
    }

    private static Map<String, Object> day(LocalDate d, long n, String state, List<String> missing) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("date", d.toString());
        out.put("label", DAY.format(d));
        out.put("weekday", d.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.ENGLISH));
        out.put("count", n);
        out.put("state", state);
        out.put("missing", missing);
        return out;
    }

    private static boolean notBlank(String v) { return v != null && !v.isBlank(); }

    static String words(Map<String, Object> d) {
        @SuppressWarnings("unchecked") List<String> missing = (List<String>) d.get("missing");
        String text = switch (String.valueOf(d.get("state"))) {
            case "NONE" -> "No stocks qualified on this date";
            case "PENDING" -> "Scan pending at 3:15 PM";
            case "FAILED" -> "The scan did not give a result on this date";
            case "HOLIDAY" -> "Market closed";
            case "FUTURE" -> "This date has not come yet";
            case "BEFORE" -> "Lists were not kept yet on this date";
            default -> "";
        };
        return d.containsKey("waiting") ? "Some lists are still pending" : missing.isEmpty() || text.startsWith("The scan") ? text
            : (text.isEmpty() ? "" : text + ". ") + "Not available: " + String.join(", ", missing);
    }

    // ── The files ────────────────────────────────────────────────────────────

    public record Export(Path file, String name, String type) {}

    /** Written to a temporary file first: a failure is reported as one, and never arrives as a short file. */
    public Export export(User reader, Query q, String format) {
        boolean excel = !"csv".equals(format);
        Span[] span = new Span[1];
        long[] rows = new long[1];
        Path file = oneView.execute(tx -> {
            Path out = null;
            try {
                boolean admin = AccessGuard.operator(reader);
                span[0] = span(q);
                Where w = where(reader, q, span[0]);
                long total = count(w);
                if (excel && total > EXCEL_ROWS) throw new TradeRakshakException("QS-002", "That is more than one Excel sheet can hold. Choose CSV or a shorter range.");
                out = Files.createTempFile("qualified-", excel ? ".xlsx" : ".csv");
                rows[0] = excel ? writeExcel(out, reader, q, w, admin, span[0]) : writeCsv(out, q, w, admin);
                if (rows[0] != total) throw new IllegalStateException("File has " + rows[0] + " rows, expected " + total);
                return out;
            } catch (IOException e) {
                delete(out);
                throw new UncheckedIOException(e);
            } catch (RuntimeException e) {
                delete(out);
                throw e;
            }
        });
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("from", span[0].from.toString());
        detail.put("to", span[0].to.toString());
        if (notBlank(q.list)) detail.put("list", q.list);
        if (notBlank(q.search)) detail.put("search", q.search);
        detail.put("format", excel ? "xlsx" : "csv");
        detail.put("rows", rows[0]);
        audit.record(reader, "QUALIFIED_STOCKS_DOWNLOAD", "FILE", null, "Qualified Stocks", null, detail);
        String days = DAY.format(span[0].from) + (span[0].from.equals(span[0].to) ? "" : "_to_" + DAY.format(span[0].to));
        return new Export(file, "qualified_stocks_" + days + (excel ? ".xlsx" : ".csv"),
            excel ? "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" : "text/csv;charset=UTF-8");
    }

    public static void delete(Path p) {
        if (p != null) try { Files.deleteIfExists(p); } catch (IOException ignored) { /* the system clears its temporary folder */ }
    }

    /** Row by row from the database, so a long range does not have to fit in memory. */
    private long each(List<Column> columns, boolean admin, Query q, Where w, RowCallbackHandler row) {
        long[] n = new long[1];
        jdbc.query(con -> {
            var ps = con.prepareStatement(select(columns, admin) + w.sql + order(q, admin));
            ps.setFetchSize(500);
            for (int i = 0; i < w.args.size(); i++) ps.setObject(i + 1, w.args.get(i));
            return ps;
        }, (RowCallbackHandler) rs -> { row.processRow(rs); n[0]++; });
        return n[0];
    }

    private long writeCsv(Path out, Query q, Where w, boolean admin) throws IOException {
        List<Column> columns = columns(admin);
        try (BufferedWriter f = Files.newBufferedWriter(out, StandardCharsets.UTF_8)) {
            f.write('﻿');                                                 // Excel reads the file as UTF-8 only with this
            f.write(columns.stream().map(Column::label).collect(Collectors.joining(",")) + "\r\n");
            return each(columns, admin, q, w, rs -> {
                StringBuilder line = new StringBuilder();
                for (Column c : columns) {
                    if (line.length() > 0 || c != columns.get(0)) line.append(',');
                    Object v = value(rs, c);
                    line.append(v == null ? "" : c.type.equals("date") ? DAY.format(LocalDate.parse((String) v)) : v instanceof Number x
                        ? new java.math.BigDecimal(x.doubleValue()).setScale(c.type.equals("whole") ? 0 : 2, java.math.RoundingMode.HALF_UP).toPlainString() : csv((String) v));
                }
                try { f.write(line.append("\r\n").toString()); } catch (IOException e) { throw new UncheckedIOException(e); }
            });
        }
    }

    /** Quoted, and never something a spreadsheet would run as a formula. */
    static String csv(String v) {
        String s = v.isEmpty() || "=+-@\t\r".indexOf(v.charAt(0)) < 0 ? v : "'" + v;
        return s.matches("[^\",\\r\\n]*") ? s : '"' + s.replace("\"", "\"\"") + '"';
    }

    private long writeExcel(Path out, User reader, Query q, Where w, boolean admin, Span span) throws IOException {
        List<Column> columns = columns(admin);
        SXSSFWorkbook book = new SXSSFWorkbook(200);
        try (OutputStream f = Files.newOutputStream(out)) {
            Map<String, CellStyle> styles = styles(book);
            SXSSFSheet sheet = book.createSheet("Qualified Stocks");
            header(sheet, styles.get("head"), columns.stream().map(Column::label).toList());
            for (int i = 0; i < columns.size(); i++)
                sheet.setColumnWidth(i, 256 * (columns.get(i).key.equals("stock_name") ? 34 : Set.of("list", "sector", "owner", "institute").contains(columns.get(i).key) ? 24 : 14));
            int[] at = {1};
            long n = each(columns, admin, q, w, rs -> {
                Row row = sheet.createRow(at[0]++);
                for (int i = 0; i < columns.size(); i++) {
                    Column c = columns.get(i);
                    Object v = value(rs, c);
                    Cell cell = row.createCell(i);
                    cell.setCellStyle(styles.get(c.type));
                    if (v instanceof Number x) cell.setCellValue(x.doubleValue());
                    else if (v != null && c.type.equals("date")) cell.setCellValue(LocalDate.parse((String) v));
                    else if (v != null) cell.setCellValue((String) v);          // a text cell: Excel never runs it
                }
            });
            sheet.setAutoFilter(new CellRangeAddress(0, Math.max(1, at[0] - 1), 0, columns.size() - 1));

            SXSSFSheet sum = book.createSheet("Date-wise Summary");
            header(sum, styles.get("head"), List.of("Date", "Day", "Stocks", "Note"));
            for (int i = 0; i < 4; i++) sum.setColumnWidth(i, 256 * new int[]{14, 10, 12, 80}[i]);
            int r = 1;
            for (Map<String, Object> d : days(reader, q, span, admin)) {
                Row row = sum.createRow(r++);
                cell(row, 0, styles.get("date")).setCellValue(LocalDate.parse((String) d.get("date")));
                cell(row, 1, styles.get("text")).setCellValue((String) d.get("weekday"));
                cell(row, 2, styles.get("whole")).setCellValue((Long) d.get("count"));
                cell(row, 3, styles.get("text")).setCellValue(words(d));
            }
            Row total = sum.createRow(r);
            cell(total, 0, styles.get("head")).setCellValue("Total");
            cell(total, 1, styles.get("head"));
            cell(total, 2, styles.get("total")).setCellValue(n);
            book.write(f);
            return n;
        } finally {
            book.close();
            book.dispose();
        }
    }

    private static Cell cell(Row row, int i, CellStyle style) { Cell c = row.createCell(i); c.setCellStyle(style); return c; }

    private static void header(SXSSFSheet sheet, CellStyle style, List<String> labels) {
        Row row = sheet.createRow(0);
        for (int i = 0; i < labels.size(); i++) cell(row, i, style).setCellValue(labels.get(i));
        sheet.createFreezePane(0, 1);
    }

    private static Map<String, CellStyle> styles(Workbook book) {
        Font font = book.createFont(), bold = book.createFont();
        font.setFontName("Arial"); font.setFontHeightInPoints((short) 10);
        bold.setFontName("Arial"); bold.setFontHeightInPoints((short) 10); bold.setBold(true);
        Map<String, CellStyle> out = new HashMap<>();
        Map<String, String> formats = Map.of("text", "@", "date", "dd-mmm-yyyy", "number", "#,##0.00", "whole", "#,##0", "head", "General", "total", "#,##0");
        formats.forEach((k, f) -> {
            CellStyle s = book.createCellStyle();
            s.setFont(k.equals("head") || k.equals("total") ? bold : font);
            s.setDataFormat(book.createDataFormat().getFormat(f));
            if (k.equals("head") || k.equals("total")) { s.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex()); s.setFillPattern(FillPatternType.SOLID_FOREGROUND); }
            out.put(k, s);
        });
        return out;
    }

    // ── What others see ──────────────────────────────────────────────────────

    /** The name a list has for everyone who is not an administrator, and whether they see it at all. */
    public void setList(User actor, long id, String publicName, boolean visible) {
        String name = publicName == null ? "" : publicName.trim();
        if (name.isEmpty() || name.length() > 60) throw new TradeRakshakException("QS-003", "Enter a name of 1 to 60 letters.");
        Map<String, Object> before = jdbc.queryForList("SELECT internal_name,public_name,non_admin_view FROM qualified_lists WHERE id=?", id).stream().findFirst()
            .orElseThrow(() -> new TradeRakshakException("QS-001", "That choice does not exist."));
        jdbc.update("UPDATE qualified_lists SET public_name=?,non_admin_view=? WHERE id=?", name, visible, id);
        audit.record(actor, "QUALIFIED_LIST_CHANGED", "LIST", id, String.valueOf(before.get("internal_name")), null,
            Map.of("name", before.get("public_name") + " -> " + name, "shown", before.get("non_admin_view") + " -> " + visible));
    }
}
