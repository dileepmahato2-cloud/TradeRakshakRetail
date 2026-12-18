package com.traderakshak.service.chart;

import com.traderakshak.service.chart.ChartDataProvider.ChartBar;
import com.traderakshak.service.scanner.ScanIndicators;

import java.util.*;

/**
 * The indicators the Chart draws. Every value comes from {@link ScanIndicators}, the app's one formula
 * source (checked against TA-Lib); this class only reads the chart's indicator list and lays the
 * series out for the screen.
 *
 * <p>An indicator is written {@code name:param:param}, for example {@code ema:20}, {@code bb:20:2},
 * {@code macd:12:26:9}. Anything else is refused with a message; nothing a user types is run.
 */
public final class ChartIndicators {

    private ChartIndicators() {}

    public static final int MAX_INDICATORS = 10;
    public static final int MAX_PERIOD = 400;

    /** One indicator as the screen asked for it. {@code pane} is "price" (drawn over the candles) or its own pane. */
    public record Spec(String key, String kind, double[] p, String pane, String label, List<String> lines) {
        int longest() {
            int m = 1;
            for (double v : p) m = Math.max(m, (int) Math.ceil(v));
            return switch (kind) {
                case "macd" -> (int) (p[1] + p[2]);
                case "stochrsi" -> (int) (p[0] + p[1] + p[2] + p[3]);
                default -> m;
            };
        }
    }

    private record Kind(String name, String pane, int params, double[] defaults, String label, List<String> lines) {}

    private static final Map<String, Kind> KINDS = new LinkedHashMap<>();
    static {
        add(new Kind("sma", "price", 1, new double[]{20}, "SMA", List.of("value")));
        add(new Kind("ema", "price", 1, new double[]{20}, "EMA", List.of("value")));
        add(new Kind("bb", "price", 2, new double[]{20, 2}, "BB", List.of("upper", "middle", "lower")));
        add(new Kind("vwap", "price", 0, new double[]{}, "VWAP", List.of("value")));
        add(new Kind("rsi", "rsi", 1, new double[]{14}, "RSI", List.of("value")));
        add(new Kind("stochrsi", "stochrsi", 4, new double[]{14, 14, 3, 3}, "Stoch RSI", List.of("k", "d")));
        add(new Kind("macd", "macd", 3, new double[]{12, 26, 9}, "MACD", List.of("macd", "average", "histogram")));
        add(new Kind("atr", "atr", 1, new double[]{14}, "ATR", List.of("value")));
    }
    private static void add(Kind k) { KINDS.put(k.name, k); }

