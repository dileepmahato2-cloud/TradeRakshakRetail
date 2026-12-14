package com.traderakshak.service.scanner;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A scanner strategy: a group of conditions, each {@code [left] [operator] [right]}.
 *
 * <pre>
 * group      = { "type":"group", "join":"AND|OR", "items":[ condition | group, ... ] }
 * condition  = { "type":"condition", "join":"AND|OR", "left":expr, "op":"...", "right":expr }
 * expr       = { "kind":"price|indicator|number", "timeframe":"D|W|M", "offset":0,
 *                "field":"close", "indicator":"EMA", "params":{...}, "value":100, "multiplier":1 }
 * </pre>
 *
 * <p>{@code join} is the connector to the PREVIOUS item in its group; the first item's is ignored.
 * AND binds tighter than OR, the usual reading: {@code A AND B OR C} is {@code (A AND B) OR C}. A
 * nested group is a bracket.
 */
public final class ScanModel {

    private ScanModel() {}

    public static final List<String> OPERATORS = List.of(">", "<", ">=", "<=", "=", "crosses_above", "crosses_below");
    public static final List<String> PRICE_FIELDS = List.of("open", "high", "low", "close", "volume");

    /** An indicator the builder offers, with its parameters and their defaults. */
    public record IndicatorDef(String key, String label, List<Param> params) {}

    public record Param(String name, String label, String type, Object defaultValue, int min, int max) {}

    private static Param source() { return new Param("source", "Source", "source", "close", 0, 0); }
    private static Param num(String name, String label, int def, int min, int max) {
        return new Param(name, label, "int", def, min, max);
    }

    public static final List<IndicatorDef> INDICATORS = List.of(
        new IndicatorDef("SMA", "SMA", List.of(source(), num("period", "Period", 20, 1, 500))),
        new IndicatorDef("EMA", "EMA", List.of(source(), num("period", "Period", 20, 1, 500))),
        new IndicatorDef("RSI", "RSI", List.of(num("period", "Period", 14, 1, 200))),
        new IndicatorDef("MACD_LINE", "MACD Line", macdParams()),
        new IndicatorDef("MACD_SIGNAL", "MACD Signal", macdParams()),
        new IndicatorDef("MACD_HIST", "MACD Histogram", macdParams()),
        new IndicatorDef("STOCH_K", "Slow Stoch %K", stochParams()),
        new IndicatorDef("STOCH_D", "Slow Stoch %D", stochParams()),
        new IndicatorDef("STOCH_RSI_K", "Stoch RSI %K", stochRsiParams()),
        new IndicatorDef("STOCH_RSI_D", "Stoch RSI %D", stochRsiParams())
    );

    private static List<Param> macdParams() {
        return List.of(num("slow", "Slow", 26, 2, 200), num("fast", "Fast", 12, 1, 200), num("signal", "Signal", 9, 1, 200));
    }

    private static List<Param> stochParams() {
        return List.of(num("period", "Period", 14, 1, 200), num("smoothing", "Smoothing", 3, 1, 50));
    }

    /** Defaults 14, 28, 3, 3: the settings of the F&O Volume Sell and Eligible sections. */
    private static List<Param> stochRsiParams() {
        return List.of(num("rsi", "RSI period", 14, 2, 200), num("period", "Stoch lookback", 28, 2, 200),
            num("k", "%K smoothing", 3, 1, 50), num("d", "%D smoothing", 3, 1, 50));
    }

    public static IndicatorDef def(String key) {
        for (IndicatorDef d : INDICATORS) if (d.key().equalsIgnoreCase(key)) return d;
        return null;
    }

    // ── Nodes ────────────────────────────────────────────────────────────────

    public sealed interface Node permits Group, Condition {
        String join();
    }

    public record Group(String join, List<Node> items) implements Node {}

    public record Condition(String join, Expr left, String op, Expr right) implements Node {}

    public record Expr(String kind, String timeframe, int offset, String field, String indicator,
                       Map<String, Object> params, double value, double multiplier) {

        public boolean isNumber() { return "number".equals(kind); }

        public String sourceParam() {
            Object s = params.get("source");
            return s == null ? "close" : String.valueOf(s).toLowerCase(Locale.ROOT);
        }

        public int intParam(String name) {
            Object v = params.get(name);
            if (v instanceof Number n) return n.intValue();
            IndicatorDef d = def(indicator);
            if (d != null) for (Param p : d.params()) if (p.name().equals(name) && p.defaultValue() instanceof Number n) return n.intValue();
            return 0;
        }

        /** Identity of the underlying series (timeframe, indicator, params) - not offset or multiplier. */
        public String seriesKey() {
            if (isNumber()) return "N:" + value;
            if ("price".equals(kind)) return timeframe + ":" + field;
            StringBuilder b = new StringBuilder(timeframe).append(':').append(indicator);
            IndicatorDef d = def(indicator);
            if (d != null) for (Param p : d.params()) {
                b.append(':').append("source".equals(p.name()) ? sourceParam() : String.valueOf(intParam(p.name())));
            }
            return b.toString();
        }
    }

