package com.traderakshak.service.strategybuilder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;

/** Strategies and their versions. Every query names the owner, so another person's id is simply not found. */
@Service @RequiredArgsConstructor
public class SbStrategies {

    private static final int MAX_DEFINITION = 200_000;

    /** A strategy with what the lists show beside it: its last backtest and whether it can be paper traded. */
    private static final String SELECT = """
        SELECT s.id, s.name, s.description, array_to_json(s.tags)::text AS tags, s.status, s.watched, s.draft_json::text AS draft,
               s.current_version_id, v.version_no, s.created_at, s.updated_at,
               r.id AS run_id, (r.metrics_json->>'totalReturnPct')::float8 AS run_return, (r.metrics_json->>'maxDrawdownPct')::float8 AS run_dd, r.finished_at AS run_at,
               EXISTS (SELECT 1 FROM backtest_run b WHERE b.strategy_version_id=s.current_version_id AND b.status='COMPLETED') AS tested,
               EXISTS (SELECT 1 FROM paper_session p WHERE p.strategy_version_id=s.current_version_id AND p.status<>'STOPPED') AS trading
        FROM strategy s LEFT JOIN strategy_version v ON v.id=s.current_version_id
        LEFT JOIN LATERAL (SELECT b.* FROM backtest_run b JOIN strategy_version x ON x.id=b.strategy_version_id
                           WHERE x.strategy_id=s.id AND b.status='COMPLETED' ORDER BY b.finished_at DESC LIMIT 1) r ON TRUE
        WHERE s.deleted_at IS NULL AND s.user_id=?""";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final SbJson json;
    private final SbEngine engine;

    record Version(String id, String strategyId, int no, JsonNode definition, JsonNode meta, ObjectNode asJson) {}

    // ── Reading ──────────────────────────────────────────────────────────────

    public List<ObjectNode> list(long user) { return jdbc.query(SELECT + " ORDER BY s.updated_at DESC", (r, i) -> strategy(r, user), user); }

    public ObjectNode get(long user, String id) {
        return jdbc.query(SELECT + " AND s.id=?", (r, i) -> strategy(r, user), user, id).stream().findFirst()
            .orElseThrow(() -> new SbException(404, "Strategy not found."));
    }

    private ObjectNode strategy(java.sql.ResultSet r, long user) throws java.sql.SQLException {
        ObjectNode s = json.object();
        s.put("id", r.getString("id")).put("userId", String.valueOf(user)).put("name", r.getString("name")).put("description", r.getString("description"));
        s.set("tags", json.read(r.getString("tags")));
        s.put("status", r.getString("status")).put("watched", r.getBoolean("watched"));
        s.put("currentVersionId", r.getString("current_version_id")).put("currentVersionNo", r.getInt("version_no"));
        s.set("draft", json.read(r.getString("draft")));
        if (r.getString("run_id") == null) s.putNull("lastBacktest");
        else s.putObject("lastBacktest").put("runId", r.getString("run_id")).put("netReturnPct", r.getDouble("run_return"))
            .put("maxDrawdownPct", r.getDouble("run_dd")).put("finishedAt", SbJson.iso(r.getTimestamp("run_at")));
        s.put("createdAt", SbJson.iso(r.getTimestamp("created_at"))).put("updatedAt", SbJson.iso(r.getTimestamp("updated_at")));
        int no = r.getInt("version_no");
        String why = "ARCHIVED".equals(r.getString("status")) ? "Archived strategies cannot be paper traded."
            : r.getString("current_version_id") == null ? "Save a version first."
            : !r.getBoolean("tested") ? "Run a backtest of v" + no + " first."
            : r.getBoolean("trading") ? "v" + no + " is already being paper traded." : null;
        s.putObject("paper").put("ok", why == null).put("reason", why == null ? "v" + no + " has a completed backtest." : why);
        return s;
    }

    public ObjectNode withVersion(long user, String id) {
        ObjectNode s = get(user, id), out = json.object();
        out.set("strategy", s);
        out.set("version", s.get("currentVersionId").isNull() ? null : version(user, s.get("currentVersionId").asText()).asJson());
        return out;
    }

    Version version(long user, String versionId) {
        return versions("v.id=? AND s.user_id=?", versionId, user).stream().findFirst().orElseThrow(() -> new SbException(404, "Version not found."));
    }

    /** The current version of a strategy that can be run; refuses with the reason otherwise. */
    Version runnable(long user, String strategyId) {
        ObjectNode s = get(user, strategyId);
        if (s.get("currentVersionId").isNull()) throw new SbException(409, "Save the strategy as a version first.");
        if ("ARCHIVED".equals(s.get("status").asText())) throw new SbException(409, "Archived strategies cannot be run. Restore it first.");
        return version(user, s.get("currentVersionId").asText());
    }