    /** The list the screen offers: name, label, pane, default parameters. */
    public static List<Map<String, Object>> catalogue() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Kind k : KINDS.values())
            out.add(Map.of("kind", k.name, "label", k.label, "pane", k.pane,
                "defaults", Arrays.stream(k.defaults).boxed().toList(), "lines", k.lines));
        return out;
    }

    /** Reads "ema:20,bb:20:2,rsi:14". Refuses unknown names, wrong counts and out-of-range numbers. */
    public static List<Spec> parse(String list, boolean intraday) {
        List<Spec> out = new ArrayList<>();
        if (list == null || list.isBlank()) return out;
        Set<String> seen = new HashSet<>();
        for (String raw : list.split(",")) {
            String t = raw.trim().toLowerCase(Locale.ROOT);
            if (t.isEmpty()) continue;
            if (!t.matches("[a-z]{2,10}(:[0-9]{1,3}(\\.[0-9]{1,2})?){0,4}"))
                throw new IllegalArgumentException("\"" + raw.trim() + "\" is not an indicator this chart knows.");
            String[] part = t.split(":");
            Kind k = KINDS.get(part[0]);
            if (k == null) throw new IllegalArgumentException("\"" + part[0] + "\" is not an indicator this chart knows.");
            double[] p = part.length == 1 ? k.defaults.clone() : new double[part.length - 1];
            if (part.length > 1) {
                if (part.length - 1 != k.params)
                    throw new IllegalArgumentException(k.label + " takes " + k.params + " number" + (k.params == 1 ? "" : "s") + ".");
                for (int i = 1; i < part.length; i++) p[i - 1] = Double.parseDouble(part[i]);
            }
            check(k, p);
            if ("vwap".equals(k.name) && !intraday)
                throw new IllegalArgumentException("VWAP starts again each day, so it needs an intraday timeframe (1m to 1H).");
            String key = k.name + (p.length == 0 ? "" : ":" + join(p, ":"));
            if (!seen.add(key)) continue;
            if (out.size() >= MAX_INDICATORS)
                throw new IllegalArgumentException("A chart shows at most " + MAX_INDICATORS + " indicators.");
            String label = k.label + (p.length == 0 ? "" : " " + join(p, ", "));
            out.add(new Spec(key, k.name, p, k.pane, label, k.lines));
        }
        return out;
    }

    private static void check(Kind k, double[] p) {
        for (int i = 0; i < p.length; i++) {
            boolean mult = "bb".equals(k.name) && i == 1;
            if (mult) {
                if (p[i] < 0.5 || p[i] > 5) throw new IllegalArgumentException("The BB width must be between 0.5 and 5.");
            } else if (p[i] != Math.floor(p[i]) || p[i] < 1 || p[i] > MAX_PERIOD) {
                throw new IllegalArgumentException(k.label + " periods must be whole numbers from 1 to " + MAX_PERIOD + ".");
            }
        }
        if ("bb".equals(k.name) && p[0] < 2) throw new IllegalArgumentException("BB needs a period of at least 2.");
        if ("macd".equals(k.name) && p[0] >= p[1]) throw new IllegalArgumentException("The MACD fast period must be shorter than the slow one.");
    }

    private static String join(double[] p, String sep) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < p.length; i++) {
            if (i > 0) b.append(sep);
            b.append(p[i] == Math.floor(p[i]) ? String.valueOf((long) p[i]) : String.valueOf(p[i]));
        }
        return b.toString();
    }

    /** Bars to read before the first one shown, so averages have settled by then. */
    public static int warmUp(List<Spec> specs) {
        int m = 0;
        for (Spec s : specs) m = Math.max(m, s.longest());
        return Math.max(300, Math.min(4000, 10 * m));
    }

    /** Every line of every indicator, aligned bar for bar with {@code bars}. NaN where not yet known. */
    public static Map<String, Map<String, double[]>> compute(List<Spec> specs, List<ChartBar> bars) {
        int n = bars.size();
        double[] h = new double[n], l = new double[n], c = new double[n], v = new double[n];
        long[] day = new long[n];
        for (int i = 0; i < n; i++) {
            ChartBar b = bars.get(i);
            h[i] = b.high(); l[i] = b.low(); c[i] = b.close(); v[i] = b.volume();
            day[i] = b.start().toLocalDate().toEpochDay();
        }
        Map<String, Map<String, double[]>> out = new LinkedHashMap<>();
        for (Spec s : specs) {
            double[] p = s.p();
            Map<String, double[]> lines = new LinkedHashMap<>();
            switch (s.kind()) {
                case "sma" -> lines.put("value", ScanIndicators.sma(c, (int) p[0]));
                case "ema" -> lines.put("value", ScanIndicators.ema(c, (int) p[0]));
                case "bb" -> {
                    double[][] r = ScanIndicators.bollinger(c, (int) p[0], p[1]);
                    lines.put("upper", r[0]); lines.put("middle", r[1]); lines.put("lower", r[2]);
                }
                case "vwap" -> lines.put("value", ScanIndicators.vwap(h, l, c, v, day));
                case "rsi" -> lines.put("value", ScanIndicators.rsi(c, (int) p[0]));
                case "stochrsi" -> {
                    double[][] r = ScanIndicators.stochasticRsi(c, (int) p[0], (int) p[1], (int) p[2], (int) p[3]);
                    lines.put("k", r[0]); lines.put("d", r[1]);
                }
                case "macd" -> {
                    double[][] r = ScanIndicators.macd(c, (int) p[0], (int) p[1], (int) p[2]);
                    lines.put("macd", r[0]); lines.put("average", r[1]); lines.put("histogram", r[2]);
                }
                case "atr" -> lines.put("value", ScanIndicators.atr(h, l, c, (int) p[0]));
                default -> throw new IllegalStateException("unknown indicator " + s.kind());
            }
            out.put(s.key(), lines);
        }
        return out;
    }
}
