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
 * What a user keeps on the Chart: named layouts (chart type, timeframe, scale and indicators) and the
 * drawings on each stock. Every field is checked and the stored JSON is built here; nothing a user
 * sends is stored as it came. Someone else's items are read-only and only within the visibility rules
 * ({@link QswScope}, permission {@code chart_others.view}); a look at them is written to the audit log,
 * and so is every create, change and delete.
 */
@Service
@RequiredArgsConstructor
public class ChartSavedService {

    public static final int MAX_LAYOUTS = 30;
    public static final int MAX_DRAWINGS = 100;
    public static final int MAX_NOTE = 40;
    static final Set<String> TYPES = Set.of("candles", "bar", "line", "area", "heikin");
    static final Set<String> COLOURS = Set.of("#2563eb", "#f59e0b", "#8b5cf6", "#14b8a6", "#ec4899", "#64748b");
    /** Each drawing tool and how many points it is made of. Map.ofEntries, because Map.of stops at ten. */
    static final Map<String, Integer> SHAPES = Map.ofEntries(
        Map.entry("trend", 2), Map.entry("rect", 2), Map.entry("fib", 2),
        Map.entry("hline", 1), Map.entry("vline", 1), Map.entry("text", 1),
        Map.entry("ray", 2), Map.entry("eline", 2), Map.entry("hray", 1),
        Map.entry("arrow", 2), Map.entry("measure", 2), Map.entry("fibext", 2));
    /** Times are seconds; anything outside 1990..2100 is not a chart time. */
    static final long T_MIN = 631152000L, T_MAX = 4102444800L;

    private final JdbcTemplate jdbc;
    private final QswScope scope;
    private final AuditLog audit;
    private final ObjectMapper json;

    // ── Whose items ──────────────────────────────────────────────────────────

    /** The owner to read: this login, or someone this login may see (else "not found"). */
    private long reader(User u, Long owner, String what) {
        long who = owner == null ? u.getId() : owner;
        if (who != u.getId()) {
            Long inst = scope.instituteOf(who);
            if (!scope.maySee(u, who, inst, ChartService.VIEW_OTHERS)) throw QswScope.notFound();
            audit.record(u, "CHART_VIEW_OTHERS_" + what, "chart", null, what.toLowerCase(Locale.ROOT), inst, Map.of("owner_id", who));
        }
        return who;
    }

    // ── Layouts ──────────────────────────────────────────────────────────────

