package com.traderakshak.service.qsw;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.*;

/**
 * The Qualified Stocks strategy rules: checking, evaluating and reading them out in plain English.
 *
 * <p>A rule is data, never code: a column name, one of the fixed operators below, and a number, a
 * text or another column. Nothing a user types is compiled, parsed as an expression or run.
 *
 * <pre>
 * group: {"type":"group","op":"AND"|"OR","items":[rule | group, ...]}
 * rule:  {"type":"rule","column":"RSI","op":"lt","value":{"kind":"number","number":45}}
 *        value kinds: {"kind":"number","number":n} | {"kind":"text","text":"Banking"} | {"kind":"column","column":"EMA 20"}
 *        "between" also has "value2"; "crosses_above" / "crosses_below" compare with the owner's previous upload.
 * </pre>
 */
public final class QswRules {

    private QswRules() {}

    public static final int MAX_RULES = 40, MAX_DEPTH = 4, MAX_TEXT = 100;

    public enum Op {
        GT("gt", "is greater than"), LT("lt", "is less than"), GTE("gte", "is greater than or equal to"),
        LTE("lte", "is less than or equal to"), EQ("eq", "equals"), NE("ne", "does not equal"),
        BETWEEN("between", "is between"), CROSSES_ABOVE("crosses_above", "crosses above"), CROSSES_BELOW("crosses_below", "crosses below");

        public final String code, words;
        Op(String code, String words) { this.code = code; this.words = words; }

        static Op of(String code) {
            for (Op o : values()) if (o.code.equals(code)) return o;
            throw new IllegalArgumentException("Unknown operator \"" + code + "\".");
        }
        boolean textAllowed() { return this == EQ || this == NE; }
    }

    /** What a column holds, from the upload. */
    public enum Type { NUMBER, TEXT }

    // ── Checking ────────────────────────────────────────────────────────────────

    /**
     * Returns a clean copy holding only the known fields, or refuses with a reason a person can act on.
     * With {@code columns} null the column names are not checked (a strategy may be saved before a file
     * with those columns is chosen); they are checked again when it runs.
     */
    public static ObjectNode clean(JsonNode group, Map<String, Type> columns, boolean mayBeEmpty) {
        int[] count = {0};
        ObjectNode out = cleanGroup(group == null || group.isNull() ? emptyGroup() : group, columns, 1, count);
        if (!mayBeEmpty && count[0] == 0) throw new IllegalArgumentException("Add at least one rule.");
        return out;
    }

    public static ObjectNode emptyGroup() {
        ObjectNode g = JsonNodeFactory.instance.objectNode();
        g.put("type", "group").put("op", "AND").putArray("items");
        return g;
    }

    private static ObjectNode cleanGroup(JsonNode g, Map<String, Type> cols, int depth, int[] count) {
        if (depth > MAX_DEPTH) throw new IllegalArgumentException("Brackets can go at most " + MAX_DEPTH + " levels deep.");
        if (!"group".equals(g.path("type").asText("group"))) throw new IllegalArgumentException("A bracket is not in the expected shape.");
        String op = g.path("op").asText("AND").toUpperCase(Locale.ROOT);
        if (!op.equals("AND") && !op.equals("OR")) throw new IllegalArgumentException("Rules are joined with AND or OR.");
        ObjectNode out = JsonNodeFactory.instance.objectNode();
        out.put("type", "group").put("op", op);
        ArrayNode items = out.putArray("items");
        for (JsonNode it : g.path("items")) {
            if ("group".equals(it.path("type").asText())) {
                ObjectNode sub = cleanGroup(it, cols, depth + 1, count);
                if (!sub.path("items").isEmpty()) items.add(sub);
            } else {
                if (++count[0] > MAX_RULES) throw new IllegalArgumentException("A strategy can have at most " + MAX_RULES + " rules.");
                items.add(cleanRule(it, cols, count[0]));
            }
        }
        return out;
    }

