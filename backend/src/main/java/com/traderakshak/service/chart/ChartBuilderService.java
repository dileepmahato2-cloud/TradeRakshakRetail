package com.traderakshak.service.chart;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.entity.User;
import com.traderakshak.service.AuditLog;
import com.traderakshak.service.qsw.QswScope;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * Saved builder indicators ("My indicators"): create, change, delete, share with the owner's
 * institute, and the visibility rules. Every definition is checked by {@link ChartBuilder#check} and
 * stored as rebuilt there. Create, change, delete and share go to the audit log, and so does a look at
 * someone else's.
 */
@Service
@RequiredArgsConstructor
public class ChartBuilderService {

    public static final int MAX_SAVED = 50;

    private final JdbcTemplate jdbc;
    private final QswScope scope;
    private final AuditLog audit;
    private final ObjectMapper json;

    /** One saved indicator as stored. */
    public record Saved(long id, long ownerId, Long instituteId, String name, boolean shared, Map<String, Object> definition) {}

    // ── Reading ──────────────────────────────────────────────────────────────

    /**
     * This login's indicators and the ones shared with its institute; with {@code owner}, someone else's
     * (read-only, within the visibility rules).
     */
    public Map<String, Object> list(User u, Long owner) {
        List<Map<String, Object>> items = new ArrayList<>();
        if (owner != null && owner != u.getId()) {
            Long inst = scope.instituteOf(owner);
            if (!scope.maySee(u, owner, inst, ChartService.VIEW_OTHERS)) throw QswScope.notFound();
            audit.record(u, "CHART_VIEW_OTHERS_INDICATORS", "chart", null, "indicators", inst, Map.of("owner_id", owner));
            for (Saved s : query("WHERE c.owner_id = ?", owner)) items.add(view(u, s));
            return Map.of("owner_id", owner, "read_only", true, "items", items);
        }
        Long inst = scope.instituteOf(u.getId());
        for (Saved s : query("WHERE c.owner_id = ?", u.getId())) items.add(view(u, s));
        if (inst != null)
            for (Saved s : query("WHERE c.shared AND c.institute_id = ? AND c.owner_id <> ?", inst, u.getId())) items.add(view(u, s));
        return Map.of("owner_id", u.getId(), "read_only", false, "items", items);
    }

    /** A saved indicator this login may use on its chart: its own, one shared with its institute, or one it may see. */
    public Saved usable(User u, long id) {
        Saved s = query("WHERE c.id = ?", id).stream().findFirst().orElseThrow(QswScope::notFound);
        if (s.ownerId == u.getId()) return s;
        Long mine = scope.instituteOf(u.getId());
        if (s.shared && mine != null && mine.equals(s.instituteId)) return s;
        if (scope.maySee(u, s.ownerId, s.instituteId, ChartService.VIEW_OTHERS)) return s;
        throw QswScope.notFound();
    }

    private Map<String, Object> view(User u, Saved s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", s.id);
        m.put("key", "my:" + s.id);
        m.put("name", s.name);
        m.put("shared", s.shared);
        m.put("mine", s.ownerId == u.getId());
        m.put("owner_name", s.ownerId == u.getId() ? null : ownerName(s.ownerId));
        m.put("definition", s.definition);
        return m;
    }

    private String ownerName(long id) {
        return jdbc.queryForList("SELECT name FROM users WHERE id = ?", String.class, id).stream().findFirst().orElse(null);
    }

    private List<Saved> query(String where, Object... args) {
        return jdbc.query("SELECT c.id, c.owner_id, c.institute_id, c.name, c.shared, c.definition::text AS def FROM chart_custom_indicator c "
                + where + " ORDER BY lower(c.name)",
            (r, i) -> new Saved(r.getLong("id"), r.getLong("owner_id"), (Long) r.getObject("institute_id"), r.getString("name"),
                r.getBoolean("shared"), read(r.getString("def"))), args);
    }

    // ── Changing ─────────────────────────────────────────────────────────────

    public Map<String, Object> create(User u, Map<String, Object> body) {
        String name = name(body);
        ChartBuilder.Checked c = checked(body);
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM chart_custom_indicator WHERE owner_id = ?", Integer.class, u.getId());
        if (count != null && count >= MAX_SAVED) throw new IllegalArgumentException("You can keep at most " + MAX_SAVED + " indicators. Delete one first.");
        Long id;
        try {
            id = jdbc.queryForObject("INSERT INTO chart_custom_indicator (owner_id, institute_id, name, definition) VALUES (?, ?, ?, CAST(? AS jsonb)) RETURNING id",
                Long.class, u.getId(), scope.instituteOf(u.getId()), name, write(c.definition()));
        } catch (DuplicateKeyException e) {
            throw new IllegalArgumentException("You already have an indicator called \"" + name + "\". Pick another name.");
        }
        audit.record(u, "CHART_INDICATOR_CREATE", "chart_custom_indicator", id, name, null, Map.of("steps", ((List<?>) c.definition().get("steps")).size()));
        return Map.of("id", id, "list", list(u, null));
    }

    public Map<String, Object> update(User u, long id, Map<String, Object> body) {
        Saved s = own(u, id);
        String name = body != null && body.get("name") != null ? name(body) : s.name;
        ChartBuilder.Checked c = checked(body);
        try {
            jdbc.update("UPDATE chart_custom_indicator SET name = ?, definition = CAST(? AS jsonb), updated_at = now() WHERE id = ? AND owner_id = ?",
                name, write(c.definition()), id, u.getId());
        } catch (DuplicateKeyException e) {
            throw new IllegalArgumentException("You already have an indicator called \"" + name + "\".");
        }
        audit.record(u, "CHART_INDICATOR_EDIT", "chart_custom_indicator", id, name, null, Map.of("steps", ((List<?>) c.definition().get("steps")).size()));
        return Map.of("id", id, "list", list(u, null));
    }

    public Map<String, Object> delete(User u, long id) {
        Saved s = own(u, id);
        jdbc.update("DELETE FROM chart_custom_indicator WHERE id = ? AND owner_id = ?", id, u.getId());
        audit.record(u, "CHART_INDICATOR_DELETE", "chart_custom_indicator", id, s.name, null, null);
        return Map.of("list", list(u, null));
    }

    /** Shares with (or takes back from) everyone in the owner's institute. Retail logins have no institute. */
    public Map<String, Object> share(User u, long id, boolean shared) {
        Saved s = own(u, id);
        if (shared && scope.instituteOf(u.getId()) == null)
            throw new IllegalArgumentException("Sharing is with your institute, and your account has none.");
        jdbc.update("UPDATE chart_custom_indicator SET shared = ?, institute_id = ?, updated_at = now() WHERE id = ? AND owner_id = ?",
            shared, scope.instituteOf(u.getId()), id, u.getId());
        audit.record(u, shared ? "CHART_INDICATOR_SHARE" : "CHART_INDICATOR_UNSHARE", "chart_custom_indicator", id, s.name, null, Map.of("with", "institute"));
        return Map.of("list", list(u, null));
    }

    private Saved own(User u, long id) {
        return query("WHERE c.id = ? AND c.owner_id = ?", id, u.getId()).stream().findFirst().orElseThrow(QswScope::notFound);
    }

    private static ChartBuilder.Checked checked(Map<String, Object> body) {
        ChartBuilder.Checked c = ChartBuilder.check(body == null ? null : body.get("definition"));
        if (!c.ok()) throw new IllegalArgumentException(c.firstError());
        return c;
    }

    static String name(Map<String, Object> body) {
        Object v = body == null ? null : body.get("name");
        String n = v == null ? "" : v.toString().trim().replaceAll("\\s+", " ");
        if (n.isEmpty()) throw new IllegalArgumentException("Give the indicator a name.");
        if (n.length() > 40) throw new IllegalArgumentException("An indicator name has at most 40 characters.");
        if (!n.matches("[\\p{L}\\p{N} ._()%&+-]+")) throw new IllegalArgumentException("Use letters, numbers, spaces and . _ ( ) % & + - in the name.");
        ChartWords.check(n);
        return n;
    }

    // ── JSON ─────────────────────────────────────────────────────────────────

    private Map<String, Object> read(String text) {
        try { return json.readValue(text, new TypeReference<Map<String, Object>>() {}); }
        catch (Exception e) { throw new IllegalStateException("A saved indicator could not be read."); }
    }

    private String write(Object value) {
        try { return json.writeValueAsString(value); }
        catch (Exception e) { throw new IllegalStateException("The indicator could not be saved."); }
    }
}