    // ── Parsing and validation ───────────────────────────────────────────────

    /** Parses a definition; problems are added to {@code errors} with a readable location. */
    public static Group parse(JsonNode root, List<String> errors) {
        if (root == null || root.isNull() || !root.isObject()) {
            errors.add("The strategy has no conditions.");
            return new Group("AND", List.of());
        }
        Group g = parseGroup(root, "", errors, 0);
        if (countConditions(g) == 0) errors.add("Add at least one condition.");
        return g;
    }

    private static Group parseGroup(JsonNode n, String at, List<String> errors, int depth) {
        if (depth > 6) { errors.add("Brackets nested too deeply" + at + "."); return new Group("AND", List.of()); }
        List<Node> items = new ArrayList<>();
        JsonNode arr = n.path("items");
        if (arr.isArray()) {
            int i = 0;
            for (JsonNode it : arr) {
                i++;
                // " (condition 2)", and inside a bracket " (condition 2.1)".
                String where = at.isEmpty() ? " (condition " + i + ")" : at.substring(0, at.length() - 1) + "." + i + ")";
                String join = join(it.path("join").asText("AND"));
                if ("group".equals(it.path("type").asText())) {
                    Group sub = parseGroup(it, where, errors, depth + 1);
                    items.add(new Group(join, sub.items()));
                } else {
                    items.add(parseCondition(it, join, where, errors));
                }
            }
        }
        return new Group(join(n.path("join").asText("AND")), items);
    }

    private static String join(String s) {
        return "OR".equalsIgnoreCase(s) ? "OR" : "AND";
    }

    private static Condition parseCondition(JsonNode n, String join, String at, List<String> errors) {
        String op = n.path("op").asText("").toLowerCase(Locale.ROOT);
        if (!OPERATORS.contains(op)) errors.add("Unknown operator '" + n.path("op").asText() + "'" + at + ".");
        Expr left = parseExpr(n.path("left"), at + " left side", errors);
        Expr right = parseExpr(n.path("right"), at + " right side", errors);
        if (left.isNumber() && right.isNumber()) errors.add("Both sides are numbers" + at + ".");
        if (op.startsWith("crosses") && left.isNumber()) errors.add("A crossing needs a price or indicator on the left" + at + ".");
        return new Condition(join, left, op, right);
    }

    private static Expr parseExpr(JsonNode n, String at, List<String> errors) {
        String kind = n.path("kind").asText("").toLowerCase(Locale.ROOT);
        String tf = switch (n.path("timeframe").asText("D").toUpperCase(Locale.ROOT)) {
            case "W", "WEEKLY" -> "W";
            case "M", "MONTHLY" -> "M";
            default -> "D";
        };
        int offset = n.path("offset").asInt(0);
        if (offset < 0 || offset > 250) { errors.add("Offset must be 0 to 250" + at + "."); offset = Math.max(0, Math.min(250, offset)); }
        double mult = n.hasNonNull("multiplier") ? n.path("multiplier").asDouble(1) : 1;
        if (!(mult > 0)) { errors.add("Multiplier must be above 0" + at + "."); mult = 1; }
        Map<String, Object> params = new LinkedHashMap<>();
        switch (kind) {
            case "number" -> {
                if (!n.path("value").isNumber() && !isNumeric(n.path("value").asText())) errors.add("Enter a number" + at + ".");
                return new Expr("number", tf, 0, null, null, params, n.path("value").asDouble(0), 1);
            }
            case "price" -> {
                String f = n.path("field").asText("close").toLowerCase(Locale.ROOT);
                if (!PRICE_FIELDS.contains(f)) errors.add("Unknown price field '" + f + "'" + at + ".");
                return new Expr("price", tf, offset, f, null, params, 0, mult);
            }
            case "indicator" -> {
                String ind = n.path("indicator").asText("").toUpperCase(Locale.ROOT);
                IndicatorDef def = def(ind);
                if (def == null) {
                    errors.add("Unknown indicator '" + n.path("indicator").asText() + "'" + at + ".");
                    return new Expr("indicator", tf, offset, null, ind, params, 0, mult);
                }
                JsonNode p = n.path("params");
                for (Param prm : def.params()) {
                    JsonNode v = p.path(prm.name());
                    if ("source".equals(prm.type())) {
                        String src = v.isMissingNode() || v.isNull() ? "close" : v.asText().toLowerCase(Locale.ROOT);
                        if (!PRICE_FIELDS.contains(src)) errors.add("Unknown source '" + src + "'" + at + ".");
                        params.put("source", src);
                    } else {
                        int val = v.isMissingNode() || v.isNull() || v.asText().isBlank() ? (Integer) prm.defaultValue() : v.asInt();
                        if (val < prm.min() || val > prm.max()) {
                            errors.add(def.label() + " " + prm.label() + " must be " + prm.min() + " to " + prm.max() + at + ".");
                        }
                        params.put(prm.name(), val);
                    }
                }
                if (def.key().startsWith("MACD") && (Integer) params.get("fast") >= (Integer) params.get("slow")) {
                    errors.add("MACD fast must be below slow" + at + ".");
                }
                return new Expr("indicator", tf, offset, null, def.key(), params, 0, mult);
            }
            default -> {
                errors.add("Choose Price, Indicator or Number" + at + ".");
                return new Expr("number", tf, 0, null, null, params, 0, 1);
            }
        }
    }