    public Map<String, Object> layouts(User u, Long owner) {
        long who = reader(u, owner, "LAYOUTS");
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT id, name, settings::text AS settings, updated_at FROM chart_layout WHERE owner_id = ? ORDER BY lower(name)", who)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", ((Number) r.get("id")).longValue());
            m.put("name", r.get("name"));
            m.put("settings", read(String.valueOf(r.get("settings"))));
            m.put("updated_at", String.valueOf(r.get("updated_at")));
            items.add(m);
        }
        return Map.of("owner_id", who, "read_only", who != u.getId(), "items", items);
    }

    public Map<String, Object> createLayout(User u, Map<String, Object> body) {
        String name = name(body);
        String settings = write(settings(body == null ? null : body.get("settings")));
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM chart_layout WHERE owner_id = ?", Integer.class, u.getId());
        if (count != null && count >= MAX_LAYOUTS)
            throw new IllegalArgumentException("You can keep at most " + MAX_LAYOUTS + " layouts. Delete one first.");
        Long id;
        try {
            id = jdbc.queryForObject("INSERT INTO chart_layout (owner_id, institute_id, name, settings) VALUES (?, ?, ?, CAST(? AS jsonb)) RETURNING id",
                Long.class, u.getId(), scope.instituteOf(u.getId()), name, settings);
        } catch (DuplicateKeyException e) {
            throw new IllegalArgumentException("You already have a layout called \"" + name + "\". Pick another name or update that one.");
        }
        audit.record(u, "CHART_LAYOUT_CREATE", "chart_layout", id, name, null, Map.of("settings", read(settings)));
        return layouts(u, null);
    }

    public Map<String, Object> updateLayout(User u, long id, Map<String, Object> body) {
        String oldName = ownName(u, id);
        String name = body != null && body.get("name") != null ? name(body) : oldName;
        String settings = write(settings(body == null ? null : body.get("settings")));
        try {
            jdbc.update("UPDATE chart_layout SET name = ?, settings = CAST(? AS jsonb), updated_at = now() WHERE id = ? AND owner_id = ?",
                name, settings, id, u.getId());
        } catch (DuplicateKeyException e) {
            throw new IllegalArgumentException("You already have a layout called \"" + name + "\".");
        }
        audit.record(u, "CHART_LAYOUT_EDIT", "chart_layout", id, name, null, Map.of("settings", read(settings)));
        return layouts(u, null);
    }

    public Map<String, Object> deleteLayout(User u, long id) {
        String name = ownName(u, id);
        jdbc.update("DELETE FROM chart_layout WHERE id = ? AND owner_id = ?", id, u.getId());
        audit.record(u, "CHART_LAYOUT_DELETE", "chart_layout", id, name, null, null);
        return layouts(u, null);
    }

    /** Only the owner changes a layout; anyone else gets "not found". */
    private String ownName(User u, long id) {
        List<String> n = jdbc.queryForList("SELECT name FROM chart_layout WHERE id = ? AND owner_id = ?", String.class, id, u.getId());
        if (n.isEmpty()) throw QswScope.notFound();
        return n.get(0);
    }

    static String name(Map<String, Object> body) {
        Object v = body == null ? null : body.get("name");
        String n = v == null ? "" : v.toString().trim().replaceAll("\\s+", " ");
        if (n.isEmpty()) throw new IllegalArgumentException("Give the layout a name.");
        if (n.length() > 40) throw new IllegalArgumentException("A layout name has at most 40 characters.");
        if (!n.matches("[\\p{L}\\p{N} ._()&+-]+")) throw new IllegalArgumentException("Use letters, numbers, spaces and . _ ( ) & + - in a layout name.");
        ChartWords.check(n);
        return n;
    }

    /** The stored settings, rebuilt from checked fields. Unknown fields are dropped. */
    static Map<String, Object> settings(Object raw) {
        if (!(raw instanceof Map<?, ?> s)) throw new IllegalArgumentException("The layout has no settings.");
        Map<String, Object> out = new LinkedHashMap<>();
        Object sym = s.get("symbol");
        if (sym != null && !sym.toString().isBlank()) {
            String v = sym.toString().trim().toUpperCase(Locale.ROOT);
            if (!v.matches("[A-Z0-9&._-]{1,30}")) throw new IllegalArgumentException("The layout's stock is not a stock symbol.");
            out.put("symbol", v);
        }
        ChartTimeframe tf = ChartTimeframe.of(s.get("tf") == null ? "1D" : s.get("tf").toString());
        out.put("tf", tf.code);
        String type = s.get("type") == null ? "candles" : s.get("type").toString();
        if (!TYPES.contains(type)) throw new IllegalArgumentException("\"" + type + "\" is not a chart type.");
        out.put("type", type);
        out.put("log", Boolean.TRUE.equals(s.get("log")));
        out.put("indicators", indicatorItems(s.get("indicators"), tf.intraday()));
        if (s.get("drawings") != null) out.put("drawings", drawingItems(s.get("drawings")));
        return out;
    }

    /** Colour of a line the user picked: #rrggbb only. */
    static final java.util.regex.Pattern HEX = java.util.regex.Pattern.compile("#[0-9a-f]{6}");

    /**
     * The indicators of a layout: each a key (built-in such as "ema:20", or "my:12" for a saved builder
     * indicator) with its colour, line width (1 to 4) and whether it is hidden. A bare key is accepted.
     */
    static List<Map<String, Object>> indicatorItems(Object raw, boolean intraday) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (raw == null) return out;
        if (!(raw instanceof List<?> l)) throw new IllegalArgumentException("The layout's indicators must be a list.");
        Set<String> seen = new HashSet<>();
        for (Object o : l) {
            Map<?, ?> m = o instanceof Map<?, ?> mm ? mm : Map.of("key", String.valueOf(o));
            String key = String.valueOf(m.get("key")).trim().toLowerCase(Locale.ROOT);
            if (!key.matches("my:[0-9]{1,12}")) key = ChartIndicators.parse(key, intraday).stream().findFirst()
                .orElseThrow(() -> new IllegalArgumentException("An indicator of the layout has no name.")).key();
            if (!seen.add(key)) continue;
            if (out.size() >= ChartIndicators.MAX_INDICATORS)
                throw new IllegalArgumentException("A chart shows at most " + ChartIndicators.MAX_INDICATORS + " indicators.");
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", key);
            Object c = m.get("color");
            if (c != null) {
                String cc = c.toString().toLowerCase(Locale.ROOT);
                if (!HEX.matcher(cc).matches()) throw new IllegalArgumentException("An indicator colour must look like #2563eb.");
                item.put("color", cc);
            }
            int w = m.get("width") instanceof Number n ? n.intValue() : 2;
            if (w < 1 || w > 4) throw new IllegalArgumentException("A line width is 1 to 4.");
            item.put("width", w);
            item.put("hidden", Boolean.TRUE.equals(m.get("hidden")));
            out.add(item);
        }
        return out;
    }

    // ── Drawings ─────────────────────────────────────────────────────────────

    public Map<String, Object> drawings(User u, String symbol, Long owner) {
        String sym = symbol(symbol);
        long who = reader(u, owner, "DRAWINGS");
        List<String> rows = jdbc.queryForList("SELECT items::text FROM chart_drawing WHERE owner_id = ? AND symbol = ?", String.class, who, sym);
        Object items = rows.isEmpty() ? List.of() : read(rows.get(0));
        return Map.of("owner_id", who, "read_only", who != u.getId(), "symbol", sym, "items", items);
    }

    /** Replaces every drawing of this login on the stock; an empty list removes them. */
    public Map<String, Object> saveDrawings(User u, String symbol, Object body) {
        String sym = symbol(symbol);
        Object raw = body instanceof Map<?, ?> m ? m.get("items") : body;
        List<Map<String, Object>> items = drawingItems(raw);
        int before = jdbc.queryForList("SELECT items::text FROM chart_drawing WHERE owner_id = ? AND symbol = ?", String.class, u.getId(), sym)
            .stream().findFirst().map(t -> ((List<?>) read(t)).size()).orElse(0);
        if (items.isEmpty()) jdbc.update("DELETE FROM chart_drawing WHERE owner_id = ? AND symbol = ?", u.getId(), sym);
        else jdbc.update("INSERT INTO chart_drawing (owner_id, institute_id, symbol, items) VALUES (?, ?, ?, CAST(? AS jsonb)) "
                + "ON CONFLICT (owner_id, symbol) DO UPDATE SET items = EXCLUDED.items, updated_at = now()",
            u.getId(), scope.instituteOf(u.getId()), sym, write(items));
        String action = items.isEmpty() ? "CHART_DRAWINGS_DELETE" : before == 0 ? "CHART_DRAWINGS_CREATE" : "CHART_DRAWINGS_EDIT";
        audit.record(u, action, "chart_drawing", null, sym, null, Map.of("count_before", before, "count_after", items.size()));
        return Map.of("owner_id", u.getId(), "read_only", false, "symbol", sym, "items", items);
    }

    static String symbol(String s) {
        String v = s == null ? "" : s.trim().toUpperCase(Locale.ROOT);
        if (!v.matches("[A-Z0-9&._-]{1,30}")) throw new IllegalArgumentException("Pick a stock first.");
        return v;
    }

    /** Checked drawings: shape, its points, colour and (for a note) the text. */
    static List<Map<String, Object>> drawingItems(Object raw) {
        if (raw == null) return List.of();
        if (!(raw instanceof List<?> list)) throw new IllegalArgumentException("Drawings must be a list.");
        if (list.size() > MAX_DRAWINGS) throw new IllegalArgumentException("A chart holds at most " + MAX_DRAWINGS + " drawings. Remove some first.");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> d)) throw new IllegalArgumentException("A drawing could not be read.");
            String type = String.valueOf(d.get("type"));
            Integer pts = SHAPES.get(type);
            if (pts == null) throw new IllegalArgumentException("\"" + type + "\" is not a drawing tool.");
            if (!(d.get("points") instanceof List<?> pl) || pl.size() != pts)
                throw new IllegalArgumentException("A " + type + " drawing needs " + pts + " point" + (pts == 1 ? "" : "s") + ".");
            List<Map<String, Object>> points = new ArrayList<>();
            for (Object po : pl) {
                if (!(po instanceof Map<?, ?> p) || !(p.get("t") instanceof Number t) || !(p.get("p") instanceof Number pr))
                    throw new IllegalArgumentException("A drawing point could not be read.");
                long tt = t.longValue();
                double pp = pr.doubleValue();
                if (tt < T_MIN || tt > T_MAX) throw new IllegalArgumentException("A drawing point has a time outside the chart.");
                if (!(pp > 0 && pp < 1e8)) throw new IllegalArgumentException("A drawing point has a price outside the chart.");
                points.add(Map.of("t", tt, "p", Math.round(pp * 10000) / 10000.0));
            }
            String colour = d.get("color") == null ? "#2563eb" : d.get("color").toString().toLowerCase(Locale.ROOT);
            if (!COLOURS.contains(colour)) throw new IllegalArgumentException("Pick a colour from the list.");
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", type);
            m.put("points", points);
            m.put("color", colour);
            if (Boolean.TRUE.equals(d.get("locked"))) m.put("locked", true);
            if ("text".equals(type)) {
                String text = d.get("text") == null ? "" : d.get("text").toString().trim();
                if (text.isEmpty()) throw new IllegalArgumentException("Write the note's text.");
                if (text.length() > MAX_NOTE) throw new IllegalArgumentException("A note has at most " + MAX_NOTE + " characters.");
                if (text.chars().anyMatch(ch -> ch < 32)) throw new IllegalArgumentException("A note is one line of text.");
                ChartWords.check(text);
                m.put("text", text);
            }
            out.add(m);
        }
        return out;
    }

    // ── JSON ─────────────────────────────────────────────────────────────────

    private Object read(String text) {
        try { return json.readValue(text, new TypeReference<Object>() {}); }
        catch (Exception e) { throw new IllegalStateException("A saved chart item could not be read."); }
    }

    private String write(Object value) {
        try { return json.writeValueAsString(value); }
        catch (Exception e) { throw new IllegalStateException("The chart item could not be saved."); }
    }
}
