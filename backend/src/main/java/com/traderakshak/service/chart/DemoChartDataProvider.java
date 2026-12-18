package com.traderakshak.service.chart;

import org.springframework.stereotype.Component;

import java.time.*;
import java.time.temporal.TemporalAdjusters;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.random.RandomGenerator;

/**
 * Demo prices for 20 stocks: NOT real market prices. Every answer of the chart API that comes from
 * here says "Demo data". Each stock is a seeded random walk from 3 January 2005, one bar per weekday
 * (NSE holidays are not modelled), with 375 one-minute bars per day from 09:15 to 15:30.
 *
 * <p>The same symbol, day and minute always give the same price, so pages loaded at different times
 * fit together and nothing on a past bar changes. The day's open and close are fixed first; the
 * minutes are a bridge from that open to that close, and the day's high and low are the highest and
 * lowest minute. So 1m, 5m, 15m, 1H, 1D, 1W and 1M always agree with each other.
 */
@Component
public class DemoChartDataProvider implements ChartDataProvider {

    static final LocalDate START = LocalDate.of(2005, 1, 3);
    static final LocalTime OPEN = LocalTime.of(9, 15);
    static final LocalTime CLOSE = LocalTime.of(15, 30);
    static final int MINUTES = 375;
    static final double TICK = 0.05;

    /** symbol, name, price on START, daily volatility, daily drift, average daily volume */
    record Spec(String symbol, String name, double start, double sigma, double drift, long volume) {}

    static final List<Spec> SPECS = List.of(
        new Spec("RELIANCE", "Reliance Industries", 180, 0.018, 0.00045, 9_000_000),
        new Spec("TCS", "Tata Consultancy Services", 320, 0.016, 0.00040, 3_000_000),
        new Spec("HDFCBANK", "HDFC Bank", 110, 0.015, 0.00042, 12_000_000),
        new Spec("INFY", "Infosys", 260, 0.017, 0.00036, 6_000_000),
        new Spec("ICICIBANK", "ICICI Bank", 75, 0.021, 0.00044, 14_000_000),
        new Spec("SBIN", "State Bank of India", 70, 0.022, 0.00038, 18_000_000),
        new Spec("ITC", "ITC", 45, 0.014, 0.00035, 15_000_000),
        new Spec("LT", "Larsen & Toubro", 280, 0.019, 0.00043, 2_000_000),
        new Spec("AXISBANK", "Axis Bank", 60, 0.023, 0.00041, 10_000_000),
        new Spec("KOTAKBANK", "Kotak Mahindra Bank", 90, 0.019, 0.00042, 5_000_000),
        new Spec("HINDUNILVR", "Hindustan Unilever", 150, 0.013, 0.00038, 1_500_000),
        new Spec("BHARTIARTL", "Bharti Airtel", 85, 0.020, 0.00045, 7_000_000),
        new Spec("MARUTI", "Maruti Suzuki India", 900, 0.018, 0.00046, 500_000),
        new Spec("SUNPHARMA", "Sun Pharmaceutical", 110, 0.018, 0.00040, 3_000_000),
        new Spec("TATASTEEL", "Tata Steel", 25, 0.026, 0.00035, 30_000_000),
        new Spec("WIPRO", "Wipro", 95, 0.018, 0.00025, 8_000_000),
        new Spec("ASIANPAINT", "Asian Paints", 120, 0.016, 0.00048, 1_200_000),
        new Spec("TITAN", "Titan Company", 60, 0.020, 0.00055, 1_500_000),
        new Spec("NTPC", "NTPC", 55, 0.016, 0.00030, 15_000_000),
        new Spec("YESBANK", "Yes Bank", 12, 0.030, 0.00010, 60_000_000));

    private static final Map<String, Spec> BY_SYMBOL = new LinkedHashMap<>();
    static { SPECS.forEach(s -> BY_SYMBOL.put(s.symbol(), s)); }

    @Override public String id() { return "demo"; }
    @Override public String label() { return "Demo data (not real prices)"; }
    @Override public boolean demo() { return true; }

    @Override
    public List<ChartSymbol> symbols() {
        return SPECS.stream().map(s -> new ChartSymbol(s.symbol(), s.name(), "NSE")).toList();
    }

    // ── Daily series ─────────────────────────────────────────────────────────

    /** Every weekday from START to {@code through}, whole days. */
    record Daily(LocalDate through, LocalDate[] days, double[] o, double[] h, double[] l, double[] c, long[] v) {}

    private final Map<String, Daily> daily = new ConcurrentHashMap<>();

    Daily daily(Spec s, LocalDate through) {
        return daily.compute(s.symbol(), (k, old) -> old != null && !old.through().isBefore(through) ? old : build(s, through));
    }