    private static ObjectNode cleanRule(JsonNode r, Map<String, Type> cols, int n) {
        String where = "Rule " + n + ": ";
        String column = text(r.path("column"));
        if (column.isEmpty()) throw new IllegalArgumentException(where + "choose a column.");
        Op op;
        try { op = Op.of(r.path("op").asText()); } catch (IllegalArgumentException e) { throw new IllegalArgumentException(where + "choose an operator."); }
        Type type = cols == null ? null : cols.get(column);
        if (cols != null && type == null) throw new IllegalArgumentException(where + "the column \"" + column + "\" is not in this file.");
        ObjectNode out = JsonNodeFactory.instance.objectNode();
        out.put("type", "rule").put("column", column).put("op", op.code);
        out.set("value", cleanValue(r.path("value"), cols, type, op, where));
        if (op == Op.BETWEEN) {
            out.set("value2", cleanValue(r.path("value2"), cols, type, op, where));
            if (out.path("value").path("kind").asText().equals("number") && out.path("value2").path("kind").asText().equals("number")
                && out.path("value").path("number").asDouble() > out.path("value2").path("number").asDouble())
                throw new IllegalArgumentException(where + "the first number of \"between\" must not be larger than the second.");
        }
        if (type == Type.TEXT && !op.textAllowed())
            throw new IllegalArgumentException(where + "\"" + column + "\" holds text; it can only be compared with \"equals\" or \"does not equal\".");
        return out;
    }

    private static ObjectNode cleanValue(JsonNode v, Map<String, Type> cols, Type leftType, Op op, String where) {
        ObjectNode out = JsonNodeFactory.instance.objectNode();
        String kind = v.path("kind").asText("number");
        switch (kind) {
            case "number" -> {
                JsonNode num = v.path("number");
                double d;
                if (num.isNumber()) d = num.asDouble();
                else {
                    Double parsed = QswFile.number(num.asText(""));
                    if (parsed == null) throw new IllegalArgumentException(where + "enter a number.");
                    d = parsed;
                }
                if (!Double.isFinite(d)) throw new IllegalArgumentException(where + "enter a number.");
                if (leftType == Type.TEXT) throw new IllegalArgumentException(where + "this column holds text; compare it with a word, not a number.");
                out.put("kind", "number").put("number", d);
            }
            case "text" -> {
                String t = text(v.path("text"));
                if (t.isEmpty()) throw new IllegalArgumentException(where + "enter the text to compare with.");
                if (t.length() > MAX_TEXT) throw new IllegalArgumentException(where + "keep the text under " + MAX_TEXT + " characters.");
                if (!op.textAllowed()) throw new IllegalArgumentException(where + "only \"equals\" and \"does not equal\" compare with text.");
                out.put("kind", "text").put("text", t);
            }
            case "column" -> {
                String c = text(v.path("column"));
                if (c.isEmpty()) throw new IllegalArgumentException(where + "choose the column to compare with.");
                if (cols != null) {
                    Type t = cols.get(c);
                    if (t == null) throw new IllegalArgumentException(where + "the column \"" + c + "\" is not in this file.");
                    if (leftType != null && t != leftType) throw new IllegalArgumentException(where + "a number column can only be compared with another number column.");
                }
                out.put("kind", "column").put("column", c);
            }
            default -> throw new IllegalArgumentException(where + "compare with a number, a text or another column.");
        }
        return out;
    }

    private static String text(JsonNode n) {
        String s = n == null || n.isNull() || n.isMissingNode() ? "" : n.asText("").trim();
        return s.replaceAll("\\p{Cntrl}", "");
    }

    // ── Evaluating ──────────────────────────────────────────────────────────────

    /** Two numbers closer than this, relative to their size (at least 1e-9), are equal: decimals parsed from text are never exact. */
    static final double TOLERANCE = 1e-9;

    /**
     * The result of one stock: did it pass, which rules held (in plain English), whether some rule
     * could not be judged because a value was empty or not a number ({@code missing}), and whether a
     * "crosses" rule had no earlier value to compare with ({@code noHistory}). A rule that cannot be
     * judged is false for that stock; it never stops the run.
     */
    public record Outcome(boolean passed, List<String> matched, boolean missing, boolean noHistory) {
        public Outcome(boolean passed, List<String> matched) { this(passed, matched, false, false); }
    }

    private static final class Ctx {
        final List<String> matched = new ArrayList<>();
        boolean missing, noHistory;
    }

    /**
     * @param row  the stock's values (Double for numbers, String for text)
     * @param prev the same stock in the owner's previous upload, or null; only "crosses" uses it
     */
    public static Outcome evaluate(JsonNode group, Map<String, Object> row, Map<String, Object> prev) {
        Ctx c = new Ctx();
        Boolean v = group == null ? null : evalGroup(group, row, prev, c);
        return new Outcome(v == null || v, c.matched, c.missing, c.noHistory);
    }