    public List<ObjectNode> history(long user, String id, String compare) {
        get(user, id);
        List<Version> all = versions("v.strategy_id=? AND s.user_id=?", id, user);
        if (compare != null && !compare.isBlank()) {
            Set<String> wanted = Set.of(compare.trim().toLowerCase().split("\\s*,\\s*"));
            all = all.stream().filter(v -> wanted.contains("v" + v.no()) || wanted.contains(String.valueOf(v.no()))).toList();
        }
        return all.stream().map(Version::asJson).toList();
    }

    private List<Version> versions(String where, Object... args) {
        return jdbc.query("SELECT v.id, v.strategy_id, v.version_no, v.definition_json::text, v.meta_json::text, v.change_note, v.created_at "
            + "FROM strategy_version v JOIN strategy s ON s.id=v.strategy_id WHERE s.deleted_at IS NULL AND " + where + " ORDER BY v.version_no DESC", (r, i) -> {
                ObjectNode v = json.object().put("id", r.getString(1)).put("strategyId", r.getString(2)).put("versionNo", r.getInt(3));
                JsonNode def = json.read(r.getString(4)), meta = json.read(r.getString(5));
                v.set("definition", def);
                v.set("meta", meta);
                v.put("changeNote", r.getString(6)).put("createdAt", SbJson.iso(r.getTimestamp(7)));
                return new Version(r.getString(1), r.getString(2), r.getInt(3), def, meta, v);
            }, args);
    }

    // ── Checking ─────────────────────────────────────────────────────────────

    /** Everything the engine can say about a definition without prices. */
    JsonNode check(JsonNode definition, JsonNode meta, JsonNode settings, JsonNode config) {
        Map<String, Object> ask = new LinkedHashMap<>();
        ask.put("op", "check");
        ask.put("definition", definition(definition));
        if (meta != null) ask.put("meta", meta);
        if (settings != null) ask.put("settings", settings);
        if (config != null) ask.put("config", config);
        try {
            return engine.ask(ask);
        } catch (SbException e) {
            if (e.getStatus() == 500) throw new SbException(400, "The strategy could not be read.");
            throw e;
        }
    }

    public JsonNode validate(JsonNode body) { return check(body.get("definition"), meta(body.get("meta"), false), null, null).get("messages"); }

    private JsonNode definition(JsonNode d) {
        if (d == null || !d.isObject() || !d.path("setup").isObject() || !d.path("entry").isObject() || !d.path("exit").isObject())
            throw new SbException(400, "The strategy could not be read.");
        if (d.toString().length() > MAX_DEFINITION) throw new SbException(400, "The strategy is too large.");
        return d;
    }

    private void requireValid(JsonNode definition, JsonNode meta) {
        JsonNode messages = check(definition, meta, null, null).get("messages");
        for (JsonNode m : messages) if ("error".equals(m.path("level").asText())) throw new SbException(422, "The strategy has validation errors.", messages);
    }

    /** Name, description and tags, cleaned. {@code strict}: the name must be usable. The rules of validation.ts, so a draft needs no engine. */
    private ObjectNode meta(JsonNode m, boolean strict) {
        String name = m == null ? "" : m.path("name").asText("").trim(), about = m == null ? "" : m.path("description").asText("");
        if (strict && (name.length() < 3 || name.length() > 80)) throw nameProblem(422, "Strategy name must be 3–80 characters.");
        if (about.length() > 500) throw new SbException(422, "Description can be at most 500 characters.");
        ObjectNode out = json.object().put("name", name).put("description", about);
        ArrayNode tags = out.putArray("tags");
        Set<String> seen = new LinkedHashSet<>();
        if (m != null) m.path("tags").forEach(t -> { String x = t.asText("").trim(); if (!x.isEmpty() && x.length() <= 40 && seen.size() < 20) seen.add(x); });
        seen.forEach(tags::add);
        return out;
    }

    private SbException nameProblem(int status, String message) {
        ArrayNode details = json.array();
        details.addObject().put("code", "V13").put("level", "error").put("message", message).put("path", "meta.name");
        return new SbException(status, message, details);
    }

    private SbException nameTaken(JsonNode meta) { return nameProblem(409, "You already have a strategy named \"" + meta.get("name").asText() + "\"."); }

    // ── Writing ──────────────────────────────────────────────────────────────

    public ObjectNode create(long user, JsonNode body) {
        JsonNode def = definition(body.get("definition"));
        ObjectNode meta = meta(body.get("meta"), true);
        boolean draft = body.path("asDraft").asBoolean();
        if (!draft) requireValid(def, meta);
        return create(user, meta, def, draft, body.path("changeNote").asText(""));
    }

