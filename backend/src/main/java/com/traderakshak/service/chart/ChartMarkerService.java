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
 * Marker rules (Chart, phase 4): the user's own conditions and how their marks look, and where they
 * were true on a stock's candles. Rules are private to their owner; others in the visibility rules
 * may look at them read-only (audited). Create, change and delete are audited.
 */
@Service
@RequiredArgsConstructor
public class ChartMarkerService {

    public static final int MAX_RULES = 30, MAX_ON_CHART = 10;

    private final JdbcTemplate jdbc;
    private final QswScope scope;
    private final AuditLog audit;
    private final ObjectMapper json;
    private final ChartService chart;

    /** One marker rule as stored. */
    public record Rule(long id, long ownerId, Long instituteId, String name, Map<String, Object> definition, String step, Map<String, Object> style) {}

    // ── Reading ──────────────────────────────────────────────────────────────

    public Map<String, Object> list(User u, Long owner) {
        List<Map<String, Object>> items = new ArrayList<>();
        if (owner != null && owner != u.getId()) {
            Long inst = scope.instituteOf(owner);
            if (!scope.maySee(u, owner, inst, ChartService.VIEW_OTHERS)) throw QswScope.notFound();
            audit.record(u, "CHART_VIEW_OTHERS_MARKERS", "chart", null, "marker rules", inst, Map.of("owner_id", owner));
            for (Rule r : query("WHERE m.owner_id = ?", owner)) items.add(view(r));
            return Map.of("owner_id", owner, "read_only", true, "items", items);
        }
        for (Rule r : query("WHERE m.owner_id = ?", u.getId())) items.add(view(r));
        return Map.of("owner_id", u.getId(), "read_only", false, "items", items);
    }

    /** A rule this login may run: its own, or one it may see. */
    public Rule usable(User u, long id) {
        Rule r = query("WHERE m.id = ?", id).stream().findFirst().orElseThrow(QswScope::notFound);
        if (r.ownerId == u.getId() || scope.maySee(u, r.ownerId, r.instituteId, ChartService.VIEW_OTHERS)) return r;
        throw QswScope.notFound();
    }

    /** A rule by id for the alert job, with no login check (the alert belongs to the rule's owner). */
    Optional<Rule> byId(long id) { return query("WHERE m.id = ?", id).stream().findFirst(); }