    /**
     * True or false, or null for a group with no rules at all: an empty bracket is ignored rather than
     * counted as true, which inside an OR would have let every stock through.
     */
    private static Boolean evalGroup(JsonNode g, Map<String, Object> row, Map<String, Object> prev, Ctx c) {
        boolean and = !"OR".equalsIgnoreCase(g.path("op").asText("AND"));
        Boolean result = null;
        // Every rule is looked at (no short cut), so the list of matched rules is complete and the
        // order of the rules can never change the result.
        for (JsonNode it : g.path("items")) {
            Boolean v = "group".equals(it.path("type").asText()) ? evalGroup(it, row, prev, c) : (Boolean) evalRule(it, row, prev, c);
            if (v == null) continue;
            result = result == null ? v : and ? result && v : result || v;
        }
        return result;
    }

    private static boolean evalRule(JsonNode r, Map<String, Object> row, Map<String, Object> prev, Ctx c) {
        Op op = Op.of(r.path("op").asText());
        String col = r.path("column").asText();
        JsonNode value = r.path("value");
        boolean ok;
        if (op == Op.CROSSES_ABOVE || op == Op.CROSSES_BELOW) {
            Double now = num(row.get(col)), rhsNow = rhsNumber(value, row);
            if (now == null || rhsNow == null) { c.missing = true; return false; }
            Double before = prev == null ? null : num(prev.get(col)), rhsBefore = prev == null ? null : rhsNumber(value, prev);
            // Two data points are needed: today's and the previous upload's. With only one the stock
            // does not qualify, and the run says how many stocks that happened to.
            if (before == null || rhsBefore == null) { c.noHistory = true; return false; }
            ok = op == Op.CROSSES_ABOVE ? le(before, rhsBefore) && gt(now, rhsNow) : ge(before, rhsBefore) && lt(now, rhsNow);
        } else if (op == Op.BETWEEN) {
            Double v = num(row.get(col)), lo = rhsNumber(value, row), hi = rhsNumber(r.path("value2"), row);
            if (v == null || lo == null || hi == null) { c.missing = true; return false; }
            // Both ends included. A range whose low end is above its high end matches nothing (a number
            // range like that is refused when the strategy is saved; from two columns it can only be
            // the data, and swapping them quietly would answer a different question).
            ok = !gt(lo, hi) && ge(v, lo) && le(v, hi);
        } else if (row.get(col) instanceof String || "text".equals(value.path("kind").asText())) {
            String left = norm(row.get(col));
            String right = norm("column".equals(value.path("kind").asText()) ? row.get(value.path("column").asText()) : value.path("text").asText(null));
            if (left == null || right == null) { c.missing = true; return false; }
            ok = op == Op.EQ ? left.equals(right) : op == Op.NE && !left.equals(right);
        } else {
            Double v = num(row.get(col)), w = rhsNumber(value, row);
            if (v == null || w == null) { c.missing = true; return false; }
            ok = switch (op) {
                case GT -> gt(v, w);
                case LT -> lt(v, w);
                case GTE -> ge(v, w);
                case LTE -> le(v, w);
                case EQ -> eq(v, w);
                case NE -> !eq(v, w);
                default -> false;
            };
        }
        if (ok) c.matched.add(describeRule(r));
        return ok;
    }

    /**
     * One run over an upload: the counts and, for each qualified row, the rules it matched.
     * qualified <= afterBase <= total always holds: the base filter runs first, and the rules only on
     * the stocks that pass it.
     *
     * @param skippedMissing stocks that did not qualify while some rule they reached had an empty or non-numeric value
     * @param noHistory      the other stocks that did not qualify while a "crosses" rule had no previous value for them
     */
    public record RunResult(int total, int afterBase, Map<Integer, List<String>> qualified, int skippedMissing, int noHistory) {}