    ObjectNode create(long user, ObjectNode meta, JsonNode def, boolean draft, String note) {
        String id = SbJson.id('S');
        try {
            tx.executeWithoutResult(t -> {
                jdbc.update("INSERT INTO strategy(id,user_id,name,description,tags,draft_json) VALUES (?,?,?,?,ARRAY(SELECT json_array_elements_text(?::json)),?::json)",
                    id, user, meta.get("name").asText(), meta.get("description").asText(), meta.get("tags").toString(), draft ? def.toString() : null);
                if (!draft) addVersion(id, meta, def, note.isBlank() ? "Initial version" : note);
            });
        } catch (DuplicateKeyException e) { throw nameTaken(meta); }
        return get(user, id);
    }

    private String addVersion(String strategyId, JsonNode meta, JsonNode def, String note) {
        String id = SbJson.id('V');
        int no = jdbc.queryForObject("SELECT COALESCE(MAX(version_no),0)+1 FROM strategy_version WHERE strategy_id=?", Integer.class, strategyId);
        String text = note == null || note.isBlank() ? "Version " + no : note.trim();
        jdbc.update("INSERT INTO strategy_version(id,strategy_id,version_no,definition_json,meta_json,change_note) VALUES (?,?,?,?::json,?::json,?)",
            id, strategyId, no, def.toString(), meta.toString(), text.length() > 500 ? text.substring(0, 500) : text);
        jdbc.update("UPDATE strategy SET current_version_id=?, status=CASE WHEN status='DRAFT' THEN 'SAVED' ELSE status END, updated_at=now() WHERE id=?", id, strategyId);
        return id;
    }

    /** One writer at a time per strategy, and only its owner. */
    private void lock(long user, String id) {
        if (jdbc.queryForList("SELECT id FROM strategy WHERE id=? AND user_id=? AND deleted_at IS NULL FOR UPDATE", String.class, id, user).isEmpty())
            throw new SbException(404, "Strategy not found.");
    }

    public ObjectNode saveDraft(long user, String id, JsonNode body) {
        JsonNode def = definition(body.get("definition"));
        ObjectNode meta = meta(body.get("meta"), false);
        String name = meta.get("name").asText();
        tx.executeWithoutResult(t -> {
            lock(user, id);
            // A name that cannot be used yet - too short, or taken - waits for the real save, which says why.
            jdbc.update("UPDATE strategy SET description=?, tags=ARRAY(SELECT json_array_elements_text(?::json)), draft_json=?::json, updated_at=now(), "
                + "name=CASE WHEN char_length(?) BETWEEN 3 AND 80 AND NOT EXISTS (SELECT 1 FROM strategy o WHERE o.user_id=strategy.user_id AND o.id<>strategy.id "
                + "AND o.deleted_at IS NULL AND o.status<>'ARCHIVED' AND lower(o.name)=lower(?)) THEN ? ELSE name END WHERE id=?",
                meta.get("description").asText(), meta.get("tags").toString(), def.toString(), name, name, name, id);
        });
        return get(user, id);
    }

    public ObjectNode saveVersion(long user, String id, JsonNode body) {
        JsonNode def = definition(body.get("definition"));
        ObjectNode meta = meta(body.get("meta"), true);
        get(user, id);
        requireValid(def, meta);
        Boolean created;
        try {
            created = tx.execute(t -> {
                lock(user, id);
                Version cur = versions("v.id=(SELECT current_version_id FROM strategy WHERE id=?)", id).stream().findFirst().orElse(null);
                jdbc.update("UPDATE strategy SET name=?, description=?, tags=ARRAY(SELECT json_array_elements_text(?::json)), draft_json=NULL, updated_at=now() WHERE id=?",
                    meta.get("name").asText(), meta.get("description").asText(), meta.get("tags").toString(), id);
                if (cur != null && cur.definition().equals(def) && cur.meta().equals(meta)) return false;
                addVersion(id, meta, def, body.path("changeNote").asText(""));
                return true;
            });
        } catch (DuplicateKeyException e) { throw nameTaken(meta); }
        ObjectNode out = withVersion(user, id);
        return out.put("created", Boolean.TRUE.equals(created));
    }