    private Map<String, Object> view(Rule r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.id);
        m.put("name", r.name);
        m.put("step", r.step);
        m.put("style", r.style);
        m.put("definition", r.definition);
        m.put("conditions", ChartMarkers.conditionSteps(r.definition));
        return m;
    }

    private List<Rule> query(String where, Object... args) {
        return jdbc.query("SELECT m.id, m.owner_id, m.institute_id, m.name, m.definition::text AS def, m.step, m.style::text AS style FROM chart_marker_rule m "
                + where + " ORDER BY lower(m.name)",
            (rs, i) -> new Rule(rs.getLong("id"), rs.getLong("owner_id"), (Long) rs.getObject("institute_id"), rs.getString("name"),
                read(rs.getString("def")), rs.getString("step"), read(rs.getString("style"))), args);
    }

    /**
     * Where each rule was true on the bars the screen holds (the same bars and cut-off as /bars), and
     * the condition on the last closed candle for the info table. Closed candles only.
     */
    public Map<String, Object> run(User u, String symbol, String tf, String before, Integer count, String ids) {
        List<Rule> rules = new ArrayList<>();
        for (String tok : (ids == null ? "" : ids).split(",")) {
            String k = tok.trim();
            if (k.isEmpty()) continue;
            if (!k.matches("[0-9]{1,12}")) throw new IllegalArgumentException("Unknown marker rule \"" + k + "\".");
            long id = Long.parseLong(k);
            if (rules.stream().noneMatch(r -> r.id == id)) rules.add(usable(u, id));
        }
        if (rules.size() > MAX_ON_CHART) throw new IllegalArgumentException("A chart shows at most " + MAX_ON_CHART + " marker rules.");
        int warm = rules.stream().mapToInt(r -> ChartBuilder.warmUp(r.definition)).max().orElse(0);
        ChartService.Loaded l = chart.load(u, symbol, tf, before, count, warm);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Rule r : rules) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.id);
            m.put("name", r.name);
            m.put("style", r.style);
            m.putAll(ChartMarkers.compute(r.definition, r.step, l.bars(), l.from(), l.lastPartial()));
            out.add(m);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("symbol", l.symbol().symbol());
        m.put("timeframe", l.tf().code);
        m.put("rules", out);
        return m;
    }

    // ── Changing ─────────────────────────────────────────────────────────────

    public Map<String, Object> create(User u, Map<String, Object> body) {
        String name = name(body);
        ChartBuilder.Checked c = checked(body);
        String step = ChartMarkers.conditionStep(c.definition(), body.get("step"));
        ChartMarkers.Style st = ChartMarkers.style(style(body));
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM chart_marker_rule WHERE owner_id = ?", Integer.class, u.getId());
        if (count != null && count >= MAX_RULES) throw new IllegalArgumentException("You can keep at most " + MAX_RULES + " marker rules. Delete one first.");
        Long id;
        try {
            id = jdbc.queryForObject("INSERT INTO chart_marker_rule (owner_id, institute_id, name, definition, step, style) "
                + "VALUES (?, ?, ?, CAST(? AS jsonb), ?, CAST(? AS jsonb)) RETURNING id",
                Long.class, u.getId(), scope.instituteOf(u.getId()), name, write(c.definition()), step, write(st.toMap()));
        } catch (DuplicateKeyException e) {
            throw new IllegalArgumentException("You already have a marker rule called \"" + name + "\". Pick another name.");
        }
        audit.record(u, "CHART_MARKER_CREATE", "chart_marker_rule", id, name, null, Map.of("shape", st.shape()));
        return Map.of("id", id, "list", list(u, null));
    }

    public Map<String, Object> update(User u, long id, Map<String, Object> body) {
        Rule r = own(u, id);
        String name = body != null && body.get("name") != null ? name(body) : r.name;
        ChartBuilder.Checked c = body != null && body.get("definition") != null ? checked(body) : ChartBuilder.check(r.definition);
        String step = ChartMarkers.conditionStep(c.definition(), body != null && body.get("step") != null ? body.get("step") : r.step);
        ChartMarkers.Style st = ChartMarkers.style(body != null && body.get("style") != null ? style(body) : r.style);
        try {
            jdbc.update("UPDATE chart_marker_rule SET name = ?, definition = CAST(? AS jsonb), step = ?, style = CAST(? AS jsonb), updated_at = now() "
                + "WHERE id = ? AND owner_id = ?", name, write(c.definition()), step, write(st.toMap()), id, u.getId());
        } catch (DuplicateKeyException e) {
            throw new IllegalArgumentException("You already have a marker rule called \"" + name + "\".");
        }
        audit.record(u, "CHART_MARKER_EDIT", "chart_marker_rule", id, name, null, Map.of("shape", st.shape()));
        return Map.of("id", id, "list", list(u, null));
    }

    public Map<String, Object> delete(User u, long id) {
        Rule r = own(u, id);
        jdbc.update("DELETE FROM chart_marker_rule WHERE id = ? AND owner_id = ?", id, u.getId());
        audit.record(u, "CHART_MARKER_DELETE", "chart_marker_rule", id, r.name, null, null);
        return Map.of("list", list(u, null));
    }

    private Rule own(User u, long id) {
        return query("WHERE m.id = ? AND m.owner_id = ?", id, u.getId()).stream().findFirst().orElseThrow(QswScope::notFound);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> style(Map<String, Object> body) {
        Object s = body == null ? null : body.get("style");
        if (s != null && !(s instanceof Map)) throw new IllegalArgumentException("The marker's look could not be read.");
        return s == null ? Map.of() : (Map<String, Object>) s;
    }

    private static ChartBuilder.Checked checked(Map<String, Object> body) {
        ChartBuilder.Checked c = ChartBuilder.check(body == null ? null : body.get("definition"));
        if (!c.ok()) throw new IllegalArgumentException(c.firstError());
        return c;
    }

    static String name(Map<String, Object> body) {
        Object v = body == null ? null : body.get("name");
        String n = v == null ? "" : v.toString().trim().replaceAll("\\s+", " ");
        if (n.isEmpty()) throw new IllegalArgumentException("Give the marker rule a name.");
        if (n.length() > 40) throw new IllegalArgumentException("A rule name has at most 40 characters.");
        if (!n.matches("[\\p{L}\\p{N} ._()%&+-]+")) throw new IllegalArgumentException("Use letters, numbers, spaces and . _ ( ) % & + - in the name.");
        ChartWords.check(n);
        return n;
    }

    private Map<String, Object> read(String text) {
        try { return json.readValue(text, new TypeReference<Map<String, Object>>() {}); }
        catch (Exception e) { throw new IllegalStateException("A saved marker rule could not be read."); }
    }

    private String write(Object value) {
        try { return json.writeValueAsString(value); }
        catch (Exception e) { throw new IllegalStateException("The marker rule could not be saved."); }
    }
}
