package com.traderakshak.service.chart;

import com.traderakshak.service.chart.ChartDataProvider.ChartBar;
import com.traderakshak.service.scanner.ScanIndicators;

import java.util.*;
import java.util.function.Function;

/**
 * The no-code indicator builder: an indicator is a list of named steps, each one block from a fixed
 * list (data, functions, maths, compare and combine). A block takes data, a number or the result of an
 * earlier step. This class checks a definition and works it out on candles. Nothing a user types is
 * run: every block is looked up by name in {@link #OPS}, every formula is {@link ScanIndicators}.
 *
 * <p>Values are NaN (shown empty) wherever they cannot be known yet, never zero. A compare or combine
 * step gives 1 (condition met), 0 (condition not met) or NaN (not known).
 */
public final class ChartBuilder {

    private ChartBuilder() {}

    public static final int MAX_STEPS = 30;
    public static final int MAX_LEVELS = 5;
    public static final int VERSION = 1;
    public static final List<String> SOURCES = List.of("open", "high", "low", "close", "volume", "hl2", "hlc3", "ohlc4");

    /** What an argument of a block may be. */
    enum Arg {
        /** a number series: data, an earlier numeric step, or a number */
        VALUE,
        /** a series that a function smooths: data or an earlier numeric step (a number is not a series) */
        SERIES,
        /** an earlier compare or combine step */
        CONDITION,
        /** a whole number of candles, 1 to 400 */
        PERIOD,
        /** a width multiplier, 0.1 to 10 */
        MULT
    }

    /** One block: its arguments, its outputs (one, or a named choice) and whether it gives a condition. */
    record Op(String name, String group, String label, List<Arg> args, List<String> outputs, boolean condition) {}

    static final Map<String, Op> OPS = new LinkedHashMap<>();
    static {
        fn("sma", "Simple moving average (SMA)", Arg.SERIES, Arg.PERIOD);
        fn("ema", "Exponential moving average (EMA)", Arg.SERIES, Arg.PERIOD);
        fn("rma", "Wilder's moving average (RMA)", Arg.SERIES, Arg.PERIOD);
        fn("wma", "Weighted moving average (WMA)", Arg.SERIES, Arg.PERIOD);
        fn("rsi", "RSI", Arg.SERIES, Arg.PERIOD);
        op("stochrsi", "function", "Stoch RSI", List.of(Arg.SERIES, Arg.PERIOD, Arg.PERIOD, Arg.PERIOD, Arg.PERIOD), List.of("k", "d"), false);
        op("macd", "function", "MACD", List.of(Arg.SERIES, Arg.PERIOD, Arg.PERIOD, Arg.PERIOD), List.of("macd", "average", "histogram"), false);
        fn("atr", "ATR (from the candles)", Arg.PERIOD);
        op("bb", "function", "Bollinger Bands", List.of(Arg.SERIES, Arg.PERIOD, Arg.MULT), List.of("upper", "middle", "lower"), false);
        fn("highest", "Highest", Arg.SERIES, Arg.PERIOD);
        fn("lowest", "Lowest", Arg.SERIES, Arg.PERIOD);
        fn("change", "Change", Arg.SERIES, Arg.PERIOD);
        fn("roc", "Rate of change (%)", Arg.SERIES, Arg.PERIOD);
        fn("avgvol", "Average volume", Arg.PERIOD);
        maths("add", "Add", 2); maths("sub", "Subtract", 2); maths("mul", "Multiply", 2); maths("div", "Divide", 2);
        maths("abs", "Absolute", 1); maths("min", "Min", 2); maths("max", "Max", 2);
        op("gt", "compare", "Greater than", List.of(Arg.VALUE, Arg.VALUE), List.of(), true);
        op("lt", "compare", "Less than", List.of(Arg.VALUE, Arg.VALUE), List.of(), true);
        op("cross_above", "compare", "Crosses above", List.of(Arg.VALUE, Arg.VALUE), List.of(), true);
        op("cross_below", "compare", "Crosses below", List.of(Arg.VALUE, Arg.VALUE), List.of(), true);
        op("and", "combine", "AND", List.of(Arg.CONDITION, Arg.CONDITION), List.of(), true);
        op("or", "combine", "OR", List.of(Arg.CONDITION, Arg.CONDITION), List.of(), true);
        op("not", "combine", "NOT", List.of(Arg.CONDITION), List.of(), true);
    }
    private static void op(String n, String g, String l, List<Arg> a, List<String> o, boolean c) { OPS.put(n, new Op(n, g, l, a, o, c)); }
    private static void fn(String n, String l, Arg... a) { op(n, "function", l, List.of(a), List.of(), false); }
    private static void maths(String n, String l, int k) { op(n, "maths", l, Collections.nCopies(k, Arg.VALUE), List.of(), false); }