    private static boolean isNumeric(String s) {
        try { Double.parseDouble(s.trim()); return true; } catch (Exception e) { return false; }
    }

    public static int countConditions(Group g) {
        int c = 0;
        for (Node n : g.items()) c += n instanceof Group sub ? countConditions(sub) : 1;
        return c;
    }

    /** Every non-number expression, in the order it first appears - the result table's columns. */
    public static List<Expr> expressions(Group g) {
        Map<String, Expr> out = new LinkedHashMap<>();
        collect(g, out);
        return new ArrayList<>(out.values());
    }

    private static void collect(Group g, Map<String, Expr> out) {
        for (Node n : g.items()) {
            if (n instanceof Group sub) collect(sub, out);
            else if (n instanceof Condition c) {
                for (Expr e : List.of(c.left(), c.right())) {
                    if (e.isNumber()) continue;
                    out.putIfAbsent(e.seriesKey() + "@" + e.offset(), e);
                }
            }
        }
    }

    // ── Readable text ────────────────────────────────────────────────────────

    public static String describe(Group g) {
        return describeItems(g.items());
    }

    private static String describeItems(List<Node> items) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            Node n = items.get(i);
            if (i > 0) b.append(' ').append(n.join()).append(' ');
            if (n instanceof Group sub) b.append('(').append(describeItems(sub.items())).append(')');
            else b.append(describe((Condition) n));
        }
        return b.toString();
    }

    public static String describe(Condition c) {
        return label(c.left(), true) + " " + opLabel(c.op()) + " " + label(c.right(), true);
    }

    public static String opLabel(String op) {
        return switch (op) {
            case "crosses_above" -> "Crosses Above";
            case "crosses_below" -> "Crosses Below";
            default -> op;
        };
    }

    /** "1 day ago Daily EMA(Close,20) × 1.5"; with {@code withMultiplier} false, no "× ...". */
    public static String label(Expr e, boolean withMultiplier) {
        if (e.isNumber()) return plain(e.value());
        String tf = switch (e.timeframe()) { case "W" -> "Weekly"; case "M" -> "Monthly"; default -> "Daily"; };
        String unit = switch (e.timeframe()) { case "W" -> "week"; case "M" -> "month"; default -> "day"; };
        StringBuilder b = new StringBuilder();
        if (e.offset() > 0) b.append(e.offset()).append(' ').append(unit).append(e.offset() == 1 ? "" : "s").append(" ago ");
        b.append(tf).append(' ').append(name(e));
        if (withMultiplier && e.multiplier() != 1) b.append(" × ").append(plain(e.multiplier()));
        return b.toString();
    }

    private static String name(Expr e) {
        if ("price".equals(e.kind())) return cap(e.field());
        IndicatorDef d = def(e.indicator());
        if (d == null) return String.valueOf(e.indicator());
        return switch (d.key()) {
            case "SMA", "EMA" -> d.label() + "(" + cap(e.sourceParam()) + "," + e.intParam("period") + ")";
            case "RSI" -> "RSI(" + e.intParam("period") + ")";
            case "MACD_LINE", "MACD_SIGNAL", "MACD_HIST" ->
                d.label() + "(" + e.intParam("slow") + "," + e.intParam("fast") + "," + e.intParam("signal") + ")";
            case "STOCH_RSI_K", "STOCH_RSI_D" -> d.label() + "(" + e.intParam("rsi") + "," + e.intParam("period") + ","
                + e.intParam("k") + "," + e.intParam("d") + ")";
            default -> d.label() + "(" + e.intParam("period") + "," + e.intParam("smoothing") + ")";
        };
    }

    private static String cap(String s) {
        return s == null || s.isEmpty() ? "" : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    static String plain(double v) {
        if (v == Math.rint(v) && Math.abs(v) < 1e15) return String.valueOf((long) v);
        return String.valueOf(v);
    }
}
