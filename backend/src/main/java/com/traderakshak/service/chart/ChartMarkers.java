package com.traderakshak.service.chart;

import com.traderakshak.service.chart.ChartDataProvider.ChartBar;

import java.time.ZoneOffset;
import java.util.*;

/**
 * Condition markers (Chart, phase 4): where a user's own rule was true on past candles. Pure.
 *
 * <p>A marker rule is a builder definition (checked by {@link ChartBuilder#check}) plus the id of one of
 * its condition steps and how the mark looks. There are no built-in rules and nothing here judges a
 * price: the rule is the user's, and a marker only says "the rule was true on this candle". A candle
 * still forming never gets a marker, so a marker, once shown, never moves or disappears (no repaint).
 */
public final class ChartMarkers {

    private ChartMarkers() {}

    public static final List<String> SHAPES = List.of("arrow_up", "arrow_down", "triangle_up", "triangle_down", "circle", "square", "diamond", "flag", "cross");
    public static final List<String> POSITIONS = List.of("above", "below", "on");
    public static final List<String> SIZES = List.of("small", "medium", "large");
    /** Neutral by default (blue, grey), never red/green: a marker is not good or bad news. */
    public static final List<String> COLOURS = List.of("#2563eb", "#64748b", "#8b5cf6", "#14b8a6", "#f59e0b", "#ec4899");
    public static final int MAX_LABEL = 12, MAX_HOVER_VALUES = 6;

    /** How a marker looks, as checked. */
    public record Style(String shape, String position, String color, String size, String label) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("shape", shape); m.put("position", position); m.put("color", color); m.put("size", size); m.put("label", label);
            return m;
        }
    }

    /** Checks the look; unknown values are refused with a message, missing ones get the neutral defaults. */
    public static Style style(Map<String, Object> body) {
        String shape = pick(body, "shape", SHAPES, "arrow_up", "Pick a shape from the list.");
        String pos = pick(body, "position", POSITIONS, "below", "Pick above, below or on the price.");
        String color = pick(body, "color", COLOURS, COLOURS.get(0), "Pick a colour from the list.");
        String size = pick(body, "size", SIZES, "medium", "Pick small, medium or large.");
        Object l = body == null ? null : body.get("label");
        String label = l == null ? "" : l.toString().trim();
        if (label.length() > MAX_LABEL) throw new IllegalArgumentException("A marker label has at most " + MAX_LABEL + " characters.");
        if (!label.isEmpty() && !label.matches("[\\p{L}\\p{N} ._()%&+:#/-]+"))
            throw new IllegalArgumentException("Use letters, numbers, spaces and . _ ( ) % & + : # / - in the label.");
        ChartWords.check(label);
        return new Style(shape, pos, color, size, label);
    }

    private static String pick(Map<String, Object> body, String key, List<String> allowed, String def, String msg) {
        Object v = body == null ? null : body.get(key);
        if (v == null || v.toString().isBlank()) return def;
        String s = v.toString().trim().toLowerCase(Locale.ROOT);
        if (!allowed.contains(s)) throw new IllegalArgumentException(msg);
        return s;
    }

    /** The condition steps of a checked definition, as {id, name}. */
    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> conditionSteps(Map<String, Object> def) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> st : (List<Map<String, Object>>) def.get("steps")) {
            ChartBuilder.Op op = ChartBuilder.OPS.get((String) st.get("op"));
            if (op != null && op.condition()) out.add(Map.of("id", st.get("id"), "name", st.get("name")));
        }
        return out;
    }

    /** Refuses a step id that is not one of the definition's condition steps. */
    public static String conditionStep(Map<String, Object> def, Object step) {
        String id = step == null ? "" : step.toString();
        if (conditionSteps(def).stream().noneMatch(m -> m.get("id").equals(id)))
            throw new IllegalArgumentException("Pick the condition (a compare or combine step) the markers show.");
        return id;
    }

    /**
     * Marker places for the bars from {@code from} on: each candle where the condition step is 1, with
     * the values of the definition's number steps on that candle (for the hover). The last bar is left
     * out when it is still forming.
     *
     * @return {"times": [...], "values": [{name: value}...], "last": 1 | 0 | null} where "last" is the
     *         condition on the last closed candle (null: cannot be known yet)
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> compute(Map<String, Object> def, String step, List<ChartBar> bars, int from, boolean lastPartial) {
        Map<String, double[]> v = ChartBuilder.compute(def, bars);
        double[] cond = v.get(step);
        List<Map<String, Object>> numbers = new ArrayList<>();
        for (Map<String, Object> st : (List<Map<String, Object>>) def.get("steps")) {
            ChartBuilder.Op op = ChartBuilder.OPS.get((String) st.get("op"));
            if (op != null && !op.condition() && numbers.size() < MAX_HOVER_VALUES) numbers.add(st);
        }
        int end = bars.size() - (lastPartial ? 1 : 0);
        List<Long> times = new ArrayList<>();
        List<Map<String, Object>> values = new ArrayList<>();
        for (int i = Math.max(0, from); i < end; i++) {
            if (cond == null || cond[i] != 1.0) continue;
            times.add(bars.get(i).start().toEpochSecond(ZoneOffset.UTC));
            Map<String, Object> vals = new LinkedHashMap<>();
            for (Map<String, Object> st : numbers) {
                double x = v.get((String) st.get("id"))[i];
                vals.put((String) st.get("name"), Double.isFinite(x) ? Math.round(x * 10000) / 10000.0 : null);
            }
            values.add(vals);
        }
        Integer last = null;
        if (cond != null && end > 0 && !Double.isNaN(cond[end - 1])) last = cond[end - 1] == 1.0 ? 1 : 0;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("times", times);
        out.put("values", values);
        out.put("last", last);
        out.put("last_time", end > 0 ? bars.get(end - 1).start().toEpochSecond(ZoneOffset.UTC) : null);
        return out;
    }

    /**
     * True when the condition became true on the last closed candle: met there and not met (or not
     * known) on the candle before. Used by alerts, so a rule that stays true is reported once.
     */
    public static boolean becameTrue(Map<String, Object> def, String step, List<ChartBar> bars, boolean lastPartial) {
        int end = bars.size() - (lastPartial ? 1 : 0);
        if (end < 1) return false;
        double[] cond = ChartBuilder.compute(def, bars.subList(0, end)).get(step);
        return cond != null && cond[end - 1] == 1.0 && (end < 2 || cond[end - 2] != 1.0);
    }
}