    static Daily build(Spec s, LocalDate through) {
        List<LocalDate> days = new ArrayList<>();
        for (LocalDate d = START; !d.isAfter(through); d = d.plusDays(1)) if (weekday(d)) days.add(d);
        int n = days.size();
        double[] o = new double[n], h = new double[n], l = new double[n], c = new double[n];
        long[] v = new long[n];
        RandomGenerator r = new SplittableRandom(seed(s.symbol()));
        double prev = s.start();
        for (int i = 0; i < n; i++) {
            double open = tick(Math.max(TICK, prev * Math.exp(r.nextGaussian() * s.sigma() * 0.3)));
            double close = tick(Math.max(TICK, prev * Math.exp(s.drift() + r.nextGaussian() * s.sigma())));
            long vol = Math.max(1000, Math.round(s.volume() * Math.exp(r.nextGaussian() * 0.35)));
            Minutes m = minutes(s, days.get(i), open, close, vol);
            o[i] = open; c[i] = close; v[i] = vol;
            h[i] = Arrays.stream(m.h).max().orElse(Math.max(open, close));
            l[i] = Arrays.stream(m.l).min().orElse(Math.min(open, close));
            prev = close;
        }
        return new Daily(through, days.toArray(LocalDate[]::new), o, h, l, c, v);
    }

    /** The 375 minutes of one day: a bridge from the day's open to its close. */
    record Minutes(double[] o, double[] h, double[] l, double[] c, long[] v) {}

    static Minutes minutes(Spec s, LocalDate day, double open, double close, long dayVolume) {
        RandomGenerator r = new SplittableRandom(seed(s.symbol()) ^ (day.toEpochDay() * 0xBF58476D1CE4E5B9L));
        int n = MINUTES;
        double step = open * s.sigma() / Math.sqrt(n);
        double[] w = new double[n + 1];
        for (int i = 1; i <= n; i++) w[i] = w[i - 1] + r.nextGaussian() * step;
        double[] p = new double[n + 1];
        for (int i = 0; i <= n; i++) p[i] = tick(Math.max(TICK, open + (close - open) * i / n + (w[i] - w[n] * i / n)));
        p[0] = open;
        p[n] = close;
        double[] mo = new double[n], mh = new double[n], ml = new double[n], mc = new double[n];
        double[] weight = new double[n];
        double total = 0;
        for (int i = 0; i < n; i++) {
            mo[i] = p[i];
            mc[i] = p[i + 1];
            mh[i] = tick(Math.max(mo[i], mc[i]) + Math.abs(r.nextGaussian()) * step * 0.4);
            ml[i] = tick(Math.max(TICK, Math.min(mo[i], mc[i]) - Math.abs(r.nextGaussian()) * step * 0.4));
            if (ml[i] > Math.min(mo[i], mc[i])) ml[i] = Math.min(mo[i], mc[i]);
            double x = (i - n / 2.0) / (n / 2.0);
            weight[i] = (1 + 1.5 * x * x) * Math.exp(r.nextGaussian() * 0.3);
            total += weight[i];
        }
        long[] mv = new long[n];
        long used = 0;
        for (int i = 0; i < n - 1; i++) { mv[i] = (long) Math.floor(dayVolume * weight[i] / total); used += mv[i]; }
        mv[n - 1] = Math.max(0, dayVolume - used);
        return new Minutes(mo, mh, ml, mc, mv);
    }

    // ── Bars ─────────────────────────────────────────────────────────────────

    @Override
    public Page bars(String symbol, ChartTimeframe tf, LocalDateTime before, LocalDateTime until, int limit) {
        Spec s = BY_SYMBOL.get(symbol == null ? "" : symbol.trim().toUpperCase(Locale.ROOT));
        if (s == null) return null;
        if (until.toLocalDate().isBefore(START)) return new Page(List.of(), false, false);
        Daily d = daily(s, until.toLocalDate());
        return tf.intraday() ? intraday(s, d, tf.minutes, before, until, limit) : dailyBars(s, d, tf, before, until, limit);
    }

    /** One day as a daily bar from the minutes closed by {@code until}; null when none is. */
    private ChartBar dayBar(Spec s, Daily d, int i, LocalDateTime until) {
        LocalDate day = d.days()[i];
        int closed = closedMinutes(day, until);
        if (closed == 0) return null;
        if (closed == MINUTES) return new ChartBar(day.atStartOfDay(), d.o()[i], d.h()[i], d.l()[i], d.c()[i], d.v()[i]);
        Minutes m = minutes(s, day, d.o()[i], d.c()[i], d.v()[i]);
        double hi = Double.NEGATIVE_INFINITY, lo = Double.POSITIVE_INFINITY;
        long vol = 0;
        for (int k = 0; k < closed; k++) { hi = Math.max(hi, m.h[k]); lo = Math.min(lo, m.l[k]); vol += m.v[k]; }
        return new ChartBar(day.atStartOfDay(), m.o[0], hi, lo, m.c[closed - 1], vol);
    }

