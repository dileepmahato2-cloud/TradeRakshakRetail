package com.traderakshak.service.rules;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.entity.User;
import com.traderakshak.security.AccessGuard;
import com.traderakshak.security.PermissionService;
import com.traderakshak.service.AuditLog;
import com.traderakshak.service.qsw.QswScope;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.*;

/**
 * Saved strategies ("My scans"): one rule that runs as a scan over many stocks, as condition markers on
 * one chart, and as an alert. Shared strategies are read-only to the people they are shared with.
 * Create, change, share and delete go to the audit log, and so does opening someone else's list.
 */
@Service
@RequiredArgsConstructor
public class RuleStrategyService {

    public static final String SAVE = "rule_strategy.edit", SHARE = "rule_share.assign";

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final RuleEngine engine;
    private final RuleLimits limits;
    private final RuleVisibility visibility;
    private final PermissionService permissions;
    private final AuditLog audit;

    public record Saved(long id, long ownerId, Long instituteId, String name, String description, String shared, JsonNode definition, String updatedAt,
                        boolean isProtected) {}

    /**
     * Whether this login may read the CLAUSES of a scan, as opposed to running it (V135).
     *
     * <p>A protected scan carries the platform's own logic. Its holder may run it and read every
     * result; the clauses are the one thing withheld, and only from people who are neither its
     * owner nor a Super Admin. The decision is made here, on the server, for every reply - the
     * screen is told that the clauses are withheld, never trusted to hide them.
     */
    public static boolean mayReadDefinition(User u, Saved s) {
        if (!s.isProtected()) return true;
        return u != null && (s.ownerId() == u.getId() || u.isSuperAdmin());
    }

    // ── Reading ──────────────────────────────────────────────────────────────

