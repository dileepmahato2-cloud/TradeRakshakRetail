package com.traderakshak.service.rules;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.entity.User;
import com.traderakshak.security.PermissionService;
import com.traderakshak.service.AuditLog;
import com.traderakshak.service.qsw.QswScope;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.util.*;

/**
 * Condition markers: a person's rules shown on their chart ("when my condition is met"). A marker holds
 * its own rule, or a copy of a saved strategy, and how it looks. The chart works the markers out in the
 * browser with the shared engine over the bars it was given (already cut off for institute logins); the
 * server stores and checks the rules, enforces the per-role limits and who may see what, and audits
 * create, change, share, delete and alert switches.
 */
@Service
@RequiredArgsConstructor
public class ConditionMarkerService {

    public static final String USE = "chart_marker.edit", BUILD = "rule_builder.view", ALERT = "chart_alert.create";
    public static final List<String> SHAPES = List.of("arrow_up", "arrow_down", "triangle_up", "triangle_down", "circle", "square", "diamond", "flag", "cross");
    public static final List<String> POSITIONS = List.of("above", "below", "on");
    public static final List<String> SIZES = List.of("small", "medium", "large");
    /** start: a marker where the condition becomes met (the alert's moment); every: on each candle where it is met. */
    public static final List<String> MARKS = List.of("start", "every");
    public static final int MAX_LABEL = 12;
    /** Neutral defaults: blue and grey. Any colour may be chosen. */
    public static final List<String> COLOURS = List.of("#3b82f6", "#64748b", "#0ea5e9", "#6366f1", "#14b8a6", "#a855f7", "#f59e0b", "#ec4899");

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final RuleEngine engine;
    private final RuleLimits limits;
    private final RuleVisibility visibility;
    private final RuleStrategyService strategies;
    private final PermissionService permissions;
    private final AuditLog audit;
    private final TimeframeRegistryService registry;

    public record Marker(long id, long ownerId, Long instituteId, String name, JsonNode definition, Long strategyId,
                         List<String> ignored, JsonNode style, int order, boolean active, String shared) {}

    // ── Reading ──────────────────────────────────────────────────────────────

    public Map<String, Object> list(User u, Long owner) {
        long who = owner == null ? u.getId() : owner;
        Map<String, Object> out = new LinkedHashMap<>();
        if (who != u.getId()) {
            Long inst = visibility.instituteOf(who);
            if (!visibility.maySee(u, who, inst, "none")) throw QswScope.notFound();
            audit.record(u, "RULE_VIEW_OTHERS_MARKERS", "chart_condition_marker", null, "markers", inst, Map.of("owner_id", who));
            out.put("shared", List.of());
        } else {
            QswScope.Where w = visibility.sharedWithMe(u);
            out.put("shared", query("WHERE " + w.sql(), w.args().toArray()).stream().map(m -> view(u, m)).toList());
        }
        out.put("owner_id", who);
        out.put("read_only", who != u.getId());
        out.put("items", query("WHERE t.owner_id = ?", who).stream().map(m -> view(u, m)).toList());
        out.put("limits", limits.of(u).toMap());
        out.put("can_build", permissions.can(u, BUILD));
        out.put("can_alert", permissions.can(u, ALERT));
        out.put("can_save", permissions.can(u, RuleStrategyService.SAVE));
        out.put("can_share", permissions.can(u, RuleStrategyService.SHARE));
        out.put("shapes", SHAPES);
        out.put("positions", POSITIONS);
        out.put("sizes", SIZES);
        out.put("marks", MARKS);
        out.put("colours", COLOURS);
        out.put("max_label", MAX_LABEL);
        out.put("alert_timeframes", registry.alertTimeframes("CASH"));
        return out;
    }