    /** The block list for the screen. */
    public static List<Map<String, Object>> catalogue() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Op o : OPS.values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("op", o.name); m.put("group", o.group); m.put("label", o.label);
            m.put("args", o.args.stream().map(a -> a.name().toLowerCase(Locale.ROOT)).toList());
            m.put("outputs", o.outputs); m.put("condition", o.condition);
            out.add(m);
        }
        return out;
    }

    // ── Checking ─────────────────────────────────────────────────────────────

    /** A checked definition, or the problems found: per step (by position) and for the whole indicator. */
    public record Checked(Map<String, Object> definition, Map<Integer, List<String>> stepErrors, List<String> errors) {
        public boolean ok() { return stepErrors.isEmpty() && errors.isEmpty(); }
        public String firstError() {
            if (!errors.isEmpty()) return errors.get(0);
            Map.Entry<Integer, List<String>> e = stepErrors.entrySet().iterator().next();
            return "Step " + (e.getKey() + 1) + ": " + e.getValue().get(0);
        }
        public Map<String, Object> problems() {
            Map<String, Object> m = new LinkedHashMap<>();
            Map<String, Object> steps = new LinkedHashMap<>();
            stepErrors.forEach((k, v) -> steps.put(String.valueOf(k), v));
            m.put("steps", steps);
            m.put("errors", errors);
            return m;
        }
    }

    /**
     * Checks a definition and rebuilds it from the checked fields only: display, levels and steps
     * ({@code id, name, op, args, out, plot, color}). Unknown fields are dropped.
     */
    public static Checked check(Object raw) {
        Map<Integer, List<String>> se = new TreeMap<>();
        List<String> errors = new ArrayList<>();
        Map<String, Object> def = new LinkedHashMap<>();
        if (!(raw instanceof Map<?, ?> d)) {
            errors.add("The indicator could not be read.");
            return new Checked(def, se, errors);
        }
        def.put("version", VERSION);
        String display = d.get("display") == null ? "pane" : d.get("display").toString();
        if (!display.equals("overlay") && !display.equals("pane")) errors.add("Choose \"Over the candles\" or \"Own pane\".");
        def.put("display", display);

        List<Double> levels = new ArrayList<>();
        if (d.get("levels") instanceof List<?> lv) {
            if (lv.size() > MAX_LEVELS) errors.add("At most " + MAX_LEVELS + " levels.");
            for (Object o : lv) {
                Double v = number(o);
                if (v == null || Double.isInfinite(v) || Math.abs(v) > 1e9) errors.add("A level must be a number.");
                else levels.add(v);
            }
        } else if (d.get("levels") != null) errors.add("Levels must be a list of numbers.");
        def.put("levels", levels);

        List<Map<String, Object>> steps = new ArrayList<>();
        def.put("steps", steps);
        if (!(d.get("steps") instanceof List<?> raws) || raws.isEmpty()) {
            errors.add("Add at least one step.");
            return new Checked(def, se, errors);
        }
        if (raws.size() > MAX_STEPS) {
            errors.add("An indicator has at most " + MAX_STEPS + " steps.");
            return new Checked(def, se, errors);
        }
        // every id and its position first, so a later step and a deleted one are told apart
        Map<String, Integer> position = new HashMap<>();
        for (int i = 0; i < raws.size(); i++)
            if (raws.get(i) instanceof Map<?, ?> m && m.get("id") != null) position.putIfAbsent(m.get("id").toString(), i);
        Map<String, Boolean> isCondition = new HashMap<>();
        Set<String> names = new HashSet<>(), ids = new HashSet<>();
        boolean anyPlot = false;

        for (int i = 0; i < raws.size(); i++) {
            List<String> err = new ArrayList<>();
            Map<String, Object> step = new LinkedHashMap<>();
            steps.add(step);
            if (!(raws.get(i) instanceof Map<?, ?> m)) { se.put(i, List.of("This step could not be read.")); continue; }
            String id = m.get("id") == null ? "" : m.get("id").toString();
            if (!id.matches("[a-z0-9_]{1,20}")) err.add("This step has no usable id.");
            else if (!ids.add(id)) err.add("Two steps have the same id.");
            step.put("id", id);

            String name = m.get("name") == null ? "" : m.get("name").toString().trim().replaceAll("\\s+", " ");
            if (name.isEmpty()) err.add("Give the step a name.");
            else if (name.length() > 30) err.add("A step name has at most 30 characters.");
            else if (!name.matches("[\\p{L}\\p{N} ._()%+&-]+")) err.add("Use letters, numbers, spaces and . _ ( ) % + & - in a step name.");
            else if (!ChartWords.allowed(name)) err.add(ChartWords.MESSAGE);
            else if (!names.add(name.toLowerCase(Locale.ROOT))) err.add("Another step is already called \"" + name + "\".");
            step.put("name", name);

            String opName = m.get("op") == null ? "" : m.get("op").toString();
            Op op = OPS.get(opName);
            step.put("op", opName);
            if (op == null) { err.add("Pick a block for this step."); se.put(i, err); continue; }

            List<?> args = m.get("args") instanceof List<?> a ? a : List.of();
            List<Map<String, Object>> outArgs = new ArrayList<>();
            for (int k = 0; k < op.args.size(); k++) {
                Arg kind = op.args.get(k);
                Object a = k < args.size() ? args.get(k) : null;
                Map<?, ?> am = a instanceof Map<?, ?> x ? x : Map.of();
                String which = argName(op, k);
                Map<String, Object> clean = new LinkedHashMap<>();
                switch (kind) {
                    case PERIOD, MULT -> {
                        Double v = number(am.get("num"));
                        if (v == null) { err.add("Fill in the " + which + "."); break; }
                        if (kind == Arg.PERIOD && (v != Math.floor(v) || v < 1 || v > ChartIndicators.MAX_PERIOD))
                            err.add("The " + which + " must be a whole number from 1 to " + ChartIndicators.MAX_PERIOD + ".");
                        else if (kind == Arg.MULT && (v < 0.1 || v > 10)) err.add("The " + which + " must be between 0.1 and 10.");
                        clean.put("num", v);
                    }
                    default -> {
                        if (am.get("src") != null) {
                            String src = am.get("src").toString();
                            if (kind == Arg.CONDITION) err.add("The " + which + " must be a compare or combine step.");
                            else if (!SOURCES.contains(src)) err.add("\"" + src + "\" is not candle data.");
                            clean.put("src", src);
                        } else if (am.get("step") != null) {
                            String ref = am.get("step").toString();
                            Integer at = position.get(ref);
                            if (ref.equals(id)) err.add("This step uses itself.");
                            else if (at == null) err.add("This step uses a step that was deleted. Pick another input.");
                            else if (at > i) err.add("This step uses step " + (at + 1) + ", which comes after it. Move that step up first.");
                            else if (at.equals(i)) err.add("This step uses itself.");
                            else {
                                boolean cond = Boolean.TRUE.equals(isCondition.get(ref));
                                if (kind == Arg.CONDITION && !cond) err.add("The " + which + " must be a compare or combine step.");
                                if (kind != Arg.CONDITION && cond) err.add("The " + which + " is a condition, not a number.");
                            }
                            clean.put("step", ref);
                        } else if (am.get("num") != null && kind == Arg.VALUE) {
                            Double v = number(am.get("num"));
                            if (v == null || Double.isInfinite(v) || Math.abs(v) > 1e12) err.add("The " + which + " must be a number.");
                            else {
                                if (op.name.equals("div") && k == 1 && v == 0) err.add("Divide by zero is not allowed.");
                                clean.put("num", v);
                            }
                        } else err.add("Pick the " + which + ".");
                    }
                }
                outArgs.add(clean);
            }
            if (args.size() > op.args.size()) err.add("This block takes " + op.args.size() + " input" + (op.args.size() == 1 ? "" : "s") + ".");
            step.put("args", outArgs);

            if (!op.outputs.isEmpty()) {
                String out = m.get("out") == null ? op.outputs.get(0) : m.get("out").toString();
                if (!op.outputs.contains(out)) err.add("Pick which line of " + op.label + " to use.");
                step.put("out", out);
            }
            boolean plot = Boolean.TRUE.equals(m.get("plot"));
            if (plot && op.condition) err.add("A condition is not drawn as a line. Markers come in a later step.");
            step.put("plot", plot && !op.condition);
            anyPlot |= plot && !op.condition;
            String color = m.get("color") == null ? "#2563eb" : m.get("color").toString().toLowerCase(Locale.ROOT);
            if (!ChartSavedService.HEX.matcher(color).matches()) err.add("The colour must look like #2563eb.");
            step.put("color", color);
            isCondition.put(id, op.condition);
            if (!err.isEmpty()) se.put(i, err);
        }
        if (!anyPlot && se.isEmpty()) errors.add("Tick \"Draw\" on at least one step so the indicator shows on the chart.");
        return new Checked(def, se, errors);
    }

    private static String argName(Op op, int k) {
        return switch (op.name) {
            case "stochrsi" -> new String[]{"input", "RSI period", "Stoch period", "%K smoothing", "%D smoothing"}[k];
            case "macd" -> new String[]{"input", "fast period", "slow period", "average period"}[k];
            case "bb" -> new String[]{"input", "period", "width"}[k];
            default -> switch (op.args.get(k)) {
                case PERIOD -> "period";
                case MULT -> "width";
                case CONDITION -> op.args.size() == 1 ? "condition" : (k == 0 ? "first condition" : "second condition");
                default -> op.args.size() == 1 ? "input" : (k == 0 ? "first input" : "second input");
            };
        };
    }

    private static Double number(Object o) {
        if (o instanceof Number n) return n.doubleValue();
        if (o instanceof String s && s.trim().matches("-?[0-9]{1,12}(\\.[0-9]{1,6})?")) return Double.parseDouble(s.trim());
        return null;
    }

    /** Candles to read before the first one shown: enough for every period in the chain to settle. */
    @SuppressWarnings("unchecked")
    public static int warmUp(Map<String, Object> def) {
        int sum = 0;
        for (Map<String, Object> s : (List<Map<String, Object>>) def.get("steps"))
            for (Map<String, Object> a : (List<Map<String, Object>>) s.get("args"))
                if (a.get("num") instanceof Number n && n.doubleValue() >= 1 && !List.of("add", "sub", "mul", "div", "min", "max", "gt", "lt", "cross_above", "cross_below").contains(s.get("op")))
                    sum += n.intValue();
        return Math.max(300, Math.min(4000, 10 * sum));
    }

    // ── Working out ──────────────────────────────────────────────────────────

    /** Every step's series, by step id, aligned bar for bar with {@code bars}. The definition must be checked. */
    @SuppressWarnings("unchecked")
    public static Map<String, double[]> compute(Map<String, Object> def, List<ChartBar> bars) {
        int n = bars.size();
        double[] o = new double[n], h = new double[n], l = new double[n], c = new double[n], v = new double[n];
        for (int i = 0; i < n; i++) {
            ChartBar b = bars.get(i);
            o[i] = b.open(); h[i] = b.high(); l[i] = b.low(); c[i] = b.close(); v[i] = b.volume();
        }
        Map<String, double[]> src = new HashMap<>();
        src.put("open", o); src.put("high", h); src.put("low", l); src.put("close", c); src.put("volume", v);
        double[] hl2 = new double[n], hlc3 = new double[n], ohlc4 = new double[n];
        for (int i = 0; i < n; i++) { hl2[i] = (h[i] + l[i]) / 2; hlc3[i] = (h[i] + l[i] + c[i]) / 3; ohlc4[i] = (o[i] + h[i] + l[i] + c[i]) / 4; }
        src.put("hl2", hl2); src.put("hlc3", hlc3); src.put("ohlc4", ohlc4);

        Map<String, double[]> out = new LinkedHashMap<>();
        for (Map<String, Object> s : (List<Map<String, Object>>) def.get("steps")) {
            List<Map<String, Object>> a = (List<Map<String, Object>>) s.get("args");
            Function<Integer, double[]> series = k -> {
                Map<String, Object> x = a.get(k);
                if (x.get("src") != null) return src.get(x.get("src").toString());
                if (x.get("step") != null) return out.get(x.get("step").toString());
                double[] f = new double[n];
                Arrays.fill(f, ((Number) x.get("num")).doubleValue());
                return f;
            };
            Function<Integer, Integer> p = k -> ((Number) a.get(k).get("num")).intValue();
            String outName = (String) s.get("out");
            double[] r = switch ((String) s.get("op")) {
                case "sma" -> ScanIndicators.sma(series.apply(0), p.apply(1));
                case "ema" -> ScanIndicators.ema(series.apply(0), p.apply(1));
                case "rma" -> ScanIndicators.rma(series.apply(0), p.apply(1));
                case "wma" -> ScanIndicators.wma(series.apply(0), p.apply(1));
                case "rsi" -> onTail(series.apply(0), x -> ScanIndicators.rsi(x, p.apply(1)));
                case "stochrsi" -> onTail(series.apply(0), x -> ScanIndicators.stochasticRsi(x, p.apply(1), p.apply(2), p.apply(3), p.apply(4))["d".equals(outName) ? 1 : 0]);
                case "macd" -> ScanIndicators.macd(series.apply(0), p.apply(1), p.apply(2), p.apply(3))[List.of("macd", "average", "histogram").indexOf(outName)];
                case "atr" -> ScanIndicators.atr(h, l, c, p.apply(0));
                case "bb" -> ScanIndicators.bollinger(series.apply(0), p.apply(1), ((Number) a.get(2).get("num")).doubleValue())[List.of("upper", "middle", "lower").indexOf(outName)];
                case "highest" -> ScanIndicators.highest(series.apply(0), p.apply(1));
                case "lowest" -> ScanIndicators.lowest(series.apply(0), p.apply(1));
                case "change" -> ScanIndicators.change(series.apply(0), p.apply(1));
                case "roc" -> ScanIndicators.roc(series.apply(0), p.apply(1));
                case "avgvol" -> ScanIndicators.sma(v, p.apply(0));
                case "add" -> each(series.apply(0), series.apply(1), Double::sum);
                case "sub" -> each(series.apply(0), series.apply(1), (x, y) -> x - y);
                case "mul" -> each(series.apply(0), series.apply(1), (x, y) -> x * y);
                case "div" -> each(series.apply(0), series.apply(1), (x, y) -> y == 0 ? Double.NaN : x / y);
                case "min" -> each(series.apply(0), series.apply(1), Math::min);
                case "max" -> each(series.apply(0), series.apply(1), Math::max);
                case "abs" -> each(series.apply(0), series.apply(0), (x, y) -> Math.abs(x));
                case "gt" -> each(series.apply(0), series.apply(1), (x, y) -> x > y ? 1 : 0);
                case "lt" -> each(series.apply(0), series.apply(1), (x, y) -> x < y ? 1 : 0);
                case "cross_above" -> cross(series.apply(0), series.apply(1), true);
                case "cross_below" -> cross(series.apply(0), series.apply(1), false);
                case "and" -> each(series.apply(0), series.apply(1), (x, y) -> x == 1 && y == 1 ? 1 : 0);
                case "or" -> or(series.apply(0), series.apply(1));
                case "not" -> each(series.apply(0), series.apply(0), (x, y) -> x == 1 ? 0 : 1);
                default -> throw new IllegalStateException("unchecked block " + s.get("op"));
            };
            out.put((String) s.get("id"), r);
        }
        return out;
    }

    private interface Bin { double of(double x, double y); }

    /** Value by value; unknown in, unknown out. */
    private static double[] each(double[] a, double[] b, Bin f) {
        double[] r = new double[a.length];
        for (int i = 0; i < a.length; i++) r[i] = Double.isNaN(a[i]) || Double.isNaN(b[i]) ? Double.NaN : f.of(a[i], b[i]);
        return r;
    }

    /** OR is met when either side is met, even if the other is not known yet. */
    private static double[] or(double[] a, double[] b) {
        double[] r = new double[a.length];
        for (int i = 0; i < a.length; i++)
            r[i] = a[i] == 1 || b[i] == 1 ? 1 : Double.isNaN(a[i]) || Double.isNaN(b[i]) ? Double.NaN : 0;
        return r;
    }

    /**
     * Crosses above: above now (a &gt; b) and at or below on the candle before (a &lt;= b). Touching is
     * not crossing: equal now is not above. Unknown when either candle is unknown. Crosses below mirrors it.
     */
    static double[] cross(double[] a, double[] b, boolean above) {
        double[] r = new double[a.length];
        Arrays.fill(r, Double.NaN);
        for (int i = 1; i < a.length; i++) {
            if (Double.isNaN(a[i]) || Double.isNaN(b[i]) || Double.isNaN(a[i - 1]) || Double.isNaN(b[i - 1])) continue;
            r[i] = above ? (a[i] > b[i] && a[i - 1] <= b[i - 1] ? 1 : 0) : (a[i] < b[i] && a[i - 1] >= b[i - 1] ? 1 : 0);
        }
        return r;
    }

    /** Runs a function that cannot start on unknown values (RSI) on the part after any leading unknowns. */
    private static double[] onTail(double[] x, Function<double[], double[]> f) {
        int s = 0;
        while (s < x.length && Double.isNaN(x[s])) s++;
        double[] out = new double[x.length];
        Arrays.fill(out, Double.NaN);
        if (s >= x.length) return out;
        double[] r = f.apply(Arrays.copyOfRange(x, s, x.length));
        System.arraycopy(r, 0, out, s, r.length);
        return out;
    }
}