    /** How many of the day's minutes have ended by {@code until}: 0 to 375. */
    static int closedMinutes(LocalDate day, LocalDateTime until) {
        LocalDateTime open = day.atTime(OPEN);
        if (!until.isAfter(open)) return 0;
        long mins = Duration.between(open, until).toMinutes();
        return (int) Math.min(MINUTES, mins);
    }

    private Page dailyBars(Spec s, Daily d, ChartTimeframe tf, LocalDateTime before, LocalDateTime until, int limit) {
        List<ChartBar> all = new ArrayList<>();
        List<Boolean> partial = new ArrayList<>();
        int n = d.days().length;
        ChartBar cur = null;
        Object curKey = null;
        LocalDate curLast = null;
        for (int i = 0; i < n; i++) {
            LocalDate day = d.days()[i];
            ChartBar b = dayBar(s, d, i, until);
            if (b == null) break;
            boolean dayDone = closedMinutes(day, until) == MINUTES;
            if (tf == ChartTimeframe.D1) { all.add(b); partial.add(!dayDone); continue; }
            Object key = tf == ChartTimeframe.W1 ? day.with(DayOfWeek.MONDAY) : YearMonth.from(day);
            if (!key.equals(curKey)) {
                if (cur != null) { all.add(cur); partial.add(periodOpen(tf, curLast, until)); }
                cur = b; curKey = key;
            } else {
                cur = new ChartBar(cur.start(), cur.open(), Math.max(cur.high(), b.high()), Math.min(cur.low(), b.low()), b.close(), cur.volume() + b.volume());
            }
            curLast = day;
        }
        if (cur != null) { all.add(cur); partial.add(periodOpen(tf, curLast, until)); }
        int end = 0;
        while (end < all.size() && all.get(end).start().isBefore(before)) end++;
        int from = Math.max(0, end - limit);
        List<ChartBar> page = new ArrayList<>(all.subList(from, end));
        boolean lastPartial = end > 0 && end == all.size() && partial.get(end - 1);
        return new Page(page, from > 0, lastPartial);
    }

    /** A week or month is still in progress until its last weekday's close. */
    static boolean periodOpen(ChartTimeframe tf, LocalDate anyDay, LocalDateTime until) {
        LocalDate last = tf == ChartTimeframe.W1 ? anyDay.with(DayOfWeek.FRIDAY)
            : anyDay.with(TemporalAdjusters.lastDayOfMonth());
        while (!weekday(last)) last = last.minusDays(1);
        return until.isBefore(last.atTime(CLOSE));
    }

    private Page intraday(Spec s, Daily d, int k, LocalDateTime before, LocalDateTime until, int limit) {
        LinkedList<ChartBar> out = new LinkedList<>();
        boolean lastPartial = false, first = true, hasMore = false;
        int i = Arrays.binarySearch(d.days(), before.toLocalDate());
        if (i < 0) i = -i - 2;                         // the last day on or before
        for (; i >= 0; i--) {
            LocalDate day = d.days()[i];
            int closed = closedMinutes(day, until);
            if (closed == 0) continue;
            Minutes m = minutes(s, day, d.o()[i], d.c()[i], d.v()[i]);
            List<ChartBar> buckets = new ArrayList<>();
            List<Boolean> part = new ArrayList<>();
            for (int b0 = 0; b0 < closed; b0 += k) {
                int b1 = Math.min(Math.min(b0 + k, MINUTES), closed);
                double hi = Double.NEGATIVE_INFINITY, lo = Double.POSITIVE_INFINITY;
                long vol = 0;
                for (int x = b0; x < b1; x++) { hi = Math.max(hi, m.h[x]); lo = Math.min(lo, m.l[x]); vol += m.v[x]; }
                LocalDateTime start = day.atTime(OPEN).plusMinutes(b0);
                if (!start.isBefore(before)) break;
                buckets.add(new ChartBar(start, m.o[b0], hi, lo, m.c[b1 - 1], vol));
                part.add(b1 < Math.min(b0 + k, MINUTES));
            }
            if (first && !buckets.isEmpty()) {
                lastPartial = part.get(part.size() - 1);
                first = false;
            }
            for (int x = buckets.size() - 1; x >= 0; x--) {
                if (out.size() >= limit) { hasMore = true; break; }
                out.addFirst(buckets.get(x));
            }
            if (hasMore) break;
            if (out.size() >= limit) { hasMore = i > 0; break; }
        }
        return new Page(new ArrayList<>(out), hasMore, lastPartial);
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    static boolean weekday(LocalDate d) { return d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY; }

    static double tick(double p) { return Math.round(Math.round(p / TICK) * TICK * 100) / 100.0; }

    static long seed(String symbol) {
        long h = 1125899906842597L;
        for (char ch : symbol.toCharArray()) h = 31 * h + ch;
        h ^= h >>> 33; h *= 0xff51afd7ed558ccdL; h ^= h >>> 33;
        return h;
    }
}
