package com.traderakshak.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.entity.User;
import com.traderakshak.exception.TradeRakshakException;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Market Data Hub (design v5, section 9).
 * <ul>
 *   <li>Upload with templates: check every row, preview, commit in one transaction, roll a committed batch back.
 *       Bad rows go to quarantine rather than being dropped or written.</li>
 *   <li>NSE header detection: NSE's own FII/DII download headings are recognised as well as the template's.</li>
 *   <li>Table viewer: a fixed list of tables, 10 rows a page, columns holding secrets never shown.</li>
 *   <li>Cleanup with preview: deleting a date range is a request another person must approve.</li>
 * </ul>
 * FII/DII rows commit through {@link InstitutionalActivityService#upsert}, so they land in the one master table
 * with its revision trail.
 */
@Service
@RequiredArgsConstructor
public class DataHubService {

    public static final int PAGE = 10;
    private static final int MAX_ROWS = 5000;
    private static final ObjectMapper JSON = new ObjectMapper();

    private final JdbcTemplate jdbc;
    private final InstitutionalActivityService institutional;
    private final AuditLog audit;
    @org.springframework.beans.factory.annotation.Autowired @org.springframework.context.annotation.Lazy
    private MarketBackupService backups;

    // ── Templates ────────────────────────────────────────────────────────────

    public record Template(String code, String label, List<String> columns, String example, String note) {}

    public static final Template FII_DII = new Template("FII_DII_CASH", "FII / DII cash market (₹ crore)",
        List.of("trade_date", "category", "gross_purchase", "gross_sales", "net"),
        "2026-12-15,FII,12345.67,11000.00,1345.67\n2026-12-15,DII,9800.10,10100.25,-300.15\n",
        "category is FII (or FPI) or DII. net is optional; when given it must equal purchase minus sales. "
      + "NSE's own download (Category, Date, Buy Value, Sell Value, Net Value) is also accepted.");

    public List<Template> templates() { return List.of(FII_DII); }

    public String templateCsv(String code) {
        Template t = template(code);
        return String.join(",", t.columns()) + "\n" + t.example();
    }

    private Template template(String code) {
        return templates().stream().filter(t -> t.code().equals(code)).findFirst()
            .orElseThrow(() -> new TradeRakshakException("HUB-001", "Unknown template."));
    }

    // ── Header detection ─────────────────────────────────────────────────────

    /** Maps a heading to a template column; NSE's own headings included. Null when not recognised. */
    static String column(String heading) {
        String h = heading == null ? "" : heading.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z]", "");
        return switch (h) {
            case "tradedate", "date", "tradingdate" -> "trade_date";
            case "category", "clientcategory", "institution" -> "category";
            case "grosspurchase", "buyvalue", "buyvaluecrore", "buyvaluerscrores", "purchase", "buy" -> "gross_purchase";
            case "grosssales", "sellvalue", "sellvaluecrore", "sellvaluerscrores", "sales", "sell" -> "gross_sales";
            case "net", "netvalue", "netvaluecrore", "netvaluerscrores", "netpurchasesales" -> "net";
            default -> null;
        };
    }

    /** Detects which heading line is used: the template's own, NSE's, or not recognised. */
    static String headerNote(List<String> headings) {
        boolean nse = headings.stream().map(s -> s.trim().toLowerCase(Locale.ROOT)).anyMatch(s -> s.startsWith("buy value") || s.startsWith("sell value"));
        return nse ? "NSE heading detected (Category, Date, Buy Value, Sell Value, Net Value)." : "Template heading.";
    }

    // ── Stage: check every row ───────────────────────────────────────────────

    @Transactional
    public Map<String, Object> stage(User u, String templateCode, String fileName, String text) {
        Template t = template(templateCode);
        List<List<String>> rows = Csv.parse(text == null ? "" : text);
        rows.removeIf(r -> r.stream().allMatch(String::isBlank));
        if (rows.isEmpty()) throw new TradeRakshakException("HUB-002", "The file is empty.");
        // NSE downloads can carry a title line above the headings; use the first line that names a date column.
        int head = 0;
        while (head < rows.size() - 1 && rows.get(head).stream().map(DataHubService::column).noneMatch("trade_date"::equals)) head++;
        List<String> headings = rows.get(head);
        Map<Integer, String> map = new HashMap<>();
        for (int i = 0; i < headings.size(); i++) { String c = column(headings.get(i)); if (c != null) map.put(i, c); }
        for (String need : List.of("trade_date", "category", "gross_purchase", "gross_sales"))
            if (!map.containsValue(need)) throw new TradeRakshakException("HUB-003", "Column missing: " + need + ". Download the template to see the headings.");
        if (rows.size() - head - 1 > MAX_ROWS) throw new TradeRakshakException("HUB-004", "At most " + MAX_ROWS + " rows per file.");

        Long batch = jdbc.queryForObject("INSERT INTO data_upload_batch (template, file_name, status, header_note, created_by) "
            + "VALUES (?, ?, 'STAGED', ?, ?) RETURNING id", Long.class, t.code(), trim(fileName, 200), headerNote(headings), u.getId());
        int ok = 0, bad = 0;
        Set<String> seen = new HashSet<>();
        for (int i = head + 1; i < rows.size(); i++) {
            Map<String, String> raw = new LinkedHashMap<>();
            List<String> r = rows.get(i);
            for (Map.Entry<Integer, String> e : map.entrySet()) raw.put(e.getValue(), e.getKey() < r.size() ? r.get(e.getKey()).trim() : "");
            int line = i + 1;
            try {
                Map<String, Object> clean = checkFii(raw);
                String key = clean.get("trade_date") + "|" + clean.get("category");
                if (!seen.add(key)) throw new IllegalArgumentException("Repeated in this file: " + clean.get("trade_date") + " " + clean.get("category") + ".");
                jdbc.update("INSERT INTO data_upload_row (batch_id, row_number, data) VALUES (?, ?, CAST(? AS jsonb))", batch, line, json(clean));
                ok++;
            } catch (IllegalArgumentException e) {
                jdbc.update("INSERT INTO data_quarantine (batch_id, template, row_number, raw, problem) VALUES (?, ?, ?, CAST(? AS jsonb), ?)",
                    batch, t.code(), line, json(raw), e.getMessage());
                bad++;
            }
        }
        jdbc.update("UPDATE data_upload_batch SET rows_total = ?, rows_ok = ?, rows_bad = ? WHERE id = ?", ok + bad, ok, bad, batch);
        audit.record(u, "DATA_UPLOAD_STAGED", "DATA_BATCH", batch, t.code(), null, Map.of("ok", ok, "bad", bad, "file", String.valueOf(fileName)));
        return preview(batch);
    }

    private static final List<DateTimeFormatter> DATES = List.of(DateTimeFormatter.ISO_LOCAL_DATE,
        DateTimeFormatter.ofPattern("dd-MMM-yyyy", Locale.ENGLISH), DateTimeFormatter.ofPattern("d-MMM-yyyy", Locale.ENGLISH),
        DateTimeFormatter.ofPattern("dd-MM-yyyy"), DateTimeFormatter.ofPattern("dd/MM/yyyy"));

    /** One FII/DII row; throws with a sentence the uploader can act on. */
    static Map<String, Object> checkFii(Map<String, String> raw) {
        LocalDate date = null;
        String d = raw.getOrDefault("trade_date", "");
        for (DateTimeFormatter f : DATES) { try { date = LocalDate.parse(capitalise(d), f); break; } catch (Exception ignored) { } }
        if (date == null) throw new IllegalArgumentException("Date not understood: \"" + d + "\". Use 2026-12-15 or 15-Dec-2026.");
        if (date.isAfter(LocalDate.now())) throw new IllegalArgumentException("Date is in the future: " + date + ".");
        String c = raw.getOrDefault("category", "").toUpperCase(Locale.ROOT);
        String cat = c.startsWith("FII") || c.startsWith("FPI") ? "FII" : c.startsWith("DII") ? "DII" : null;
        if (cat == null) throw new IllegalArgumentException("Category must be FII (or FPI) or DII, not \"" + raw.get("category") + "\".");
        BigDecimal buy = number(raw.get("gross_purchase"), "Purchase"), sell = number(raw.get("gross_sales"), "Sales");
        if (buy == null || sell == null) throw new IllegalArgumentException("Purchase and sales are both needed.");
        if (buy.signum() < 0 || sell.signum() < 0) throw new IllegalArgumentException("Purchase and sales cannot be negative.");
        BigDecimal net = number(raw.get("net"), "Net");
        if (net != null && net.subtract(buy.subtract(sell)).abs().compareTo(new BigDecimal("0.05")) > 0)
            throw new IllegalArgumentException("Net " + net + " is not purchase minus sales (" + buy.subtract(sell) + ").");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("trade_date", date.toString());
        out.put("category", cat);
        out.put("gross_purchase", buy);
        out.put("gross_sales", sell);
        if (net != null) out.put("net", net);
        return out;
    }

    private static BigDecimal number(String v, String what) {
        if (v == null || v.isBlank()) return null;
        try { return new BigDecimal(v.replace(",", "").replace("₹", "").trim()).setScale(2, RoundingMode.HALF_UP); }
        catch (Exception e) { throw new IllegalArgumentException(what + " is not a number: \"" + v + "\"."); }
    }

    private static String capitalise(String d) {
        String s = d == null ? "" : d.trim();
        // "15-DEC-2026" → "15-Dec-2026" so the English month parser accepts NSE's capitals.
        return s.length() > 4 && s.matches("\\d{1,2}-[A-Za-z]{3}-\\d{4}") ? s.substring(0, s.indexOf('-') + 2) + s.substring(s.indexOf('-') + 2, s.indexOf('-') + 4).toLowerCase(Locale.ROOT) + s.substring(s.indexOf('-') + 4) : s;
    }

    public Map<String, Object> preview(long batch) {
        Map<String, Object> b = batch(batch);
        Map<String, Object> out = new LinkedHashMap<>(b);
        out.put("rows", jdbc.queryForList("SELECT row_number, data::text AS data, action FROM data_upload_row WHERE batch_id = ? ORDER BY row_number LIMIT 50", batch)
            .stream().map(r -> Map.of("row", r.get("row_number"), "data", parse((String) r.get("data")), "action", String.valueOf(r.get("action")))).toList());
        out.put("problems", jdbc.queryForList("SELECT row_number, raw::text AS raw, problem, status FROM data_quarantine WHERE batch_id = ? ORDER BY row_number LIMIT 200", batch)
            .stream().map(r -> Map.of("row", r.get("row_number"), "raw", parse((String) r.get("raw")), "problem", r.get("problem"), "status", r.get("status"))).toList());
        return out;
    }

    // ── Commit and roll back ─────────────────────────────────────────────────

    @Transactional
    public Map<String, Object> commit(User u, long batch) {
        Map<String, Object> b = batch(batch);
        if (!"STAGED".equals(b.get("status"))) throw new TradeRakshakException("HUB-010", "Only a staged upload can be committed.");
        int inserted = 0, revised = 0, unchanged = 0;
        for (Map<String, Object> r : jdbc.queryForList("SELECT id, data::text AS data FROM data_upload_row WHERE batch_id = ? ORDER BY row_number", batch)) {
            Map<String, Object> d = parse((String) r.get("data"));
            int cat = "FII".equals(d.get("category")) ? InstitutionalActivityService.FII : InstitutionalActivityService.DII;
            Map<String, Object> before = jdbc.queryForList("SELECT gross_purchase, gross_sales, source_net FROM institutional_activity "
                + "WHERE trade_date = CAST(? AS DATE) AND institution_category = ? AND segment = 1 AND instrument_category = 0",
                d.get("trade_date"), cat).stream().findFirst().orElse(null);
            Map<String, Object> req = new LinkedHashMap<>();
            req.put("tradeDate", d.get("trade_date"));
            req.put("institutionCategory", cat);
            req.put("segment", InstitutionalActivityService.CASH);
            req.put("grossPurchase", d.get("gross_purchase"));
            req.put("grossSales", d.get("gross_sales"));
            if (d.get("net") != null) req.put("sourceNet", d.get("net"));
            req.put("dataSource", 4);   // Manual Entry (institutional_code SOURCE 4)
            String action = String.valueOf(institutional.upsert(u.getId(), req).get("action"));
            switch (action) { case "INSERTED" -> inserted++; case "REVISED" -> revised++; default -> unchanged++; }
            jdbc.update("UPDATE data_upload_row SET action = ?, previous = CAST(? AS jsonb) WHERE id = ?", action, before == null ? null : json(before), r.get("id"));
        }
        jdbc.update("UPDATE data_upload_batch SET status = 'COMMITTED', committed_by = ?, committed_at = now() WHERE id = ?", u.getId(), batch);
        audit.record(u, "DATA_UPLOAD_COMMITTED", "DATA_BATCH", batch, (String) b.get("template"), null, Map.of("inserted", inserted, "revised", revised, "unchanged", unchanged));
        return Map.of("inserted", inserted, "revised", revised, "unchanged", unchanged);
    }

    /**
     * Undoes a committed batch: rows it added are deleted, rows it changed get their earlier figures back (through
     * the same upsert, so the revision trail shows it). Refused if a later batch has touched the same days.
     */
    @Transactional
    public Map<String, Object> rollback(User u, long batch) {
        Map<String, Object> b = batch(batch);
        if (!"COMMITTED".equals(b.get("status"))) throw new TradeRakshakException("HUB-011", "Only a committed upload can be rolled back.");
        Integer later = jdbc.queryForObject("SELECT COUNT(*) FROM data_upload_row r JOIN data_upload_batch x ON x.id = r.batch_id "
            + "WHERE x.status = 'COMMITTED' AND x.id > ? AND x.template = ? AND (r.data->>'trade_date', r.data->>'category') IN "
            + "(SELECT data->>'trade_date', data->>'category' FROM data_upload_row WHERE batch_id = ?)", Integer.class, batch, b.get("template"), batch);
        if (later != null && later > 0) throw new TradeRakshakException("HUB-012", "A later upload changed the same days. Roll that one back first.");
        int removed = 0, restored = 0;
        for (Map<String, Object> r : jdbc.queryForList("SELECT data::text AS data, action, previous::text AS previous FROM data_upload_row WHERE batch_id = ?", batch)) {
            Map<String, Object> d = parse((String) r.get("data"));
            int cat = "FII".equals(d.get("category")) ? InstitutionalActivityService.FII : InstitutionalActivityService.DII;
            if ("INSERTED".equals(r.get("action"))) {
                removed += jdbc.update("DELETE FROM institutional_activity WHERE trade_date = CAST(? AS DATE) AND institution_category = ? AND segment = 1 AND instrument_category = 0",
                    d.get("trade_date"), cat);
            } else if ("REVISED".equals(r.get("action")) && r.get("previous") != null) {
                Map<String, Object> p = parse((String) r.get("previous"));
                Map<String, Object> req = new LinkedHashMap<>();
                req.put("tradeDate", d.get("trade_date"));
                req.put("institutionCategory", cat);
                req.put("segment", InstitutionalActivityService.CASH);
                req.put("grossPurchase", p.get("gross_purchase"));
                req.put("grossSales", p.get("gross_sales"));
                if (p.get("source_net") != null) req.put("sourceNet", p.get("source_net"));
                req.put("dataSource", 4);
                institutional.upsert(u.getId(), req);
                restored++;
            }
        }
        jdbc.update("UPDATE data_upload_batch SET status = 'ROLLED_BACK', rolled_back_by = ?, rolled_back_at = now() WHERE id = ?", u.getId(), batch);
        audit.record(u, "DATA_UPLOAD_ROLLED_BACK", "DATA_BATCH", batch, (String) b.get("template"), null, Map.of("removed", removed, "restored", restored));
        return Map.of("removed", removed, "restored", restored);
    }

    @Transactional
    public void discard(User u, long batch) {
        Map<String, Object> b = batch(batch);
        if (!"STAGED".equals(b.get("status"))) throw new TradeRakshakException("HUB-013", "Only a staged upload can be discarded.");
        jdbc.update("UPDATE data_upload_batch SET status = 'DISCARDED' WHERE id = ?", batch);
        jdbc.update("UPDATE data_quarantine SET status = 'DISCARDED', resolved_by = ?, resolved_at = now() WHERE batch_id = ? AND status = 'OPEN'", u.getId(), batch);
        audit.record(u, "DATA_UPLOAD_DISCARDED", "DATA_BATCH", batch, (String) b.get("template"), null, Map.of());
    }

    public List<Map<String, Object>> batches() {
        return jdbc.queryForList("SELECT b.id, b.template, b.file_name, b.status, b.rows_total, b.rows_ok, b.rows_bad, b.header_note, b.created_at, "
            + "u.name AS created_by, b.committed_at, b.rolled_back_at FROM data_upload_batch b LEFT JOIN users u ON u.id = b.created_by ORDER BY b.id DESC LIMIT 50");
    }

    private Map<String, Object> batch(long id) {
        return jdbc.queryForList("SELECT id, template, file_name, status, rows_total, rows_ok, rows_bad, header_note, created_at FROM data_upload_batch WHERE id = ?", id)
            .stream().findFirst().orElseThrow(() -> new TradeRakshakException("HUB-404", "No such upload."));
    }

    // ── Quarantine ───────────────────────────────────────────────────────────

    public Map<String, Object> quarantine(String status, int page) {
        String st = status == null || status.isBlank() ? "OPEN" : status.toUpperCase(Locale.ROOT);
        int p = Math.max(1, page);
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM data_quarantine WHERE status = ?", Integer.class, st);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, batch_id, template, row_number, raw::text AS raw, problem, status, created_at "
            + "FROM data_quarantine WHERE status = ? ORDER BY id DESC LIMIT ? OFFSET ?", st, PAGE, (p - 1) * PAGE)
            .stream().map(r -> { Map<String, Object> m = new LinkedHashMap<>(r); m.put("raw", parse((String) r.get("raw"))); return m; }).toList();
        return Map.of("rows", rows, "total", total == null ? 0 : total, "page", p, "page_size", PAGE);
    }

    /** Discard a quarantined row, or fix it and stage it again in a new one-row batch for preview and commit. */
    @Transactional
    public Map<String, Object> resolve(User u, long id, String action, Map<String, String> fixed) {
        Map<String, Object> q = jdbc.queryForList("SELECT id, template, status FROM data_quarantine WHERE id = ?", id).stream().findFirst()
            .orElseThrow(() -> new TradeRakshakException("HUB-404", "No such row."));
        if (!"OPEN".equals(q.get("status"))) throw new TradeRakshakException("HUB-020", "This row is already resolved.");
        if ("DISCARD".equalsIgnoreCase(action)) {
            jdbc.update("UPDATE data_quarantine SET status = 'DISCARDED', resolved_by = ?, resolved_at = now() WHERE id = ?", u.getId(), id);
            return Map.of("id", id, "status", "DISCARDED");
        }
        Map<String, Object> clean;
        try { clean = checkFii(fixed == null ? Map.of() : fixed); }
        catch (IllegalArgumentException e) { throw new TradeRakshakException("HUB-021", e.getMessage()); }
        Long batch = jdbc.queryForObject("INSERT INTO data_upload_batch (template, file_name, status, rows_total, rows_ok, header_note, created_by) "
            + "VALUES (?, ?, 'STAGED', 1, 1, 'Fixed from quarantine', ?) RETURNING id", Long.class, q.get("template"), "quarantine #" + id, u.getId());
        jdbc.update("INSERT INTO data_upload_row (batch_id, row_number, data) VALUES (?, 1, CAST(? AS jsonb))", batch, json(clean));
        jdbc.update("UPDATE data_quarantine SET status = 'RELEASED', resolved_by = ?, resolved_at = now() WHERE id = ?", u.getId(), id);
        return Map.of("id", id, "status", "RELEASED", "batch_id", batch);
    }

    // ── Table viewer ─────────────────────────────────────────────────────────

    /** Only these tables can be browsed; the name never comes from the caller unchecked. */
    static final Map<String, String> TABLES = new LinkedHashMap<>();
    static {
        TABLES.put("institutional_activity", "trade_date DESC, institution_category");
        TABLES.put("data_upload_batch", "id DESC");
        TABLES.put("data_quarantine", "id DESC");
        TABLES.put("data_hub_request", "id DESC");
        TABLES.put("index_data", "trade_date DESC");
        TABLES.put("broker_index_candles", "1 DESC");
        TABLES.put("market_health_history", "1 DESC");
        TABLES.put("sector_snapshot", "1 DESC");
        TABLES.put("nse_holidays", "1 DESC");
    }
    private static final java.util.regex.Pattern HIDDEN = java.util.regex.Pattern.compile("(?i).*(secret|token|password|pin|_enc|cipher|api_key|totp).*");

    public Map<String, Object> table(String name, int page) {
        if (!TABLES.containsKey(name)) throw new TradeRakshakException("HUB-030", "That table cannot be browsed here.");
        List<String> cols = jdbc.queryForList("SELECT column_name FROM information_schema.columns WHERE table_schema = 'public' AND table_name = ? "
            + "ORDER BY ordinal_position", String.class, name).stream().filter(c -> !HIDDEN.matcher(c).matches()).toList();
        if (cols.isEmpty()) return Map.of("table", name, "columns", List.of(), "rows", List.of(), "total", 0, "page", 1, "page_size", PAGE, "exists", false);
        int p = Math.max(1, page);
        String select = String.join(", ", cols.stream().map(c -> "\"" + c.replace("\"", "") + "\"").toList());
        // Table and column names come from the fixed list and the catalogue; only paging is a parameter.
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM \"" + name + "\"", Long.class);
        String wanted = TABLES.get(name), first = wanted.split("[ ,]")[0];
        String order = first.equals("1") || cols.contains(first) ? wanted : "1 DESC";
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + select + " FROM \"" + name + "\" ORDER BY " + order + " LIMIT ? OFFSET ?", PAGE, (long) (p - 1) * PAGE);
        // Dates and times as text: the JSON writer would otherwise send them as milliseconds.
        for (Map<String, Object> r : rows) r.replaceAll((k, v) -> v instanceof java.sql.Timestamp ts ? ts.toLocalDateTime().toString()
            : v instanceof java.sql.Date d ? d.toLocalDate().toString() : v instanceof java.sql.Time tm ? tm.toString() : v);
        return Map.of("table", name, "columns", cols, "rows", rows, "total", total == null ? 0 : total, "page", p, "page_size", PAGE, "exists", true);
    }

    public List<Map<String, Object>> tables() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (String t : TABLES.keySet()) {
            Long n = null;
            try { n = jdbc.queryForObject("SELECT reltuples::bigint FROM pg_class WHERE relname = ? AND relkind = 'r'", Long.class, t); } catch (Exception ignored) { }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("table", t); // reltuples is -1 or 0 until the table is first analysed; show no figure rather than a wrong one.
            m.put("approx_rows", n == null || n <= 0 ? null : n);
            out.add(m);
        }
        return out;
    }

    // ── Cleanup with preview and second approval ─────────────────────────────

    /** Cleanup targets: what can be deleted by date range, and the date column used. */
    static final Map<String, String> CLEANUP = Map.of("institutional_activity", "trade_date");

    public Map<String, Object> cleanupPreview(String target, String from, String to) {
        String col = CLEANUP.get(target);
        if (col == null) throw new TradeRakshakException("HUB-040", "That table has no cleanup.");
        LocalDate f = date(from), t = date(to);
        if (f.isAfter(t)) throw new TradeRakshakException("HUB-041", "From is after To.");
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM \"" + target + "\" WHERE " + col + " BETWEEN ? AND ?", Long.class, f, t);
        List<Map<String, Object>> sample = jdbc.queryForList("SELECT * FROM \"" + target + "\" WHERE " + col + " BETWEEN ? AND ? ORDER BY " + col + " LIMIT 10", f, t);
        for (Map<String, Object> r : sample) {
            r.keySet().removeIf(k -> HIDDEN.matcher(k).matches());
            r.replaceAll((k, v) -> v instanceof java.sql.Timestamp ts ? ts.toLocalDateTime().toString() : v instanceof java.sql.Date d ? d.toLocalDate().toString() : v);
        }
        return Map.of("target", target, "from", f.toString(), "to", t.toString(), "rows", n == null ? 0 : n, "sample", sample);
    }

    @Transactional
    public Map<String, Object> requestCleanup(User u, String target, String from, String to, String reason) {
        Map<String, Object> p = cleanupPreview(target, from, to);
        String why = AccountStatusService.requireReason(reason);
        Long id = jdbc.queryForObject("INSERT INTO data_hub_request (action, target, params, preview, reason, requested_by) "
            + "VALUES ('CLEANUP', ?, CAST(? AS jsonb), CAST(? AS jsonb), ?, ?) RETURNING id", Long.class,
            target, json(Map.of("from", p.get("from"), "to", p.get("to"))), json(Map.of("rows", p.get("rows"))), why, u.getId());
        audit.record(u, "DATA_CLEANUP_REQUESTED", "DATA_REQUEST", id, target, null, Map.of("from", p.get("from"), "to", p.get("to"), "rows", p.get("rows")));
        return Map.of("id", id, "rows", p.get("rows"));
    }

    public List<Map<String, Object>> requests() {
        return jdbc.queryForList("SELECT r.id, r.action, r.target, r.params::text AS params, r.preview::text AS preview, r.reason, r.status, r.requested_at, "
            + "r.requested_by AS requested_by_id, a.name AS requested_by, d.name AS decided_by, r.decided_at, r.decision_note, r.result "
            + "FROM data_hub_request r LEFT JOIN users a ON a.id = r.requested_by LEFT JOIN users d ON d.id = r.decided_by ORDER BY r.id DESC LIMIT 50")
            .stream().map(r -> { Map<String, Object> m = new LinkedHashMap<>(r);
                m.put("params", parse((String) r.get("params"))); m.put("preview", parse((String) r.get("preview"))); return m; }).toList();
    }

    /** A second person approves (and the work runs) or rejects. The requester can only cancel. */
    @Transactional
    public Map<String, Object> decide(User u, long id, boolean approve, String note) {
        Map<String, Object> r = jdbc.queryForList("SELECT id, action, target, params::text AS params, requested_by, status FROM data_hub_request WHERE id = ? FOR UPDATE", id)
            .stream().findFirst().orElseThrow(() -> new TradeRakshakException("HUB-404", "No such request."));
        if (!"PENDING".equals(r.get("status"))) throw new TradeRakshakException("HUB-042", "This request is already decided.");
        if (((Number) r.get("requested_by")).longValue() == u.getId())
            throw new TradeRakshakException("HUB-043", "A second person must approve. You asked for this one; you can cancel it.");
        if (!approve) {
            jdbc.update("UPDATE data_hub_request SET status = 'REJECTED', decided_by = ?, decided_at = now(), decision_note = ? WHERE id = ?", u.getId(), trim(note, 500), id);
            audit.record(u, "DATA_REQUEST_REJECTED", "DATA_REQUEST", id, (String) r.get("target"), null, Map.of());
            return Map.of("id", id, "status", "REJECTED");
        }
        Map<String, Object> p = parse((String) r.get("params"));
        String target = (String) r.get("target"), col = CLEANUP.get(target);
        if ("RESTORE".equals(r.get("action")) || "ARCHIVE_CLEAR".equals(r.get("action"))) {
            // Runs on the backup worker; the request shows APPROVED until it is DONE or FAILED.
            return backups.approve(u, id, (String) r.get("action"), target, p, ((Number) r.get("requested_by")).longValue());
        }
        if (!"CLEANUP".equals(r.get("action")) || col == null) throw new TradeRakshakException("HUB-044", "Only cleanup requests can run here yet.");
        int n = jdbc.update("DELETE FROM \"" + target + "\" WHERE " + col + " BETWEEN ? AND ?", date(String.valueOf(p.get("from"))), date(String.valueOf(p.get("to"))));
        jdbc.update("UPDATE data_hub_request SET status = 'DONE', decided_by = ?, decided_at = now(), decision_note = ?, result = ? WHERE id = ?",
            u.getId(), trim(note, 500), n + " rows deleted", id);
        audit.record(u, "DATA_CLEANUP_DONE", "DATA_REQUEST", id, target, null, Map.of("deleted", n));
        return Map.of("id", id, "status", "DONE", "deleted", n);
    }

    @Transactional
    public void cancel(User u, long id) {
        int n = jdbc.update("UPDATE data_hub_request SET status = 'CANCELLED', decided_by = NULL, decided_at = now() WHERE id = ? AND requested_by = ? AND status = 'PENDING'", id, u.getId());
        if (n == 0) throw new TradeRakshakException("HUB-045", "Only your own pending request can be cancelled.");
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private static LocalDate date(String s) {
        try { return LocalDate.parse(s); } catch (Exception e) { throw new TradeRakshakException("HUB-046", "Dates as 2026-12-15, please."); }
    }

    private static String trim(String s, int max) { return s == null ? null : s.length() > max ? s.substring(0, max) : s; }

    private static String json(Object o) {
        try { return JSON.writeValueAsString(o); } catch (Exception e) { return "{}"; }
    }

    private static Map<String, Object> parse(String s) {
        try { return s == null ? Map.of() : JSON.readValue(s, new TypeReference<>() {}); } catch (Exception e) { return Map.of(); }
    }

    /** Small CSV reader: quoted fields, doubled quotes, commas and new lines inside quotes. */
    static final class Csv {
        static List<List<String>> parse(String text) {
            List<List<String>> rows = new ArrayList<>();
            List<String> row = new ArrayList<>();
            StringBuilder cell = new StringBuilder();
            boolean quoted = false;
            String t = text.startsWith("﻿") ? text.substring(1) : text;
            for (int i = 0; i < t.length(); i++) {
                char ch = t.charAt(i);
                if (quoted) {
                    if (ch == '"' && i + 1 < t.length() && t.charAt(i + 1) == '"') { cell.append('"'); i++; }
                    else if (ch == '"') quoted = false;
                    else cell.append(ch);
                } else if (ch == '"') quoted = true;
                else if (ch == ',') { row.add(cell.toString()); cell.setLength(0); }
                else if (ch == '\n' || ch == '\r') {
                    if (ch == '\r' && i + 1 < t.length() && t.charAt(i + 1) == '\n') i++;
                    row.add(cell.toString()); cell.setLength(0); rows.add(row); row = new ArrayList<>();
                } else cell.append(ch);
            }
            if (cell.length() > 0 || !row.isEmpty()) { row.add(cell.toString()); rows.add(row); }
            return rows;
        }
    }
}