    public ObjectNode duplicate(long user, String id) {
        ObjectNode src = withVersion(user, id);
        JsonNode s = src.get("strategy"), def = s.get("draft").isNull() ? src.path("version").path("definition") : s.get("draft");
        if (!def.isObject()) throw new SbException(409, "Nothing to duplicate yet.");
        boolean valid = true;
        ObjectNode meta = json.object().put("description", s.get("description").asText());
        meta.set("tags", s.get("tags"));
        try { requireValid(def, meta(json.object().put("name", "Copy"), true)); }
        catch (SbException e) { if (e.getStatus() != 422) throw e; valid = false; }           // an unfinished draft copies as a draft
        String name = s.get("name").asText();
        for (int k = 1; ; k++) {
            String n = (k == 1 ? "Copy of " : "Copy " + k + " of ") + name;
            meta.put("name", n.length() > 80 ? n.substring(0, 80).trim() : n);
            if (!taken(user, meta.get("name").asText())) return create(user, ordered(meta), def, !valid, "Duplicated from \"" + name + "\"");
        }
    }

    boolean taken(long user, String name) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM strategy WHERE user_id=? AND lower(name)=lower(?) AND deleted_at IS NULL AND status<>'ARCHIVED')", Boolean.class, user, name));
    }

    private ObjectNode ordered(ObjectNode m) {
        ObjectNode o = json.object().put("name", m.get("name").asText()).put("description", m.get("description").asText());
        o.set("tags", m.get("tags"));
        return o;
    }

    public ObjectNode setWatched(long user, String id, boolean on) {
        if (jdbc.update("UPDATE strategy SET watched=? WHERE id=? AND user_id=? AND deleted_at IS NULL", on, id, user) == 0) throw new SbException(404, "Strategy not found.");
        return get(user, id);
    }

    public ObjectNode setArchived(long user, String id, boolean on) {
        try {
            tx.executeWithoutResult(t -> {
                lock(user, id);
                if (on && active(id)) throw new SbException(409, "Stop its paper-trading session before archiving.");
                if (on) {
                    jdbc.update("UPDATE strategy SET status='ARCHIVED', updated_at=now() WHERE id=?", id);
                    stopJobs(id);
                } else jdbc.update("UPDATE strategy SET status=" + IDLE_STATUS + ", updated_at=now() WHERE id=? AND status='ARCHIVED'", id);
            });
        } catch (DuplicateKeyException e) {
            throw new SbException(409, "Another strategy has this name now. Rename that one before restoring this.");
        }
        return get(user, id);
    }

    /** The status of a strategy that is neither archived nor paper trading. */
    static final String IDLE_STATUS = "CASE WHEN EXISTS (SELECT 1 FROM backtest_run b JOIN strategy_version x ON x.id=b.strategy_version_id WHERE x.strategy_id=strategy.id AND b.status='COMPLETED') "
        + "THEN 'BACKTESTED' WHEN current_version_id IS NOT NULL THEN 'SAVED' ELSE 'DRAFT' END";

    private boolean active(String id) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM paper_session p JOIN strategy_version v ON v.id=p.strategy_version_id WHERE v.strategy_id=? AND p.status<>'STOPPED')", Boolean.class, id));
    }

    private void stopJobs(String id) {
        for (String table : List.of("backtest_run", "optimization_job"))
            jdbc.update("UPDATE " + table + " SET cancel_requested=TRUE WHERE status IN ('QUEUED','RUNNING') AND strategy_version_id IN (SELECT id FROM strategy_version WHERE strategy_id=?)", id);
    }

    /** Hidden, not erased: its versions stay for whatever refers to them. */
    public void remove(long user, String id) {
        tx.executeWithoutResult(t -> {
            lock(user, id);
            String status = jdbc.queryForObject("SELECT status FROM strategy WHERE id=?", String.class, id);
            if (!"DRAFT".equals(status) && !"ARCHIVED".equals(status)) throw new SbException(409, "Archive the strategy before deleting it.");
            stopJobs(id);
            jdbc.update("UPDATE strategy SET deleted_at=now(), updated_at=now() WHERE id=?", id);
        });
    }

    public ObjectNode restore(long user, String id, String versionId) {
        Version v = versions("v.id=? AND v.strategy_id=? AND s.user_id=?", versionId, id, user).stream().findFirst().orElseThrow(() -> new SbException(404, "Version not found."));
        String made;
        try {
            made = tx.execute(t -> {
                lock(user, id);
                jdbc.update("UPDATE strategy SET name=?, description=?, tags=ARRAY(SELECT json_array_elements_text(?::json)), draft_json=NULL WHERE id=?",
                    v.meta().path("name").asText(), v.meta().path("description").asText(), v.meta().path("tags").toString(), id);
                return addVersion(id, v.meta(), v.definition(), "Restored from v" + v.no());
            });
        } catch (DuplicateKeyException e) { throw nameTaken(v.meta()); }
        return version(user, made).asJson();
    }
}
