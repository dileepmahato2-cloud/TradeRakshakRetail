package com.traderakshak.service.qsw;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.traderakshak.entity.User;
import com.traderakshak.security.PermissionService;
import com.traderakshak.service.AuditLog;
import com.traderakshak.service.TelegramAlertService;
import com.traderakshak.service.qsw.QswRules.Type;
import com.traderakshak.util.DateUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Qualified Stocks, the user's own part: upload a stock list, see it as a table, build a strategy
 * (base filter, then rules), run it, see which stocks qualified and why, export them, and post them
 * to Telegram. Every read goes through {@link QswScope}; every change is audited.
 *
 * <p>Prices here are the user's own uploaded figures. Nothing in this module reads platform prices,
 * live or historical, so the platform price-data lag has nothing to hold back here.
 */
@Service
@RequiredArgsConstructor
public class QswService {

    public static final String UPLOAD = "qs_upload.create", RUN = "qs_run.create", EDIT = "qs_strategy.edit",
        SEND = "qs_alert.create", EXPORT = "qualified_stocks.export";
    static final String POST_TYPE = "QS_STRATEGY";
    static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.ENGLISH);

    private final JdbcTemplate jdbc;
    private final QswScope scope;
    private final PermissionService permissions;
    private final AuditLog audit;
    private final TelegramAlertService telegram;
    private final ObjectMapper json;
    private final TransactionTemplate tx;

    // ── What this login may do, and whose data it may pick ───────────────────────

    public Map<String, Object> context(User actor) {
        QswScope.Where w = scope.where(actor);
        Map<String, Object> can = new LinkedHashMap<>();
        Map<String, String> named = new LinkedHashMap<>();
        named.put("upload", UPLOAD); named.put("run", RUN); named.put("strategy_edit", EDIT); named.put("send_alert", SEND); named.put("export", EXPORT);
        named.forEach((k, p) -> can.put(k, permissions.can(actor, p)));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("me", actor.getId());
        out.put("role", PermissionService.roleOf(actor));
        out.put("can", can);
        out.put("broad", !w.onlyOwn());
        if (!w.onlyOwn()) out.put("owners", owners(w));
        out.put("telegram", alertAccess(actor.getId()));
        out.put("demo", telegram.demoMode());
        out.put("required_columns", QswFile.REQUIRED);
        out.put("max_mb", QswFile.MAX_BYTES / (1024 * 1024));
        out.put("max_rows", QswFile.MAX_ROWS);
        return out;
    }

    /** Everyone whose records this login may see and who has any. */
    private List<Map<String, Object>> owners(QswScope.Where w) {
        return jdbc.queryForList("SELECT u.id, u.name, u.role_code AS role, i.name AS institute FROM users u LEFT JOIN institutions i ON i.id = "
            + "(SELECT t.institute_id FROM qsw_upload t WHERE t.owner_id = u.id ORDER BY t.id DESC LIMIT 1) "
            + "WHERE u.id IN (SELECT t.owner_id FROM (SELECT owner_id, institute_id FROM qsw_upload WHERE deleted_at IS NULL "
            + "UNION SELECT owner_id, institute_id FROM qsw_strategy WHERE deleted_at IS NULL) t WHERE " + w.sql() + ") ORDER BY u.name", w.args().toArray());
    }

    // ── Uploads ─────────────────────────────────────────────────────────────────

    /** Checks a file without saving it: the preview, the summary and every problem with its row. */
    public Map<String, Object> check(User actor, String fileName, byte[] bytes) {
        requireCan(actor, UPLOAD);
        return summary(QswFile.read(fileName, bytes), null);
    }

    public Map<String, Object> save(User actor, String fileName, byte[] bytes) {
        requireCan(actor, UPLOAD);
        scope.requireActive(actor.getId(), "Your");
        QswFile.Parsed p = QswFile.read(fileName, bytes);
        if (!p.ok()) {
            Map<String, Object> s = summary(p, null);
            s.put("saved", false);
            return s;
        }
        long me = actor.getId();
        Long inst = scope.instituteOf(me);
        String name = safeName(fileName);
        Long id = tx.execute(st -> {
            Long uid = jdbc.queryForObject("INSERT INTO qsw_upload (owner_id, institute_id, file_name, file_size, columns, rows_read, rows_saved, rows_skipped, uploaded_by) "
                + "VALUES (?,?,?,?,CAST(? AS JSONB),?,?,?,?) RETURNING id", Long.class,
                me, inst, name, bytes.length, write(columnsJson(p)), p.rowsRead(), p.rows().size(), p.skipped().size(), me);
            List<Object[]> batch = new ArrayList<>();
            for (QswFile.Row r : p.rows()) batch.add(new Object[]{uid, r.rowNo(), write(r.values())});
            jdbc.batchUpdate("INSERT INTO qsw_row (upload_id, row_no, data) VALUES (?,?,CAST(? AS JSONB))", batch);
            return uid;
        });
        audit.record(actor, "QS_UPLOAD", "qualified_stocks", id, name, inst,
            Map.of("rows_read", p.rowsRead(), "rows_saved", p.rows().size(), "rows_skipped", p.skipped().size(), "columns", p.columns().size()));
        Map<String, Object> s = summary(p, id);
        s.put("saved", true);
        return s;
    }

    private Map<String, Object> summary(QswFile.Parsed p, Long id) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", p.ok());
        out.put("upload_id", id);
        out.put("errors", p.errors());
        out.put("warnings", p.warnings());
        out.put("skipped_rows", p.skipped());
        out.put("rows_read", p.rowsRead());
        out.put("rows_saved", p.ok() ? p.rows().size() : 0);
        out.put("rows_skipped", p.skipped().size() + (p.ok() ? 0 : p.rows().size()));
        out.put("columns", columnsJson(p));
        List<Map<String, Object>> preview = new ArrayList<>();
        for (QswFile.Row r : p.rows().subList(0, Math.min(10, p.rows().size()))) {
            Map<String, Object> m = new LinkedHashMap<>(r.values());
            m.put("_row", r.rowNo());
            preview.add(m);
        }
        out.put("preview", preview);
        return out;
    }

    private static List<Map<String, Object>> columnsJson(QswFile.Parsed p) {
        List<Map<String, Object>> cols = new ArrayList<>();
        for (QswFile.Column c : p.columns()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", c.name());
            m.put("type", c.type() == Type.NUMBER ? "number" : "text");
            if (c.name().equals(p.symbolColumn())) m.put("role", "symbol");
            else if (c.name().equals(p.nameColumn())) m.put("role", "name");
            else if (c.name().equals(p.priceColumn())) m.put("role", "price");
            cols.add(m);
        }
        return cols;
    }

    /** Upload history: newest first, of everyone this login may see (or one owner of them). */
    public List<Map<String, Object>> uploads(User actor, Long ownerFilter) {
        QswScope.Where w = scope.where(actor);
        List<Object> args = new ArrayList<>(w.args());
        String own = "";
        if (ownerFilter != null) { own = " AND t.owner_id = ?"; args.add(ownerFilter); }
        return jdbc.queryForList("SELECT t.id, t.file_name, t.rows_read, t.rows_saved, t.rows_skipped, t.owner_id, u.name AS owner, i.name AS institute, "
            + "to_char(t.uploaded_at AT TIME ZONE 'Asia/Kolkata', 'YYYY-MM-DD HH24:MI') AS uploaded_at, ub.name AS uploaded_by "
            + "FROM qsw_upload t JOIN users u ON u.id = t.owner_id JOIN users ub ON ub.id = t.uploaded_by LEFT JOIN institutions i ON i.id = t.institute_id "
            + "WHERE t.deleted_at IS NULL AND " + w.sql() + own + " ORDER BY t.uploaded_at DESC, t.id DESC LIMIT 500", args.toArray());
    }

    record Upload(long id, long ownerId, Long instituteId, String fileName, List<Map<String, Object>> columns, String uploadedAt, String owner) {
        Map<String, Type> types() {
            Map<String, Type> m = new LinkedHashMap<>();
            for (Map<String, Object> c : columns) m.put(String.valueOf(c.get("name")), "number".equals(c.get("type")) ? Type.NUMBER : Type.TEXT);
            return m;
        }
        String roleColumn(String role) {
            return columns.stream().filter(c -> role.equals(c.get("role"))).map(c -> String.valueOf(c.get("name"))).findFirst().orElse(null);
        }
    }

    private Upload upload(User actor, long id) {
        Map<String, Object> r = jdbc.queryForList("SELECT t.id, t.owner_id, t.institute_id, t.file_name, t.columns::text AS columns, u.name AS owner, "
            + "to_char(t.uploaded_at AT TIME ZONE 'Asia/Kolkata', 'YYYY-MM-DD HH24:MI') AS uploaded_at FROM qsw_upload t JOIN users u ON u.id = t.owner_id "
            + "WHERE t.id = ? AND t.deleted_at IS NULL", id).stream().findFirst().orElseThrow(QswScope::notFound);
        long owner = ((Number) r.get("owner_id")).longValue();
        Long inst = r.get("institute_id") == null ? null : ((Number) r.get("institute_id")).longValue();
        scope.requireSee(actor, owner, inst);
        return new Upload(id, owner, inst, (String) r.get("file_name"), read(String.valueOf(r.get("columns")), new TypeReference<>() {}),
            (String) r.get("uploaded_at"), (String) r.get("owner"));
    }

    /** One page (10 by default) of an upload's stocks, searched and sorted on the server. */
    public Map<String, Object> rows(User actor, long uploadId, int page, int size, String q, String sort, String dir) {
        Upload u = upload(actor, uploadId);
        scope.logView(actor, u.ownerId(), u.instituteId(), "Uploaded stocks", uploadId);
        size = Math.max(5, Math.min(size <= 0 ? 10 : size, 100));
        List<Object> args = new ArrayList<>(List.of(uploadId));
        String where = " WHERE r.upload_id = ?";
        if (q != null && !q.isBlank()) {
            where += " AND r.data::text ILIKE ?";
            args.add("%" + q.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
        }
        long total = jdbc.queryForObject("SELECT COUNT(*) FROM qsw_row r" + where, Long.class, args.toArray());
        Type t = sort == null ? null : u.types().get(sort);
        String order;
        List<Object> orderArgs = new ArrayList<>();
        boolean desc = "desc".equalsIgnoreCase(dir);
        if (t == Type.NUMBER) { order = " ORDER BY CAST(r.data->>? AS NUMERIC) " + (desc ? "DESC" : "ASC") + " NULLS LAST, r.row_no"; orderArgs.add(sort); }
        else if (t == Type.TEXT) { order = " ORDER BY lower(r.data->>?) " + (desc ? "DESC" : "ASC") + " NULLS LAST, r.row_no"; orderArgs.add(sort); }
        else order = " ORDER BY r.row_no";
        int pages = (int) Math.max(1, (total + size - 1) / size);
        page = Math.max(1, Math.min(page, pages));
        List<Object> all = new ArrayList<>(args);
        all.addAll(orderArgs);
        all.add(size);
        all.add((long) (page - 1) * size);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT r.row_no, r.data::text AS data FROM qsw_row r" + where + order + " LIMIT ? OFFSET ?", all.toArray())) {
            Map<String, Object> m = new LinkedHashMap<>(read(String.valueOf(r.get("data")), new TypeReference<Map<String, Object>>() {}));
            m.put("_row", r.get("row_no"));
            rows.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("upload", uploadMeta(actor, u));
        out.put("columns", u.columns());
        out.put("rows", rows);
        out.put("total", total);
        out.put("page", page);
        out.put("pages", pages);
        out.put("size", size);
        return out;
    }

    private Map<String, Object> uploadMeta(User actor, Upload u) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", u.id());
        m.put("file_name", u.fileName());
        m.put("uploaded_at", u.uploadedAt());
        m.put("owner_id", u.ownerId());
        m.put("owner", u.owner());
        m.put("read_only", !scope.mayEdit(actor, u.ownerId(), u.instituteId()));
        m.put("mine", actor.getId() == u.ownerId());
        return m;
    }

    public byte[] template() { return QswFile.template(); }

    // ── Strategies ──────────────────────────────────────────────────────────────

    public List<Map<String, Object>> strategies(User actor, Long ownerFilter) {
        QswScope.Where w = scope.where(actor);
        List<Object> args = new ArrayList<>(w.args());
        String own = "";
        if (ownerFilter != null) { own = " AND t.owner_id = ?"; args.add(ownerFilter); }
        List<Map<String, Object>> list = jdbc.queryForList("SELECT t.id, t.name, t.owner_id, u.name AS owner, i.name AS institute, t.institute_id, t.telegram_on, "
            + "t.post_when_empty, t.base_filter::text AS base_filter, t.rules::text AS rules, "
            + "to_char(t.updated_at AT TIME ZONE 'Asia/Kolkata', 'YYYY-MM-DD HH24:MI') AS updated_at, "
            + "(SELECT to_char(r.run_at AT TIME ZONE 'Asia/Kolkata', 'YYYY-MM-DD HH24:MI') FROM qsw_run r WHERE r.strategy_id = t.id ORDER BY r.id DESC LIMIT 1) AS last_run "
            + "FROM qsw_strategy t JOIN users u ON u.id = t.owner_id LEFT JOIN institutions i ON i.id = t.institute_id "
            + "WHERE t.deleted_at IS NULL AND " + w.sql() + own + " ORDER BY lower(t.name), t.id", args.toArray());
        for (Map<String, Object> s : list) shape(actor, s);
        return list;
    }

    private void shape(User actor, Map<String, Object> s) {
        JsonNode base = tree(String.valueOf(s.remove("base_filter"))), rules = tree(String.valueOf(s.remove("rules")));
        s.put("base_filter", base);
        s.put("rules", rules);
        s.put("base_text", QswRules.describe(base));
        s.put("rules_text", QswRules.describe(rules));
        long owner = ((Number) s.get("owner_id")).longValue();
        Long inst = s.get("institute_id") == null ? null : ((Number) s.get("institute_id")).longValue();
        s.put("read_only", !scope.mayEdit(actor, owner, inst));
        s.put("mine", actor.getId() == owner);
    }

    record Strategy(long id, long ownerId, Long instituteId, String name, JsonNode base, JsonNode rules, boolean telegramOn, boolean postWhenEmpty) {}

    private Strategy strategy(User actor, long id) {
        Map<String, Object> r = jdbc.queryForList("SELECT id, owner_id, institute_id, name, base_filter::text AS b, rules::text AS r, telegram_on, post_when_empty "
            + "FROM qsw_strategy WHERE id = ? AND deleted_at IS NULL", id).stream().findFirst().orElseThrow(QswScope::notFound);
        long owner = ((Number) r.get("owner_id")).longValue();
        Long inst = r.get("institute_id") == null ? null : ((Number) r.get("institute_id")).longValue();
        scope.requireSee(actor, owner, inst);
        return new Strategy(id, owner, inst, (String) r.get("name"), tree((String) r.get("b")), tree((String) r.get("r")),
            Boolean.TRUE.equals(r.get("telegram_on")), Boolean.TRUE.equals(r.get("post_when_empty")));
    }

    public Map<String, Object> getStrategy(User actor, long id) {
        Strategy s = strategy(actor, id);
        scope.logView(actor, s.ownerId(), s.instituteId(), "Strategy", id);
        return strategies(actor, s.ownerId()).stream().filter(m -> ((Number) m.get("id")).longValue() == id).findFirst().orElseThrow(QswScope::notFound);
    }

    /** Creates (id null) or changes a strategy. A change keeps the owner; only an editor may make it. */
    public Map<String, Object> saveStrategy(User actor, Long id, JsonNode body) {
        requireCan(actor, EDIT);
        scope.requireActive(actor.getId(), "Your");
        String name = cleanName(body.path("name").asText(""));
        ObjectNode base = QswRules.clean(body.path("base_filter"), null, true);
        ObjectNode rules = QswRules.clean(body.path("rules"), null, false);
        boolean tg = body.path("telegram_on").asBoolean(false), empty = body.path("post_when_empty").asBoolean(false);
        if (tg) requireCan(actor, SEND);
        long sid;
        Map<String, Object> detail = new LinkedHashMap<>();
        try {
            if (id == null) {
                long me = actor.getId();
                Long inst = scope.instituteOf(me);
                sid = jdbc.queryForObject("INSERT INTO qsw_strategy (owner_id, institute_id, name, base_filter, rules, telegram_on, post_when_empty, created_by, updated_by) "
                    + "VALUES (?,?,?,CAST(? AS JSONB),CAST(? AS JSONB),?,?,?,?) RETURNING id", Long.class, me, inst, name, write(base), write(rules), tg, empty, me, me);
                detail.put("created", true);
                audit.record(actor, "QS_STRATEGY_CREATED", "qualified_stocks", sid, name, inst, detailOf(detail, base, rules, tg, empty));
            } else {
                Strategy before = strategy(actor, id);
                scope.requireEdit(actor, before.ownerId(), before.instituteId());
                jdbc.update("UPDATE qsw_strategy SET name = ?, base_filter = CAST(? AS JSONB), rules = CAST(? AS JSONB), telegram_on = ?, post_when_empty = ?, "
                    + "updated_by = ?, updated_at = now() WHERE id = ?", name, write(base), write(rules), tg, empty, actor.getId(), id);
                sid = id;
                if (!before.name().equals(name)) detail.put("renamed_from", before.name());
                detail.put("before", Map.of("base", QswRules.describe(before.base()), "rules", QswRules.describe(before.rules()), "telegram_on", before.telegramOn()));
                audit.record(actor, "QS_STRATEGY_UPDATED", "qualified_stocks", sid, name, before.instituteId(), detailOf(detail, base, rules, tg, empty));
            }
        } catch (DuplicateKeyException twice) {
            throw new IllegalArgumentException("A strategy named \"" + name + "\" already exists. Choose another name.");
        }
        return getStrategy(actor, sid);
    }

    private static Map<String, Object> detailOf(Map<String, Object> d, JsonNode base, JsonNode rules, boolean tg, boolean empty) {
        d.put("base", QswRules.describe(base));
        d.put("rules", QswRules.describe(rules));
        d.put("telegram_on", tg);
        d.put("post_when_empty", empty);
        return d;
    }

    /** A copy owned by whoever clones it, so a read-only strategy can become one's own. */
    public Map<String, Object> cloneStrategy(User actor, long id) {
        requireCan(actor, EDIT);
        scope.requireActive(actor.getId(), "Your");
        Strategy s = strategy(actor, id);
        String base = s.name().length() > 70 ? s.name().substring(0, 70) : s.name();
        String name = base + " (copy)";
        for (int n = 2; exists(actor.getId(), name); n++) name = base + " (copy " + n + ")";
        ObjectNode body = json.createObjectNode();
        body.put("name", name);
        body.set("base_filter", s.base());
        body.set("rules", s.rules());
        body.put("telegram_on", false);
        body.put("post_when_empty", s.postWhenEmpty());
        Map<String, Object> out = saveStrategy(actor, null, body);
        audit.record(actor, "QS_STRATEGY_CLONED", "qualified_stocks", ((Number) out.get("id")).longValue(), name, scope.instituteOf(actor.getId()),
            Map.of("from_strategy", id, "from_owner", s.ownerId()));
        return out;
    }

    private boolean exists(long owner, String name) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM qsw_strategy WHERE owner_id = ? AND lower(name) = lower(?) AND deleted_at IS NULL", Long.class, owner, name) > 0;
    }

    public void deleteStrategy(User actor, long id) {
        requireCan(actor, EDIT);
        Strategy s = strategy(actor, id);
        scope.requireEdit(actor, s.ownerId(), s.instituteId());
        jdbc.update("UPDATE qsw_strategy SET deleted_at = now(), updated_by = ? WHERE id = ?", actor.getId(), id);
        audit.record(actor, "QS_STRATEGY_DELETED", "qualified_stocks", id, s.name(), s.instituteId(),
            Map.of("owner_id", s.ownerId(), "rules", QswRules.describe(s.rules())));
    }

    // ── Running ─────────────────────────────────────────────────────────────────

    /**
     * Runs a strategy on one of its owner's uploads (the newest when none is named): base filter first,
     * the rules on what passed. With the Telegram switch on, the qualified stocks are posted.
     */
    public Map<String, Object> run(User actor, long strategyId, Long uploadId) {
        requireCan(actor, RUN);
        Strategy s = strategy(actor, strategyId);
        scope.requireEdit(actor, s.ownerId(), s.instituteId());
        scope.requireActive(actor.getId(), "Your");
        if (actor.getId() != s.ownerId()) scope.requireActive(s.ownerId(), "The owner's");
        long upId = uploadId != null ? uploadId : jdbc.queryForList("SELECT id FROM qsw_upload WHERE owner_id = ? AND deleted_at IS NULL ORDER BY uploaded_at DESC, id DESC LIMIT 1",
            Long.class, s.ownerId()).stream().findFirst().orElseThrow(() -> new IllegalStateException("Upload a stock file first."));
        Upload u = upload(actor, upId);
        if (u.ownerId() != s.ownerId()) throw new IllegalArgumentException("A strategy runs on its owner's own uploads only.");

        // The rules are checked again against this file's columns.
        Map<String, Type> types = u.types();
        QswRules.clean(s.base(), types, true);
        QswRules.clean(s.rules(), types, false);

        Map<Integer, Map<String, Object>> rows = rowsOf(upId);
        Map<String, Map<String, Object>> previous = previousBySymbol(u);
        String symCol = u.roleColumn("symbol");
        // Base filter first; the strategy's rules only see the stocks that pass it (QswRules.run).
        QswRules.RunResult rr = QswRules.run(s.base(), s.rules(), rows, previous, symCol);
        int afterBase = rr.afterBase(), skippedMissing = rr.skippedMissing(), noHistory = rr.noHistory();
        ArrayNode results = json.createArrayNode();
        List<Integer> qualified = new ArrayList<>(rr.qualified().keySet());
        rr.qualified().forEach((rowNo, matched) -> {
            ObjectNode r = results.addObject();
            r.put("row", rowNo);
            ArrayNode m = r.putArray("matched");
            matched.forEach(m::add);
        });
        ZonedDateTime now = ZonedDateTime.now(DateUtil.IST);
        long runId = jdbc.queryForObject("INSERT INTO qsw_run (strategy_id, owner_id, institute_id, upload_id, run_by, total, after_base, qualified, results, skipped_missing, no_history) "
            + "VALUES (?,?,?,?,?,?,?,?,CAST(? AS JSONB),?,?) RETURNING id", Long.class,
            strategyId, s.ownerId(), s.instituteId(), upId, actor.getId(), rows.size(), afterBase, qualified.size(), write(results), skippedMissing, noHistory);

        Map<String, Object> tg = null;
        if (s.telegramOn()) {
            try {
                tg = post(actor, s, runId, now);
            } catch (IllegalStateException | IllegalArgumentException e) {
                tg = new LinkedHashMap<>(Map.of("posted", 0, "message", "Not posted: " + e.getMessage()));
            }
            jdbc.update("UPDATE qsw_run SET telegram = ? WHERE id = ?", cut(String.valueOf(tg.get("message")), 400), runId);
        }
        audit.record(actor, "QS_STRATEGY_RUN", "qualified_stocks", strategyId, s.name(), s.instituteId(),
            Map.of("run_id", runId, "upload_id", upId, "total", rows.size(), "after_base", afterBase, "qualified", qualified.size(),
                   "skipped_missing", skippedMissing, "no_history", noHistory, "telegram", tg == null ? "off" : String.valueOf(tg.get("message"))));
        Map<String, Object> out = result(actor, runId);
        if (tg != null) out.put("telegram_result", tg);
        return out;
    }

    private Map<Integer, Map<String, Object>> rowsOf(long uploadId) {
        Map<Integer, Map<String, Object>> rows = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT row_no, data::text AS data FROM qsw_row WHERE upload_id = ? ORDER BY row_no", uploadId))
            rows.put(((Number) r.get("row_no")).intValue(), read(String.valueOf(r.get("data")), new TypeReference<Map<String, Object>>() {}));
        return rows;
    }

    /** The owner's upload just before this one, by symbol: what "crosses above / below" compares with. */
    private Map<String, Map<String, Object>> previousBySymbol(Upload u) {
        Map<String, Map<String, Object>> out = new HashMap<>();
        Long prevId = jdbc.queryForList("SELECT id FROM qsw_upload WHERE owner_id = ? AND deleted_at IS NULL AND id <> ? AND "
            + "(uploaded_at, id) < (SELECT uploaded_at, id FROM qsw_upload WHERE id = ?) ORDER BY uploaded_at DESC, id DESC LIMIT 1",
            Long.class, u.ownerId(), u.id(), u.id()).stream().findFirst().orElse(null);
        if (prevId == null) return out;
        Upload prev = new Upload(prevId, u.ownerId(), u.instituteId(), null, read(jdbc.queryForObject("SELECT columns::text FROM qsw_upload WHERE id = ?", String.class, prevId),
            new TypeReference<>() {}), null, null);
        String sym = prev.roleColumn("symbol");
        for (Map<String, Object> r : rowsOf(prevId).values()) out.put(String.valueOf(r.get(sym)), r);
        return out;
    }

    /** One run: the counts, and every qualified stock with its uploaded details and the rules it matched. */
    public Map<String, Object> result(User actor, long runId) {
        Map<String, Object> r = jdbc.queryForList("SELECT t.*, t.results::text AS results_text, s.name AS strategy, u.name AS owner, rb.name AS run_by_name, "
            + "to_char(t.run_at AT TIME ZONE 'Asia/Kolkata', 'YYYY-MM-DD HH24:MI') AS run_at_ist FROM qsw_run t JOIN qsw_strategy s ON s.id = t.strategy_id "
            + "JOIN users u ON u.id = t.owner_id JOIN users rb ON rb.id = t.run_by WHERE t.id = ?", runId).stream().findFirst().orElseThrow(QswScope::notFound);
        long owner = ((Number) r.get("owner_id")).longValue();
        Long inst = r.get("institute_id") == null ? null : ((Number) r.get("institute_id")).longValue();
        scope.requireSee(actor, owner, inst);
        scope.logView(actor, owner, inst, "Strategy result", runId);
        Upload u = upload(actor, ((Number) r.get("upload_id")).longValue());
        Map<Integer, Map<String, Object>> rows = rowsOf(u.id());
        List<Map<String, Object>> stocks = new ArrayList<>();
        for (JsonNode x : tree(String.valueOf(r.get("results_text")))) {
            Map<String, Object> data = rows.get(x.path("row").asInt());
            if (data == null) continue;
            Map<String, Object> m = new LinkedHashMap<>(data);
            m.put("_row", x.path("row").asInt());
            List<String> matched = new ArrayList<>();
            x.path("matched").forEach(n -> matched.add(n.asText()));
            m.put("_matched", matched);
            stocks.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("run_id", runId);
        out.put("strategy_id", r.get("strategy_id"));
        out.put("strategy", r.get("strategy"));
        out.put("owner_id", owner);
        out.put("owner", r.get("owner"));
        out.put("run_at", r.get("run_at_ist"));
        out.put("run_by", r.get("run_by_name"));
        out.put("upload", uploadMeta(actor, u));
        out.put("columns", u.columns());
        out.put("total", r.get("total"));
        out.put("after_base", r.get("after_base"));
        out.put("qualified", r.get("qualified"));
        out.put("skipped_missing", r.get("skipped_missing"));
        out.put("no_history", r.get("no_history"));
        out.put("stocks", stocks);
        out.put("telegram", r.get("telegram"));
        return out;
    }

    public List<Map<String, Object>> runs(User actor, long strategyId) {
        Strategy s = strategy(actor, strategyId);
        return jdbc.queryForList("SELECT r.id, to_char(r.run_at AT TIME ZONE 'Asia/Kolkata', 'YYYY-MM-DD HH24:MI') AS run_at, r.total, r.after_base, r.qualified, r.skipped_missing, r.no_history, "
            + "r.telegram, u.file_name, b.name AS run_by FROM qsw_run r JOIN qsw_upload u ON u.id = r.upload_id JOIN users b ON b.id = r.run_by "
            + "WHERE r.strategy_id = ? AND r.owner_id = ? ORDER BY r.id DESC LIMIT 30", strategyId, s.ownerId());
    }

    /** The qualified stocks of a run as CSV, with the rules each matched. Cells are guarded against spreadsheet formulas. */
    public String exportCsv(User actor, long runId) {
        requireCan(actor, EXPORT);
        Map<String, Object> res = result(actor, runId);
        @SuppressWarnings("unchecked") List<Map<String, Object>> cols = (List<Map<String, Object>>) res.get("columns");
        StringBuilder b = new StringBuilder("﻿");
        b.append(csv(QswMessages.DISCLAIMER)).append("\r\n");
        b.append(csv("Strategy: " + res.get("strategy") + " | Run: " + res.get("run_at") + " IST | Total " + res.get("total")
            + ", after base filter " + res.get("after_base") + ", qualified " + res.get("qualified")
            + ", skipped for missing data " + res.get("skipped_missing") + ", no earlier value for crosses " + res.get("no_history"))).append("\r\n");
        List<String> head = new ArrayList<>();
        cols.forEach(c -> head.add(String.valueOf(c.get("name"))));
        head.add("Rules matched");
        b.append(String.join(",", head.stream().map(QswService::csv).toList())).append("\r\n");
        @SuppressWarnings("unchecked") List<Map<String, Object>> stocks = (List<Map<String, Object>>) res.get("stocks");
        for (Map<String, Object> s : stocks) {
            List<String> cells = new ArrayList<>();
            for (Map<String, Object> c : cols) {
                Object v = s.get(String.valueOf(c.get("name")));
                cells.add(csv(v instanceof Number n ? QswRules.number(n.doubleValue()).replace(",", "") : v == null ? "" : v.toString()));
            }
            cells.add(csv(String.join("; ", String.valueOf(s.get("_matched")).replaceAll("^\\[|]$", "").split(", "))));
            b.append(String.join(",", cells)).append("\r\n");
        }
        audit.record(actor, "QS_EXPORT", "qualified_stocks", runId, String.valueOf(res.get("strategy")), null,
            Map.of("owner_id", res.get("owner_id"), "rows", stocks.size()));
        return b.toString();
    }

    static String csv(String v) {
        String s = v == null ? "" : v;
        if (!s.isEmpty() && "=+-@\t\r".indexOf(s.charAt(0)) >= 0 && QswFile.number(s) == null) s = "'" + s;
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }

    // ── Telegram ────────────────────────────────────────────────────────────────

    /** The messages a run would post, built by the real formatter. Never posted from here. */
    public Map<String, Object> telegramPreview(User actor, long runId) {
        Map<String, Object> res = result(actor, runId);
        Strategy s = strategy(actor, ((Number) res.get("strategy_id")).longValue());
        LocalDateTime at = LocalDateTime.parse(String.valueOf(res.get("run_at")).replace(' ', 'T'));
        List<String> parts = QswMessages.parts(at.toLocalDate(), s.name(), lines(res, at.toLocalTime()), s.postWhenEmpty());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("texts", parts);
        out.put("channel", targetFor(s).label());
        out.put("demo", telegram.demoMode());
        out.put("access", alertAccess(s.ownerId()));
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<QswMessages.Line> lines(Map<String, Object> res, LocalTime at) {
        List<Map<String, Object>> cols = (List<Map<String, Object>>) res.get("columns");
        String sym = role(cols, "symbol"), name = role(cols, "name"), price = role(cols, "price");
        String time = at.format(DateTimeFormatter.ofPattern("HH:mm"));
        List<QswMessages.Line> out = new ArrayList<>();
        for (Map<String, Object> s : (List<Map<String, Object>>) res.get("stocks"))
            out.add(new QswMessages.Line(String.valueOf(s.get(name)), String.valueOf(s.get(sym)), time, s.get(price) instanceof Number n ? n.doubleValue() : null));
        return out;
    }

    private static String role(List<Map<String, Object>> cols, String role) {
        return cols.stream().filter(c -> role.equals(c.get("role"))).map(c -> String.valueOf(c.get("name"))).findFirst().orElse(null);
    }

    /** The owner's institute channel, or the platform channel for a login with no institute. Never another institute's. */
    private TelegramAlertService.Target targetFor(Strategy s) {
        if (s.instituteId() != null) {
            TelegramAlertService.Target t = telegram.instituteTarget(s.instituteId());
            return t != null ? t : new TelegramAlertService.Target("INSTITUTE", s.instituteId(), null, null, "your institute's channel (not set yet)");
        }
        return telegram.platformTarget();
    }

    private Map<String, Object> post(User actor, Strategy s, long runId, ZonedDateTime now) {
        requireCan(actor, SEND);
        Map<String, Object> access = alertAccess(s.ownerId());
        if (!Boolean.TRUE.equals(access.get("allowed"))) throw new IllegalStateException(String.valueOf(access.get("message")));
        TelegramAlertService.Target target = targetFor(s);
        if (!target.connected())
            throw new IllegalStateException(s.instituteId() != null
                ? "Your institute has no Telegram channel yet. The Super Admin sets it in Telegram alerts."
                : "The platform Telegram channel is not connected yet.");
        Map<String, Object> res = result(actor, runId);
        LocalDate day = now.toLocalDate();
        String key = "qsw:" + s.id() + ":" + day + ":";
        if (telegram.alreadyPostedPrefix(key))
            return new LinkedHashMap<>(Map.of("posted", 0, "skipped", 0, "message", "Already posted today for this strategy; it is never posted twice."));
        List<String> parts = QswMessages.parts(day, s.name(), lines(res, now.toLocalTime()), s.postWhenEmpty());
        if (parts.isEmpty()) return new LinkedHashMap<>(Map.of("posted", 0, "skipped", 0, "message", "No stock qualified, so nothing was posted (\"No stock today\" is off)."));
        for (String p : parts) {
            String bad = QswMessages.bannedWord(p);
            if (bad != null) throw new IllegalStateException("The message contains the word \"" + bad + "\", which alerts never use. Rename the strategy or the stock name in your file.");
        }
        Map<String, Object> out = telegram.postParts(target, s.ownerId(), POST_TYPE, "Strategy " + s.name() + " " + day, key, parts);
        audit.record(actor, "QS_TELEGRAM_POSTED", "qualified_stocks", s.id(), s.name(), s.instituteId(),
            Map.of("run_id", runId, "channel", target.kind(), "messages", out.get("posted"), "demo", out.get("demo")));
        return out;
    }

    /** Telegram post history of everyone this login may see. */
    public List<Map<String, Object>> posts(User actor, Long ownerFilter) {
        QswScope.Where w = scope.where(actor);
        List<Object> args = new ArrayList<>();
        args.add(POST_TYPE);
        args.addAll(w.args());
        String own = "";
        if (ownerFilter != null) { own = " AND t.owner_id = ?"; args.add(ownerFilter); }
        return jdbc.queryForList("SELECT t.id, t.subject, t.message, t.status, t.attempts, t.error_message, t.telegram_target, t.demo, u.name AS owner, t.owner_id, "
            + "i.name AS institute, LEFT(t.created_at::text, 16) AS created_at, LEFT(t.sent_at::text, 16) AS sent_at "
            + "FROM (SELECT n.*, n.user_id AS owner_id FROM notification_delivery_log n WHERE n.channel = 'TELEGRAM' AND n.notification_type = ?) t "
            + "JOIN users u ON u.id = t.owner_id LEFT JOIN institutions i ON i.id = t.institute_id WHERE " + w.sql() + own + " ORDER BY t.id DESC LIMIT 200",
            args.toArray());
    }

    /**
     * Whether this login's alerts may post, and until when. Platform staff are not limited. An institute
     * member's alerts end with the institute's plan; anyone else's with their own (users.plan_expiry).
     * A plan end with no time ends at 23:59 IST that day.
     */
    public Map<String, Object> alertAccess(long userId) {
        Map<String, Object> u = jdbc.queryForList("SELECT u.role_code, u.plan_expiry, COALESCE(i.subscription_expiry, i.plan_expiry) AS inst_expiry, i.name AS institute "
            + "FROM users u LEFT JOIN institutions i ON i.id = u.institution_id WHERE u.id = ?", userId).stream().findFirst().orElse(Map.of());
        String role = String.valueOf(u.get("role_code"));
        Map<String, Object> out = new LinkedHashMap<>();
        if (Set.of("SUPER_ADMIN", "ADMIN", "STAFF").contains(role)) {
            out.put("allowed", true);
            out.put("unlimited", true);
            out.put("message", "Telegram alerts: not limited by a plan for this login.");
            return out;
        }
        boolean inst = QswScope.INSTITUTE_ROLES.contains(role);
        // SEBI circular of 8 May 2026 (FAQ 8): naming stocks on prices from the last 30 days is not education.
        // Retail and other platform logins see live prices, and their alerts would go out on the company's
        // own channel, so they do not post. Institute logins post on 30-day-delayed prices to their institute.
        if (!inst) {
            out.put("allowed", false);
            out.put("message", "Telegram alerts are not available for this login: they would name stocks on live prices "
                + "in the company's channel, which SEBI allows only for registered research analysts.");
            return out;
        }
        String raw = inst ? (String) u.get("inst_expiry") : (String) u.get("plan_expiry");
        ZonedDateTime until = planEnd(raw);
        String whose = inst ? "your institute's plan" : "your plan";
        if (until == null) {
            out.put("allowed", false);
            out.put("message", "Telegram alerts are off: no end date is on record for " + whose + ". Ask the Super Admin to set it.");
            return out;
        }
        boolean ok = ZonedDateTime.now(DateUtil.IST).isBefore(until);
        out.put("allowed", ok);
        out.put("expires_at", until.toOffsetDateTime().toString());
        out.put("expires_label", WHEN.format(until) + " IST");
        out.put("message", ok ? "Telegram alerts are active until " + WHEN.format(until) + " IST (end of " + whose + ")."
                              : "Telegram alerts expired on " + WHEN.format(until) + " IST with " + whose + ". Renew it to post again.");
        return out;
    }

    static ZonedDateTime planEnd(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String s = raw.trim().replace(' ', 'T');
        try {
            if (s.length() >= 16) return LocalDateTime.parse(s.length() > 19 ? s.substring(0, 19) : s).atZone(DateUtil.IST);
            if (s.length() >= 10) return LocalDate.parse(s.substring(0, 10)).atTime(23, 59).atZone(DateUtil.IST);
        } catch (DateTimeException e) {
            return null;
        }
        return null;
    }

    // ── Helpers ─────────────────────────────────────────────────────────────────

    private void requireCan(User actor, String perm) {
        if (!permissions.can(actor, perm)) throw QswScope.notFound();
    }

    static String cleanName(String raw) {
        String n = raw == null ? "" : raw.replaceAll("\\p{Cntrl}", "").trim();
        if (n.isEmpty()) throw new IllegalArgumentException("Give the strategy a name.");
        if (n.length() > 80) throw new IllegalArgumentException("Keep the name under 80 characters.");
        String bad = QswMessages.bannedWord(n);
        if (bad != null) throw new IllegalArgumentException("Strategy names cannot use the word \"" + bad + "\".");
        return n;
    }

    private static String safeName(String f) {
        String n = f == null ? "upload" : f.replaceAll("[\\\\/]", "_").replaceAll("\\p{Cntrl}", "").trim();
        return n.length() > 200 ? n.substring(0, 200) : n.isEmpty() ? "upload" : n;
    }

    private String write(Object o) {
        try { return json.writeValueAsString(o); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    private <T> T read(String s, TypeReference<T> t) {
        try { return json.readValue(s, t); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    private JsonNode tree(String s) {
        try { return s == null || "null".equals(s) ? QswRules.emptyGroup() : json.readTree(s); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    private static String cut(String s, int n) { return s == null || s.length() <= n ? s : s.substring(0, n); }
}