    private Map<String, Object> view(User u, Marker m) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("id", m.id);
        v.put("owner_id", m.ownerId);
        if (m.ownerId != u.getId()) v.put("owner_name", visibility.ownerName(m.ownerId));
        v.put("name", m.name);
        v.put("definition", m.definition);
        v.put("strategy_id", m.strategyId);
        v.put("ignored_clauses", m.ignored);
        v.put("style", m.style);
        v.put("order", m.order);
        v.put("active", m.active);
        v.put("shared", m.shared);
        v.put("read_only", m.ownerId != u.getId());
        v.put("alert", alertOf(m.id));
        return v;
    }

    private Map<String, Object> alertOf(long markerId) {
        return jdbc.query("SELECT id, timeframe, telegram, notify, active FROM chart_alert WHERE kind = 'condition' AND ref_id = ?", (r, i) -> {
            Map<String, Object> a = new LinkedHashMap<>();
            a.put("id", r.getLong(1));
            a.put("timeframe", r.getString(2));
            a.put("telegram", r.getBoolean(3));
            a.put("notify", r.getBoolean(4));
            a.put("active", r.getBoolean(5));
            return a;
        }, markerId).stream().findFirst().orElse(null);
    }

    public Optional<Marker> byId(long id) { return query("WHERE t.id = ?", id).stream().findFirst(); }

    private List<Marker> query(String where, Object... args) {
        return jdbc.query("SELECT t.id, t.owner_id, t.institute_id, t.name, t.definition::text AS def, t.strategy_id, t.ignored_clauses::text AS ign, "
                + "t.style::text AS sty, t.sort_order, t.active, t.shared FROM chart_condition_marker t " + where + " ORDER BY t.owner_id, t.sort_order, t.id",
            (r, i) -> new Marker(r.getLong("id"), r.getLong("owner_id"), (Long) r.getObject("institute_id"), r.getString("name"), read(r.getString("def")),
                (Long) r.getObject("strategy_id"), ids(read(r.getString("ign"))), read(r.getString("sty")), r.getInt("sort_order"),
                r.getBoolean("active"), r.getString("shared")), args);
    }

    private JsonNode read(String json) {
        try { return mapper.readTree(json); } catch (IOException e) { throw new IllegalStateException("A saved marker could not be read."); }
    }

    private static List<String> ids(JsonNode n) {
        List<String> out = new ArrayList<>();
        if (n != null && n.isArray()) for (JsonNode x : n) if (x.isTextual() && x.asText().matches("[A-Za-z0-9_-]{1,40}")) out.add(x.asText());
        return out;
    }

    // ── Changing ─────────────────────────────────────────────────────────────

    /** Body: name, style, active, ignored_clauses, and either strategy_id (a saved strategy) or definition (own rule). */
    public Map<String, Object> create(User u, Map<String, Object> body) {
        RuleLimits.Limits lim = limits.of(u);
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM chart_condition_marker WHERE owner_id = ?", Integer.class, u.getId());
        if (n != null && n >= lim.maxRules()) throw new IllegalArgumentException("You can have at most " + lim.maxRules() + " marker rules. Delete one first.");
        String name = name(body);
        Source src = source(u, body, null);
        List<String> ignored = ignored(body);
        check(u, src.rule, ignored);
        boolean active = body == null || !Boolean.FALSE.equals(body.get("active"));
        if (active) requireRoomForActive(u, lim, null);
        JsonNode style = style(body == null ? null : body.get("style"), name);
        Integer next = jdbc.queryForObject("SELECT COALESCE(MAX(sort_order), -1) + 1 FROM chart_condition_marker WHERE owner_id = ?", Integer.class, u.getId());
        Long id;
        try {
            id = jdbc.queryForObject("INSERT INTO chart_condition_marker (owner_id, institute_id, name, definition, strategy_id, ignored_clauses, style, sort_order, active) "
                    + "VALUES (?, ?, ?, CAST(? AS jsonb), ?, CAST(? AS jsonb), CAST(? AS jsonb), ?, ?) RETURNING id",
                Long.class, u.getId(), visibility.instituteOf(u.getId()), name, src.rule.toString(), src.strategyId, json(ignored), style.toString(), next, active);
        } catch (DuplicateKeyException e) {
            throw new IllegalArgumentException("You already have a marker rule called \"" + name + "\".");
        }
        audit.record(u, "RULE_MARKER_CREATE", "chart_condition_marker", id, name, null,
            Map.of("from_strategy", src.strategyId == null ? "no" : String.valueOf(src.strategyId), "clauses", RuleEngine.clauseCount(src.rule), "ignored", ignored.size()));
        return Map.of("id", id, "list", list(u, null));
    }

    public Map<String, Object> update(User u, long id, Map<String, Object> body) {
        Marker m = own(u, id);
        String name = body != null && body.containsKey("name") ? name(body) : m.name;
        Source src = body != null && (body.containsKey("definition") || body.containsKey("strategy_id")) ? source(u, body, m) : new Source(m.definition, m.strategyId);
        List<String> ignored = body != null && body.containsKey("ignored_clauses") ? ignored(body) : m.ignored;
        check(u, src.rule, ignored);
        boolean active = body != null && body.containsKey("active") ? Boolean.TRUE.equals(body.get("active")) : m.active;
        if (active && !m.active) requireRoomForActive(u, limits.of(u), id);
        JsonNode style = body != null && body.containsKey("style") ? style(body.get("style"), name) : m.style;
        try {
            jdbc.update("UPDATE chart_condition_marker SET name = ?, definition = CAST(? AS jsonb), strategy_id = ?, ignored_clauses = CAST(? AS jsonb), "
                    + "style = CAST(? AS jsonb), active = ?, updated_at = now() WHERE id = ? AND owner_id = ?",
                name, src.rule.toString(), src.strategyId, json(ignored), style.toString(), active, id, u.getId());
        } catch (DuplicateKeyException e) {
            throw new IllegalArgumentException("You already have a marker rule called \"" + name + "\".");
        }
        audit.record(u, "RULE_MARKER_UPDATE", "chart_condition_marker", id, name, null, Map.of("was", m.name, "active", active));
        return Map.of("id", id, "list", list(u, null));
    }

    /** A copy with " (copy)" after the name, switched off so it does not count against active markers. */
    public Map<String, Object> copy(User u, long id) {
        Marker m = byId(id).orElseThrow(QswScope::notFound);
        visibility.requireSee(u, m.ownerId, m.instituteId, m.shared);     // a shared marker may be copied into one's own list
        if (!permissions.can(u, BUILD) && m.strategyId == null && m.ownerId != u.getId()) throw QswScope.notFound();
        Map<String, Object> body = new LinkedHashMap<>();
        String base = m.name.length() > 33 ? m.name.substring(0, 33) : m.name;
        String name = base + " (copy)";
        for (int i = 2; exists(u.getId(), name); i++) name = base + " (copy " + i + ")";
        body.put("name", name);
        body.put("definition", m.definition);
        body.put("ignored_clauses", m.ignored);
        body.put("style", m.style);
        body.put("active", false);
        if (m.strategyId != null) body.put("strategy_copy", true);
        return createCopy(u, body, m);
    }

    private Map<String, Object> createCopy(User u, Map<String, Object> body, Marker from) {
        RuleLimits.Limits lim = limits.of(u);
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM chart_condition_marker WHERE owner_id = ?", Integer.class, u.getId());
        if (n != null && n >= lim.maxRules()) throw new IllegalArgumentException("You can have at most " + lim.maxRules() + " marker rules. Delete one first.");
        String name = body.get("name").toString();
        check(u, from.definition, from.ignored);
        Integer next = jdbc.queryForObject("SELECT COALESCE(MAX(sort_order), -1) + 1 FROM chart_condition_marker WHERE owner_id = ?", Integer.class, u.getId());
        Long id = jdbc.queryForObject("INSERT INTO chart_condition_marker (owner_id, institute_id, name, definition, strategy_id, ignored_clauses, style, sort_order, active) "
                + "VALUES (?, ?, ?, CAST(? AS jsonb), ?, CAST(? AS jsonb), CAST(? AS jsonb), ?, FALSE) RETURNING id",
            Long.class, u.getId(), visibility.instituteOf(u.getId()), name, from.definition.toString(), from.strategyId, json(from.ignored), from.style.toString(), next);
        audit.record(u, "RULE_MARKER_COPY", "chart_condition_marker", id, name, null, Map.of("from", from.id, "from_owner", from.ownerId));
        return Map.of("id", id, "list", list(u, null));
    }

    private boolean exists(long owner, String name) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM chart_condition_marker WHERE owner_id = ? AND name = ?", Integer.class, owner, name);
        return n != null && n > 0;
    }

    public Map<String, Object> delete(User u, long id) {
        Marker m = own(u, id);
        jdbc.update("DELETE FROM chart_condition_marker WHERE id = ? AND owner_id = ?", id, u.getId());
        audit.record(u, "RULE_MARKER_DELETE", "chart_condition_marker", id, m.name, null, Map.of());
        return Map.of("list", list(u, null));
    }

    /** New order of this login's markers: every id once. */
    @Transactional
    public Map<String, Object> reorder(User u, Map<String, Object> body) {
        Object raw = body == null ? null : body.get("ids");
        if (!(raw instanceof List<?> list)) throw new IllegalArgumentException("Send the markers in their new order.");
        List<Long> ids = new ArrayList<>();
        for (Object o : list) {
            try { ids.add(Long.parseLong(String.valueOf(o))); } catch (NumberFormatException e) { throw new IllegalArgumentException("Send the markers in their new order."); }
        }
        List<Long> mine = jdbc.queryForList("SELECT id FROM chart_condition_marker WHERE owner_id = ? ORDER BY id", Long.class, u.getId());
        if (ids.size() != mine.size() || !new HashSet<>(ids).equals(new HashSet<>(mine))) throw new IllegalArgumentException("The list changed. Open the panel again.");
        for (int i = 0; i < ids.size(); i++) jdbc.update("UPDATE chart_condition_marker SET sort_order = ? WHERE id = ? AND owner_id = ?", i, ids.get(i), u.getId());
        audit.record(u, "RULE_MARKER_REORDER", "chart_condition_marker", null, "order", null, Map.of("count", ids.size()));
        return Map.of("list", list(u, null));
    }

    public Map<String, Object> share(User u, long id, Map<String, Object> body) {
        if (!permissions.can(u, RuleStrategyService.SHARE)) throw QswScope.notFound();
        Marker m = own(u, id);
        String shared = body == null || body.get("shared") == null ? "none" : body.get("shared").toString();
        visibility.checkShare(u, shared, m.instituteId);
        jdbc.update("UPDATE chart_condition_marker SET shared = ?, updated_at = now() WHERE id = ? AND owner_id = ?", shared, id, u.getId());
        audit.record(u, "RULE_MARKER_SHARE", "chart_condition_marker", id, m.name, m.instituteId, Map.of("shared", shared, "was", m.shared));
        return Map.of("list", list(u, null));
    }

    /** "Send to Telegram" and "Notify me" for one of this login's markers, on one timeframe. Both off removes the alert. */
    public Map<String, Object> setAlert(User u, long id, Map<String, Object> body) {
        if (!permissions.can(u, ALERT)) throw QswScope.notFound();
        Marker m = own(u, id);
        boolean telegram = body != null && Boolean.TRUE.equals(body.get("telegram"));
        boolean notify = body != null && Boolean.TRUE.equals(body.get("notify"));
        String tf = body == null || body.get("timeframe") == null ? "1D" : body.get("timeframe").toString();
        if (!registry.alertTimeframes("CASH").contains(tf)) throw new IllegalArgumentException(registry.alertTimeframeProblem("CASH"));
        if (!telegram && !notify) {
            jdbc.update("DELETE FROM chart_alert WHERE kind = 'condition' AND ref_id = ? AND owner_id = ?", id, u.getId());
            audit.record(u, "RULE_MARKER_ALERT_OFF", "chart_condition_marker", id, m.name, null, Map.of());
            return Map.of("list", list(u, null));
        }
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM chart_alert WHERE owner_id = ? AND NOT (kind = 'condition' AND ref_id = ?)", Integer.class, u.getId(), id);
        if (total != null && total >= 20) throw new IllegalArgumentException("You can have at most 20 alerts. Remove one first.");
        jdbc.update("DELETE FROM chart_alert WHERE kind = 'condition' AND ref_id = ? AND owner_id = ?", id, u.getId());
        jdbc.update("INSERT INTO chart_alert (owner_id, institute_id, kind, ref_id, timeframe, telegram, notify) VALUES (?, ?, 'condition', ?, ?, ?, ?)",
            u.getId(), visibility.instituteOf(u.getId()), id, tf, telegram, notify);
        audit.record(u, "RULE_MARKER_ALERT_ON", "chart_condition_marker", id, m.name, null, Map.of("timeframe", tf, "telegram", telegram, "notify", notify));
        return Map.of("list", list(u, null));
    }

    /** The last 100 alerts of one marker: time, stock, candle, price and what was done. */
    public Map<String, Object> history(User u, long id) {
        Marker m = byId(id).orElseThrow(QswScope::notFound);
        visibility.requireSee(u, m.ownerId, m.instituteId, "none");
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT to_char(s.posted_at AT TIME ZONE 'Asia/Kolkata', 'YYYY-MM-DD HH24:MI') AS time, s.symbol, "
          + "to_char(s.candle_at, 'YYYY-MM-DD HH24:MI') AS candle, s.price, COALESCE(s.status, 'SENT') AS status "
          + "FROM chart_alert_sent s JOIN chart_alert a ON a.id = s.alert_id WHERE a.kind = 'condition' AND a.ref_id = ? ORDER BY s.posted_at DESC LIMIT 100", id);
        return Map.of("marker_id", id, "name", m.name, "items", rows);
    }

    private Marker own(User u, long id) {
        Marker m = byId(id).orElseThrow(QswScope::notFound);
        if (m.ownerId != u.getId()) {
            visibility.requireSee(u, m.ownerId, m.instituteId, m.shared);
            throw new IllegalStateException("You can view this marker read-only. Copy it to change it.");
        }
        return m;
    }

    // ── Checks ───────────────────────────────────────────────────────────────

    private record Source(JsonNode rule, Long strategyId) {}

    /** A saved strategy this login may use (copied in), or its own rule (needs the builder permission). */
    private Source source(User u, Map<String, Object> body, Marker before) {
        Object sid = body == null ? null : body.get("strategy_id");
        if (sid != null && !String.valueOf(sid).isBlank()) {
            long strategyId;
            try { strategyId = Long.parseLong(String.valueOf(sid)); } catch (NumberFormatException e) { throw new IllegalArgumentException("Choose a saved strategy."); }
            RuleStrategyService.Saved s = strategies.usable(u, strategyId);
            return new Source(s.definition(), strategyId);
        }
        if (!permissions.can(u, BUILD)) throw new IllegalArgumentException("Your login may use saved strategies on the chart but not build its own rules.");
        return new Source(engine.rule(body == null ? null : body.get("definition")), null);
    }

    private void check(User u, JsonNode rule, List<String> ignored) {
        RuleEngine.Check c = engine.check(rule, null, limits.of(u), ignored);
        if (!c.errors().isEmpty()) throw new IllegalArgumentException(String.valueOf(c.errors().get(0).get("message")));
    }

    private void requireRoomForActive(User u, RuleLimits.Limits lim, Long except) {
        Integer active = jdbc.queryForObject("SELECT COUNT(*) FROM chart_condition_marker WHERE owner_id = ? AND active AND id <> COALESCE(?, -1)",
            Integer.class, u.getId(), except);
        if (active != null && active >= lim.maxActiveMarkers())
            throw new IllegalArgumentException("At most " + lim.maxActiveMarkers() + " markers can be shown on the chart at once. Switch one off first.");
    }

    static String name(Map<String, Object> body) {
        String name = body == null || body.get("name") == null ? "" : body.get("name").toString().trim();
        if (name.isEmpty() || name.length() > 40) throw new IllegalArgumentException("Give the marker rule a name of 1 to 40 characters.");
        RuleEngine.check(name);
        return name;
    }

    private static List<String> ignored(Map<String, Object> body) {
        Object raw = body == null ? null : body.get("ignored_clauses");
        List<String> out = new ArrayList<>();
        if (raw instanceof List<?> l) for (Object o : l) {
            String s = String.valueOf(o);
            if (!s.matches("[A-Za-z0-9_-]{1,40}")) throw new IllegalArgumentException("A clause to ignore is not known.");
            out.add(s);
        }
        if (out.size() > 40) throw new IllegalArgumentException("Too many clauses to ignore.");
        return out;
    }

    /** Shape, position, colour (#rrggbb), size and label (at most 12 characters; default the rule name). */
    JsonNode style(Object raw, String name) {
        Map<?, ?> s = raw instanceof Map<?, ?> m ? m : raw instanceof JsonNode j ? mapper.convertValue(j, Map.class) : Map.of();
        String shape = pick(s.get("shape"), SHAPES, "arrow_up"), position = pick(s.get("position"), POSITIONS, "below"), size = pick(s.get("size"), SIZES, "medium"), mark = pick(s.get("mark"), MARKS, "start");
        String colour = s.get("colour") == null ? COLOURS.get(0) : s.get("colour").toString().trim().toLowerCase(Locale.ROOT);
        if (!colour.matches("#[0-9a-f]{6}")) throw new IllegalArgumentException("Choose a colour like #3b82f6.");
        String label = s.get("label") == null || s.get("label").toString().isBlank() ? name : s.get("label").toString().trim();
        if (label.length() > MAX_LABEL) {
            if (s.get("label") != null && !s.get("label").toString().isBlank()) throw new IllegalArgumentException("Keep the label to " + MAX_LABEL + " characters.");
            label = label.substring(0, MAX_LABEL);
        }
        RuleEngine.check(label);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("shape", shape);
        out.put("position", position);
        out.put("colour", colour);
        out.put("size", size);
        out.put("label", label);
        out.put("mark", mark);
        return mapper.valueToTree(out);
    }

    private static String pick(Object v, List<String> allowed, String dflt) {
        if (v == null) return dflt;
        String s = v.toString().trim();
        if (!allowed.contains(s)) throw new IllegalArgumentException("Choose one of: " + String.join(", ", allowed) + ".");
        return s;
    }

    private String json(List<String> ids) {
        try { return mapper.writeValueAsString(ids); } catch (IOException e) { throw new IllegalStateException(e); }
    }
}
