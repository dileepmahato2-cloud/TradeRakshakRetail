package com.traderakshak.service.chart;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.traderakshak.service.chart.ChartDataProvider.ChartBar;
import com.traderakshak.service.qsw.QswRules;
import com.traderakshak.service.scanner.ScanIndicators;

import java.util.*;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A Qualified Stocks strategy on the chart (Chart, phase 5). Pure.
 *
 * <p>A strategy's rules name the columns of an uploaded file ("RSI 14", "Close", "Change %"). On the
 * chart each column the chart can work out from candles becomes a series, computed only with
 * {@link ScanIndicators}; every candle then becomes one row and is judged by {@link QswRules#evaluate},
 * the same engine the Qualified Stocks table uses. "Crosses" compares a candle with the one before it
 * (in the table it compares an upload with the previous upload). A column the chart cannot work out is
 * reported by name; the person then ignores the rules that use it or cancels.
 */
public final class ChartStrategies {

    private ChartStrategies() {}

    static final int MAX_PERIOD = 400;
    private static final Pattern TAIL = Pattern.compile("^([a-z%]+?)(\\d{1,3})?$");

    /** A column the chart can calculate, or why not. */
    public record Column(String name, Function<Inputs, double[]> calc, String reason) {
        public boolean ok() { return calc != null; }
    }

    /** The candle arrays every column is calculated from. */
    public record Inputs(double[] o, double[] h, double[] l, double[] c, double[] v, long[] day) {
        static Inputs of(List<ChartBar> bars) {
            int n = bars.size();
            double[] o = new double[n], h = new double[n], l = new double[n], c = new double[n], v = new double[n];
            long[] day = new long[n];
            for (int i = 0; i < n; i++) {
                ChartBar b = bars.get(i);
                o[i] = b.open(); h[i] = b.high(); l[i] = b.low(); c[i] = b.close(); v[i] = b.volume();
                day[i] = b.start().toLocalDate().toEpochDay();
            }
            return new Inputs(o, h, l, c, v, day);
        }
    }

    /** "RSI (14)" -> "rsi14", "% Change" -> "%change". */
    static String norm(String name) { return name == null ? "" : name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9%]", ""); }

    /** How the chart calculates a column of this name on this timeframe, or why it cannot. */
    public static Column column(String name, ChartTimeframe tf) {
        String k = norm(name);
        Function<Inputs, double[]> f = switch (k) {
            case "open" -> in -> in.o;
            case "high" -> in -> in.h;
            case "low" -> in -> in.l;
            case "close", "ltp", "last", "lastprice", "price", "closeprice", "cmp", "currentprice" -> in -> in.c;
            case "volume", "vol", "totalvolume" -> in -> in.v;
            case "prevclose", "previousclose", "prevdayclose", "pclose" -> in -> shift(in.c);
            case "change", "chg", "netchange" -> in -> ScanIndicators.change(in.c, 1);
            case "change%", "%change", "pchange", "changepct", "chgpct", "%chg", "chg%", "pctchange", "percentchange", "changepercent" ->
                in -> ScanIndicators.roc(in.c, 1);
            case "vwap" -> tf.intraday() ? in -> ScanIndicators.vwap(in.h, in.l, in.c, in.v, in.day) : null;
            case "macd", "macdline" -> in -> ScanIndicators.macd(in.c, 12, 26, 9)[0];
            case "macdsignal", "macdaverage", "signal" -> in -> ScanIndicators.macd(in.c, 12, 26, 9)[1];
            case "macdhist", "macdhistogram" -> in -> ScanIndicators.macd(in.c, 12, 26, 9)[2];
            case "stochrsi", "stochrsik", "stochrsi%k" -> in -> ScanIndicators.stochasticRsi(in.c, 14, 14, 3, 3)[0];
            case "stochrsid", "stochrsi%d" -> in -> ScanIndicators.stochasticRsi(in.c, 14, 14, 3, 3)[1];
            case "bbupper", "bollingerupper", "upperband", "upperbb" -> in -> ScanIndicators.bollinger(in.c, 20, 2)[0];
            case "bbmiddle", "bollingermiddle", "middleband", "middlebb" -> in -> ScanIndicators.bollinger(in.c, 20, 2)[1];
            case "bblower", "bollingerlower", "lowerband", "lowerbb" -> in -> ScanIndicators.bollinger(in.c, 20, 2)[2];
            case "52weekhigh", "52whigh", "high52w", "52wkhigh" -> "1D".equals(tf.code) ? in -> ScanIndicators.highest(in.h, 252) : null;
            case "52weeklow", "52wlow", "low52w", "52wklow" -> "1D".equals(tf.code) ? in -> ScanIndicators.lowest(in.l, 252) : null;
            default -> withPeriod(k);
        };
        if (f != null) return new Column(name, f, null);
        String why = k.equals("vwap") ? "VWAP needs an intraday timeframe (1m to 1H)."
            : k.startsWith("52w") || k.contains("52w") ? "A 52-week value is worked out on the 1D chart only."
            : "The chart cannot work this column out from candles (it may come from outside data, such as a sector or news).";
        return new Column(name, null, why);
    }

    /** RSI 14, EMA 20, SMA 50, WMA 10, MA 200, ATR 14, Avg volume 20, ROC 10: a name and a period. */
    private static Function<Inputs, double[]> withPeriod(String k) {
        Matcher m = TAIL.matcher(k);
        if (!m.matches()) return null;
        String base = m.group(1);
        Integer p = m.group(2) == null ? null : Integer.valueOf(m.group(2));
        if (p != null && (p < 1 || p > MAX_PERIOD)) return null;
        return switch (base) {
            case "rsi" -> in -> ScanIndicators.rsi(in.c, p == null ? 14 : p);
            case "atr" -> in -> ScanIndicators.atr(in.h, in.l, in.c, p == null ? 14 : p);
            case "ema" -> p == null ? null : in -> ScanIndicators.ema(in.c, p);
            case "sma", "ma", "dma" -> p == null ? null : in -> ScanIndicators.sma(in.c, p);
            case "wma" -> p == null ? null : in -> ScanIndicators.wma(in.c, p);
            case "roc" -> p == null ? null : in -> ScanIndicators.roc(in.c, p);
            case "avgvolume", "averagevolume", "volumeavg", "avgvol", "volavg", "volumesma" -> in -> ScanIndicators.sma(in.v, p == null ? 20 : p);
            default -> null;
        };
    }

    private static double[] shift(double[] x) {
        double[] out = new double[x.length];
        Arrays.fill(out, Double.NaN);
        for (int i = 1; i < x.length; i++) out[i] = x[i - 1];
        return out;
    }

    /** Candles of warm-up needed so the longest period has settled. */
    public static int warmUp(Collection<String> columns) {
        int longest = 26;
        for (String c : columns) {
            Matcher m = TAIL.matcher(norm(c));
            if (m.matches() && m.group(2) != null) longest = Math.max(longest, Math.min(MAX_PERIOD, Integer.parseInt(m.group(2))));
            if (norm(c).contains("52w")) longest = Math.max(longest, 252);
        }
        return Math.max(300, Math.min(4000, longest * 10));
    }

    // ── Ignoring rules ───────────────────────────────────────────────────────

    /** A copy of the rule tree without the rules that use any of {@code drop} (on either side). */
    public static ObjectNode without(JsonNode group, Set<String> drop) {
        ObjectNode out = JsonNodeFactory.instance.objectNode();
        if (group == null || group.isNull() || group.isMissingNode()) { out.put("type", "group"); out.put("op", "AND"); out.putArray("items"); return out; }
        group.fields().forEachRemaining(e -> { if (!"items".equals(e.getKey())) out.set(e.getKey(), e.getValue().deepCopy()); });
        ArrayNode items = out.putArray("items");
        for (JsonNode it : group.path("items")) {
            if ("group".equals(it.path("type").asText())) items.add(without(it, drop));
            else if (!usesAny(it, drop)) items.add(it.deepCopy());
        }
        return out;
    }

    private static boolean usesAny(JsonNode rule, Set<String> drop) {
        if (drop.contains(rule.path("column").asText())) return true;
        for (String k : List.of("value", "value2"))
            if ("column".equals(rule.path(k).path("kind").asText()) && drop.contains(rule.path(k).path("column").asText())) return true;
        return false;
    }

    /** True when a tree holds at least one rule. */
    public static boolean hasRules(JsonNode group) { return !QswRules.columns(group).isEmpty(); }

    // ── Judging every candle ─────────────────────────────────────────────────

    /** One candle's row: column name -> value, null where not known yet (warm-up). */
    public static Map<String, Object> row(Map<String, double[]> cols, int i) {
        Map<String, Object> r = new LinkedHashMap<>();
        cols.forEach((name, arr) -> r.put(name, i >= 0 && i < arr.length && Double.isFinite(arr[i]) ? arr[i] : null));
        return r;
    }

    /** The strategy on one candle, as the table would judge a row: base filter first, then the rules. */
    public static QswRules.Outcome judge(JsonNode base, JsonNode rules, Map<String, double[]> cols, int i) {
        Map<String, Object> row = row(cols, i), prev = i > 0 ? row(cols, i - 1) : null;
        QswRules.Outcome b = QswRules.evaluate(base, row, prev);
        if (!b.passed()) return new QswRules.Outcome(false, List.of(), b.missing(), b.noHistory());
        QswRules.Outcome o = QswRules.evaluate(rules, row, prev);
        List<String> matched = new ArrayList<>(b.matched());
        matched.addAll(o.matched());
        return new QswRules.Outcome(o.passed(), matched, b.missing() || o.missing(), b.noHistory() || o.noHistory());
    }

    /** Every column of the strategy calculated on the bars (only columns the chart can work out). */
    public static Map<String, double[]> calculate(Collection<Column> columns, List<ChartBar> bars) {
        Inputs in = Inputs.of(bars);
        Map<String, double[]> out = new LinkedHashMap<>();
        for (Column c : columns) if (c.ok()) out.put(c.name(), c.calc().apply(in));
        return out;
    }
}