    /** @param rows by row number, in upload order; @param previous the previous upload's rows by symbol */
    public static RunResult run(JsonNode base, JsonNode rules, Map<Integer, Map<String, Object>> rows,
                                Map<String, Map<String, Object>> previous, String symbolColumn) {
        int afterBase = 0, skippedMissing = 0, noHistory = 0;
        Map<Integer, List<String>> qualified = new LinkedHashMap<>();
        for (Map.Entry<Integer, Map<String, Object>> e : rows.entrySet()) {
            Map<String, Object> prev = previous == null ? null : previous.get(String.valueOf(e.getValue().get(symbolColumn)));
            Outcome b = evaluate(base, e.getValue(), prev);
            Outcome o = b.passed() ? evaluate(rules, e.getValue(), prev) : null;
            boolean passed = o != null && o.passed();
            if (!passed) {
                if (b.missing() || (o != null && o.missing())) skippedMissing++;
                else if (b.noHistory() || (o != null && o.noHistory())) noHistory++;
            }
            if (!b.passed()) continue;
            afterBase++;
            if (passed) qualified.put(e.getKey(), o.matched());
        }
        return new RunResult(rows.size(), afterBase, qualified, skippedMissing, noHistory);
    }

    static boolean eq(double a, double b) { return Math.abs(a - b) <= TOLERANCE * Math.max(1, Math.max(Math.abs(a), Math.abs(b))); }
    static boolean gt(double a, double b) { return a > b && !eq(a, b); }
    static boolean lt(double a, double b) { return a < b && !eq(a, b); }
    static boolean ge(double a, double b) { return a > b || eq(a, b); }
    static boolean le(double a, double b) { return a < b || eq(a, b); }

    /** Text for comparing: case ignored, outer spaces dropped, runs of inner spaces read as one. Null when empty. */
    static String norm(Object o) {
        if (o == null) return null;
        String t = o.toString().replace('\u00A0', ' ').trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        return t.isEmpty() ? null : t;
    }

    private static Double rhsNumber(JsonNode v, Map<String, Object> row) {
        return "column".equals(v.path("kind").asText()) ? num(row.get(v.path("column").asText())) : v.path("number").isNumber() ? v.path("number").asDouble() : null;
    }

    private static Double num(Object o) { return o instanceof Number n && Double.isFinite(n.doubleValue()) ? n.doubleValue() : null; }

    /** Every column a group names, so a run can say which are missing from the chosen file. */
    public static Set<String> columns(JsonNode group) {
        Set<String> out = new LinkedHashSet<>();
        collect(group, out);
        return out;
    }

    private static void collect(JsonNode n, Set<String> out) {
        if (n == null) return;
        if ("rule".equals(n.path("type").asText())) {
            out.add(n.path("column").asText());
            for (String k : List.of("value", "value2")) if ("column".equals(n.path(k).path("kind").asText())) out.add(n.path(k).path("column").asText());
        }
        for (JsonNode it : n.path("items")) collect(it, out);
    }

    // ── Plain English ───────────────────────────────────────────────────────────

    /** "RSI is less than 45 AND Volume is greater than 1,000,000"; "" for no rules. */
    public static String describe(JsonNode group) {
        return group == null ? "" : describeGroup(group, true);
    }

    private static String describeGroup(JsonNode g, boolean top) {
        List<String> parts = new ArrayList<>();
        for (JsonNode it : g.path("items")) parts.add("group".equals(it.path("type").asText()) ? describeGroup(it, false) : describeRule(it));
        parts.removeIf(String::isEmpty);
        if (parts.isEmpty()) return "";
        String joined = String.join(" " + g.path("op").asText("AND") + " ", parts);
        return top || parts.size() == 1 ? joined : "(" + joined + ")";
    }

    static String describeRule(JsonNode r) {
        Op op = Op.of(r.path("op").asText());
        String left = r.path("column").asText();
        boolean text = "text".equals(r.path("value").path("kind").asText());
        String words = text ? (op == Op.EQ ? "is" : "is not") : op.words;
        String s = left + " " + words + " " + value(r.path("value"));
        if (op == Op.BETWEEN) s += " and " + value(r.path("value2")) + " (both included)";
        if (op == Op.CROSSES_ABOVE || op == Op.CROSSES_BELOW) s += " since the previous upload";
        return s;
    }

    private static String value(JsonNode v) {
        return switch (v.path("kind").asText()) {
            case "column" -> v.path("column").asText();
            case "text" -> v.path("text").asText();
            default -> number(v.path("number").asDouble());
        };
    }

    /** 1000000 -> "1,000,000"; 45.5 -> "45.5". */
    public static String number(double d) {
        return new DecimalFormat("#,##0.####", DecimalFormatSymbols.getInstance(Locale.US)).format(d);
    }
}