    /**
     * Without {@code owner}: this login's own ("mine") and those shared with it ("shared").
     * With {@code owner}: that person's, if this login may see others' records (read-only, audited).
     */
    public Map<String, Object> list(User u, Long owner) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (owner != null && owner != u.getId()) {
            Long inst = visibility.instituteOf(owner);
            if (!visibility.maySee(u, owner, inst, "none")) throw QswScope.notFound();
            audit.record(u, "RULE_VIEW_OTHERS_STRATEGIES", "rule_strategy", null, "strategies", inst, Map.of("owner_id", owner));
            out.put("owner_id", owner);
            out.put("mine", query("WHERE t.owner_id = ?", owner).stream().map(s -> view(u, s)).toList());
            out.put("shared", List.of());
        } else {
            out.put("owner_id", u.getId());
            out.put("mine", query("WHERE t.owner_id = ?", u.getId()).stream().map(s -> view(u, s)).toList());
            QswScope.Where w = visibility.sharedWithMe(u);
            out.put("shared", query("WHERE " + w.sql(), w.args().toArray()).stream().map(s -> view(u, s)).toList());
        }
        out.put("can_save", permissions.can(u, SAVE));
        out.put("can_share", permissions.can(u, SHARE));
        out.put("limits", limits.of(u).toMap());
        return out;
    }

    /** A strategy this login may use: its own, one shared with it, or one in its scope. */
    public Saved usable(User u, long id) {
        Saved s = byId(id).orElseThrow(QswScope::notFound);
        visibility.requireSee(u, s.ownerId, s.instituteId, s.shared);
        if (s.ownerId != u.getId()) audit.record(u, "RULE_VIEW_OTHERS_STRATEGY", "rule_strategy", id, s.name, s.instituteId, Map.of("owner_id", s.ownerId));
        return s;
    }

    Optional<Saved> byId(long id) { return query("WHERE t.id = ?", id).stream().findFirst(); }

    private Map<String, Object> view(User u, Saved s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", s.id);
        m.put("owner_id", s.ownerId);
        if (s.ownerId != u.getId()) m.put("owner_name", visibility.ownerName(s.ownerId));
        m.put("name", s.name);
        m.put("description", s.description);
        m.put("shared", s.shared);
        // Protected logic never leaves the server. The reply says so plainly, so the screen can
        // explain why the filters are not drawn instead of looking broken or empty.
        boolean mayRead = mayReadDefinition(u, s);
        m.put("protected", s.isProtected);
        if (mayRead) m.put("definition", s.definition);
        else m.put("definition_withheld", "The filters of this scan belong to the platform. You can run it and see every result, but not read what it asks.");
        m.put("updated_at", s.updatedAt);
        m.put("read_only", s.ownerId != u.getId() && !mayEdit(u, s));
        if (!"none".equals(s.shared)) {
            m.put("likes", jdbc.queryForObject("SELECT COUNT(*) FROM rule_strategy_like WHERE strategy_id = ?", Integer.class, s.id));
            m.put("liked", Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM rule_strategy_like WHERE strategy_id = ? AND user_id = ?)", Boolean.class, s.id, u.getId())));
        }
        return m;
    }

    private boolean mayEdit(User u, Saved s) {
        try { visibility.requireEdit(u, s.ownerId, s.instituteId, s.shared); return true; }
        catch (RuntimeException e) { return false; }
    }

    private List<Saved> query(String where, Object... args) {
        return jdbc.query("SELECT t.id, t.owner_id, t.institute_id, t.name, t.description, t.shared, t.definition::text AS def, "
                + "COALESCE(t.is_protected, FALSE) AS prot, "
                + "to_char(t.updated_at AT TIME ZONE 'Asia/Kolkata', 'YYYY-MM-DD HH24:MI') AS upd FROM rule_strategy t " + where + " ORDER BY lower(t.name), t.id",
            (r, i) -> new Saved(r.getLong("id"), r.getLong("owner_id"), (Long) r.getObject("institute_id"), r.getString("name"),
                r.getString("description"), r.getString("shared"), read(r.getString("def")), r.getString("upd"),
                r.getBoolean("prot")), args);
    }

    private JsonNode read(String json) {
        try { return mapper.readTree(json); } catch (IOException e) { throw new IllegalStateException("A saved strategy could not be read."); }
    }

    // ── Changing ─────────────────────────────────────────────────────────────

    public Map<String, Object> create(User u, Map<String, Object> body) {
        if (!permissions.can(u, SAVE)) throw QswScope.notFound();
        String name = name(body), description = description(body);
        JsonNode rule = checked(u, body);
        RuleLimits.Limits lim = limits.of(u);
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM rule_strategy WHERE owner_id = ?", Integer.class, u.getId());
        if (n != null && n >= lim.maxRules()) throw new IllegalArgumentException("You can save at most " + lim.maxRules() + " strategies. Delete one first.");
        Long id;
        try {
            id = jdbc.queryForObject("INSERT INTO rule_strategy (owner_id, institute_id, name, description, definition) VALUES (?, ?, ?, ?, CAST(? AS jsonb)) RETURNING id",
                Long.class, u.getId(), visibility.instituteOf(u.getId()), name, description, rule.toString());
        } catch (DuplicateKeyException e) {
            throw new IllegalArgumentException("You already have a strategy called \"" + name + "\".");
        }
        audit.record(u, "RULE_STRATEGY_CREATE", "rule_strategy", id, name, null, Map.of("clauses", RuleEngine.clauseCount(rule)));
        return Map.of("id", id, "list", list(u, null));
    }

    public Map<String, Object> update(User u, long id, Map<String, Object> body) {
        Saved s = byId(id).orElseThrow(QswScope::notFound);
        visibility.requireEdit(u, s.ownerId, s.instituteId, s.shared);
        String name = name(body), description = description(body);
        JsonNode rule = checked(u, body);
        try {
            jdbc.update("UPDATE rule_strategy SET name = ?, description = ?, definition = CAST(? AS jsonb), updated_at = now() WHERE id = ?",
                name, description, rule.toString(), id);
        } catch (DuplicateKeyException e) {
            throw new IllegalArgumentException("There is already a strategy called \"" + name + "\".");
        }
        audit.record(u, "RULE_STRATEGY_UPDATE", "rule_strategy", id, name, s.instituteId, Map.of("owner_id", s.ownerId, "was", s.name));
        return Map.of("id", id, "list", list(u, null));
    }

    public Map<String, Object> delete(User u, long id) {
        Saved s = byId(id).orElseThrow(QswScope::notFound);
        visibility.requireEdit(u, s.ownerId, s.instituteId, s.shared);
        // Alerts that run this scan (the owner's, and others' on a shared copy) go with it.
        int alerts = jdbc.update("DELETE FROM chart_alert WHERE kind = 'scan' AND ref_id = ?", id);
        jdbc.update("DELETE FROM rule_strategy WHERE id = ?", id);
        audit.record(u, "RULE_STRATEGY_DELETE", "rule_strategy", id, s.name, s.instituteId, Map.of("owner_id", s.ownerId, "alerts_removed", alerts));
        return Map.of("list", list(u, null));
    }

    public Map<String, Object> share(User u, long id, Map<String, Object> body) {
        if (!permissions.can(u, SHARE)) throw QswScope.notFound();
        Saved s = byId(id).orElseThrow(QswScope::notFound);
        if (s.ownerId != u.getId()) throw QswScope.notFound();          // only the owner shares their own
        String shared = body == null || body.get("shared") == null ? "none" : body.get("shared").toString();
        visibility.checkShare(u, shared, s.instituteId);
        jdbc.update("UPDATE rule_strategy SET shared = ?, updated_at = now() WHERE id = ?", shared, id);
        audit.record(u, "RULE_STRATEGY_SHARE", "rule_strategy", id, s.name, s.instituteId, Map.of("shared", shared, "was", s.shared));
        return Map.of("list", list(u, null));
    }

    /**
     * A heart on a shared scan, from someone who may see it (not its owner). {@code on = false} takes it back.
     * Answers the scan's count and whether this login has given one.
     */
    public Map<String, Object> like(User u, long id, boolean on) {
        Saved s = byId(id).orElseThrow(QswScope::notFound);
        visibility.requireSee(u, s.ownerId, s.instituteId, s.shared);
        if ("none".equals(s.shared)) throw new IllegalArgumentException("Only a shared scan can get hearts.");
        if (s.ownerId == u.getId()) throw new IllegalArgumentException("Hearts come from the people a scan is shared with, not its owner.");
        int changed = on
            ? jdbc.update("INSERT INTO rule_strategy_like (strategy_id, user_id) VALUES (?, ?) ON CONFLICT DO NOTHING", id, u.getId())
            : jdbc.update("DELETE FROM rule_strategy_like WHERE strategy_id = ? AND user_id = ?", id, u.getId());
        if (changed > 0) audit.record(u, on ? "RULE_STRATEGY_LIKE" : "RULE_STRATEGY_UNLIKE", "rule_strategy", id, s.name, s.instituteId, Map.of("owner_id", s.ownerId));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("likes", jdbc.queryForObject("SELECT COUNT(*) FROM rule_strategy_like WHERE strategy_id = ?", Integer.class, id));
        out.put("liked", on);
        return out;
    }

    /** Clone: a copy of a scan this login may see, owned by this login and private. The original is unchanged. */
    /**
     * Mark a scan's filters as the platform's own, or stop doing so (V135). Super Admin only.
     *
     * <p>Protecting a scan does not change what it finds. It changes who may read what it asks:
     * after this, everyone it is shared with can still run it and see every result.
     */
    public Map<String, Object> setProtected(User u, long id, boolean on) {
        if (u == null || !u.isSuperAdmin()) throw AccessGuard.denied();
        Saved s = byId(id).orElseThrow(QswScope::notFound);
        int n = jdbc.update("UPDATE rule_strategy SET is_protected = ?, updated_at = now() WHERE id = ?", on, id);
        if (n == 0) throw QswScope.notFound();
        audit.record(u, on ? "RULE_STRATEGY_PROTECTED" : "RULE_STRATEGY_UNPROTECTED", "rule_strategy", id, s.name(), null,
            Map.of("id", id, "protected", on, "owner_id", s.ownerId()));
        return Map.of("id", id, "protected", on, "list", list(u, null));
    }

    public Map<String, Object> copy(User u, long id) {
        if (!permissions.can(u, SAVE)) throw QswScope.notFound();
        Saved s = byId(id).orElseThrow(QswScope::notFound);
        visibility.requireSee(u, s.ownerId, s.instituteId, s.shared);
        // A clone writes the definition into a scan this login owns and may then read, so cloning
        // protected logic would hand over the one thing being withheld. Refused, not silently
        // emptied: an empty copy would look like a bug.
        if (!mayReadDefinition(u, s))
            throw new IllegalArgumentException("This scan's filters belong to the platform, so it cannot be copied. You can still run it.");
        RuleLimits.Limits lim = limits.of(u);
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM rule_strategy WHERE owner_id = ?", Integer.class, u.getId());
        if (n != null && n >= lim.maxRules()) throw new IllegalArgumentException("You can save at most " + lim.maxRules() + " strategies. Delete one first.");
        RuleEngine.Check c = engine.check(s.definition, null, lim, List.of());
        if (!c.errors().isEmpty()) throw new IllegalArgumentException("This scan has more than your role allows: " + c.errors().get(0).get("message"));
        Set<String> taken = new HashSet<>(jdbc.queryForList("SELECT lower(name) FROM rule_strategy WHERE owner_id = ?", String.class, u.getId()));
        String name = copyName(s.name, taken);
        Long newId = jdbc.queryForObject("INSERT INTO rule_strategy (owner_id, institute_id, name, description, definition) VALUES (?, ?, ?, ?, CAST(? AS jsonb)) RETURNING id",
            Long.class, u.getId(), visibility.instituteOf(u.getId()), name, s.description == null ? "" : s.description, s.definition.toString());
        audit.record(u, "RULE_STRATEGY_CLONE", "rule_strategy", newId, name, null, Map.of("from_id", id, "from_owner_id", s.ownerId));
        return Map.of("id", newId, "name", name, "list", list(u, null));
    }

    /** "Name (copy)", then "Name (copy 2)" …, kept within 60 characters and not one of {@code taken} (lower case). */
    static String copyName(String name, Set<String> taken) {
        for (int i = 1; i < 1000; i++) {
            String tag = i == 1 ? " (copy)" : " (copy " + i + ")";
            String base = name.length() + tag.length() > 60 ? name.substring(0, 60 - tag.length()).trim() : name;
            String c = base + tag;
            if (!taken.contains(c.toLowerCase(Locale.ROOT))) return c;
        }
        throw new IllegalArgumentException("Rename some of your copies first.");
    }

    private JsonNode checked(User u, Map<String, Object> body) {
        JsonNode rule = engine.rule(body == null ? null : body.get("definition"));
        RuleEngine.Check c = engine.check(rule, null, limits.of(u), List.of());
        if (!c.errors().isEmpty()) throw new IllegalArgumentException(String.valueOf(c.errors().get(0).get("message")));
        return rule;
    }

    static String name(Map<String, Object> body) {
        String name = body == null || body.get("name") == null ? "" : body.get("name").toString().trim();
        if (name.isEmpty() || name.length() > 60) throw new IllegalArgumentException("Give the strategy a name of 1 to 60 characters.");
        RuleEngine.check(name);
        return name;
    }

    static String description(Map<String, Object> body) {
        String d = body == null || body.get("description") == null ? "" : body.get("description").toString().trim();
        if (d.length() > 300) throw new IllegalArgumentException("Keep the description to 300 characters.");
        RuleEngine.check(d);
        return d;
    }
}
