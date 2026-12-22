package com.traderakshak.service.mhc;

import java.time.LocalDate;
import java.time.temporal.IsoFields;
import java.util.*;

/**
 * Support and resistance (docs/04 "Support and resistance", docs/02 "Support and resistance engine").
 * Pure functions over daily bars in ascending order. Distances are in ATR so one rule set fits every
 * index. A level is shown only when its bucket held at least 70% of the time in at least 30 past tests;
 * that bar is never lowered (the sr_levels table enforces it again with CHECK constraints).
 */
public final class LevelsEngine {

    private LevelsEngine() {}

    public static final int ATR_N = 14, LOOKBACK = 250, SWING_K = 5, HORIZON = 10, TEST_WINDOW = 20, CALIB_STEP = 5;
    public static final int MIN_BARS = 60, FULL_BARS = 250, MIN_TESTS = 30, PER_SIDE = 2;
    public static final double CLUSTER_ATR = 0.5, TOUCH_ATR = 0.25, TARGET_ATR = 1.0, BREAK_ATR = 0.5, MERGE_ATR = 0.5;
    public static final double MIN_HOLD_RATE = 0.70;

    public record Bar(LocalDate date, double open, double high, double low, double close) {}

    /** A candidate level. kind: SWING, PIVOT, PRIOR_WEEK_HIGH/LOW, PRIOR_MONTH_HIGH/LOW. */
    public record Level(String kind, double price, int touches, int lastTouchIndex, String side, String bucket) {
        public String kindGroup() {
            return kind.startsWith("PRIOR_WEEK") ? "PRIOR_WEEK" : kind.startsWith("PRIOR_MONTH") ? "PRIOR_MONTH" : kind;
        }
    }

    /** A shown level: the candidate plus its measured hold rate and number of tests. */
    public record Shown(Level level, double holdRate, int tests, String scope) {}

    // ── Step 0: ATR ──────────────────────────────────────────────────────────────────────────

    /** Wilder ATR(14): the first value is the average of the first 14 true ranges; null before that. */
    public static Double[] atr(List<Bar> bars) {
        Double[] out = new Double[bars.size()];
        double sum = 0, prev = 0;
        for (int i = 0; i < bars.size(); i++) {
            Bar b = bars.get(i);
            double tr = i == 0 ? b.high() - b.low()
                : Math.max(b.high() - b.low(), Math.max(Math.abs(b.high() - bars.get(i - 1).close()), Math.abs(b.low() - bars.get(i - 1).close())));
            if (i < ATR_N) {
                sum += tr;
                if (i == ATR_N - 1) { prev = sum / ATR_N; out[i] = prev; }
            } else {
                prev = (prev * (ATR_N - 1) + tr) / ATR_N;
                out[i] = prev;
            }
        }
        return out;
    }

    // ── Step 1: candidates ───────────────────────────────────────────────────────────────────

    /** Floor pivots from one session: P, R1, S1, R2, S2. */
    public static double[] pivots(double h, double l, double c) {
        double p = (h + l + c) / 3;
        return new double[]{p, 2 * p - l, 2 * p - h, p + (h - l), p - (h - l)};
    }

    /**
     * Candidates from bars[0..end] (end inclusive): confirmed swings of the last 250 bars clustered
     * within 0.5 ATR, the floor pivots of bar `end`, and the last full week's and month's high and low.
     */
    public static List<Level> candidates(List<Bar> bars, int end, double atr) {
        double close = bars.get(end).close();
        int from = Math.max(0, end - LOOKBACK + 1);
        List<double[]> swings = new ArrayList<>();                 // {price, index}
        for (int i = Math.max(from, SWING_K); i <= end - SWING_K; i++) {
            boolean hi = true, lo = true;
            for (int j = i - SWING_K; j <= i + SWING_K; j++) {
                if (j == i) continue;
                if (bars.get(j).high() >= bars.get(i).high()) hi = false;
                if (bars.get(j).low() <= bars.get(i).low()) lo = false;
            }
            if (hi) swings.add(new double[]{bars.get(i).high(), i});
            if (lo) swings.add(new double[]{bars.get(i).low(), i});
        }
        List<Level> out = new ArrayList<>();
        swings.sort(Comparator.comparingDouble(s -> s[0]));
        List<double[]> group = new ArrayList<>();
        for (double[] s : swings) {
            if (!group.isEmpty() && s[0] - mean(group) > CLUSTER_ATR * atr) { out.add(cluster(group, end)); group = new ArrayList<>(); }
            group.add(s);
        }
        if (!group.isEmpty()) out.add(cluster(group, end));
        Bar last = bars.get(end);
        double[] p = pivots(last.high(), last.low(), last.close());
        for (double x : p) out.add(new Level("PIVOT", x, 1, end, null, null));
        out.addAll(priorPeriod(bars, end));
        List<Level> sided = new ArrayList<>();
        for (Level lv : out) {
            if (lv.price() == close) continue;                     // neither side
            String side = lv.price() < close ? "SUPPORT" : "RESISTANCE";
            sided.add(new Level(lv.kind(), lv.price(), lv.touches(), lv.lastTouchIndex(), side,
                bucket(lv.kindGroup(), lv.touches(), end - lv.lastTouchIndex(), Math.abs(lv.price() - close) / atr)));
        }
        return sided;
    }

    private static double mean(List<double[]> g) { double s = 0; for (double[] x : g) s += x[0]; return s / g.size(); }

    private static Level cluster(List<double[]> g, int end) {
        int last = 0;
        for (double[] x : g) last = Math.max(last, (int) x[1]);
        return new Level("SWING", mean(g), g.size(), last, null, null);
    }

    /** Last complete ISO week's and calendar month's high and low before bar `end`'s week and month. */
    static List<Level> priorPeriod(List<Bar> bars, int end) {
        LocalDate d = bars.get(end).date();
        int wk = d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR), wy = d.get(IsoFields.WEEK_BASED_YEAR);
        Integer pwYear = null, pwWeek = null;
        double wh = -Double.MAX_VALUE, wl = Double.MAX_VALUE; int whi = -1, wli = -1;
        double mh = -Double.MAX_VALUE, ml = Double.MAX_VALUE; int mhi = -1, mli = -1;
        LocalDate prevMonth = d.withDayOfMonth(1).minusMonths(1);
        for (int i = end; i >= 0; i--) {
            LocalDate x = bars.get(i).date();
            int xw = x.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR), xy = x.get(IsoFields.WEEK_BASED_YEAR);
            boolean sameWeek = xw == wk && xy == wy;
            if (!sameWeek) {
                if (pwWeek == null) { pwWeek = xw; pwYear = xy; }
                if (xw == pwWeek && xy == pwYear) {
                    if (bars.get(i).high() > wh) { wh = bars.get(i).high(); whi = i; }
                    if (bars.get(i).low() < wl) { wl = bars.get(i).low(); wli = i; }
                }
            }
            if (x.getYear() == prevMonth.getYear() && x.getMonthValue() == prevMonth.getMonthValue()) {
                if (bars.get(i).high() > mh) { mh = bars.get(i).high(); mhi = i; }
                if (bars.get(i).low() < ml) { ml = bars.get(i).low(); mli = i; }
            }
            if (x.isBefore(prevMonth) && pwWeek != null && !(xw == pwWeek && xy == pwYear)) break;
        }
        List<Level> out = new ArrayList<>();
        if (whi >= 0) { out.add(new Level("PRIOR_WEEK_HIGH", wh, 1, whi, null, null)); out.add(new Level("PRIOR_WEEK_LOW", wl, 1, wli, null, null)); }
        if (mhi >= 0) { out.add(new Level("PRIOR_MONTH_HIGH", mh, 1, mhi, null, null)); out.add(new Level("PRIOR_MONTH_LOW", ml, 1, mli, null, null)); }
        return out;
    }

    /** Bucket key: kind|touches (1, 2, 3, 4+)|sessions since last touch (<=20, 21-60, >60)|distance (<1, 1-2, >2 ATR). */
    public static String bucket(String kindGroup, int touches, int age, double distAtr) {
        String t = touches >= 4 ? "4+" : String.valueOf(Math.max(1, touches));
        String a = age <= 20 ? "<=20" : age <= 60 ? "21-60" : ">60";
        String dd = distAtr < 1 ? "<1" : distAtr <= 2 ? "1-2" : ">2";
        return kindGroup + "|" + t + "|" + a + "|" + dd;
    }

    // ── Step 2: test and hold ────────────────────────────────────────────────────────────────

    /** The first test of `lv` from bar `start` within 20 sessions: {test bar index, held 1/0}, or null. */
    public static int[] firstTest(List<Bar> bars, Level lv, double atr, int start) {
        double band = TOUCH_ATR * atr;
        int sgn = "SUPPORT".equals(lv.side()) ? 1 : -1;
        int end = Math.min(bars.size(), start + TEST_WINDOW);
        for (int t = Math.max(start, 1); t < end; t++) {
            boolean before = sgn * (bars.get(t - 1).close() - lv.price()) > band;
            boolean touch = sgn == 1 ? bars.get(t).low() <= lv.price() + band : bars.get(t).high() >= lv.price() - band;
            if (before && touch) {
                for (int u = t; u < Math.min(bars.size(), t + HORIZON); u++) {
                    double dd = sgn * (bars.get(u).close() - lv.price());
                    if (dd <= -BREAK_ATR * atr) return new int[]{t, 0};
                    if (dd >= TARGET_ATR * atr) return new int[]{t, 1};
                }
                // Undecided within 10 sessions counts as a fail - but only once those sessions exist.
                if (t + HORIZON > bars.size()) return null;
                return new int[]{t, 0};
            }
        }
        return null;
    }

    // ── Step 3: walk-forward calibration ─────────────────────────────────────────────────────

    /** tests and holds per side|bucket. */
    public static final class Tally {
        public final Map<String, int[]> counts = new TreeMap<>();      // key "SIDE|bucket" -> {tests, holds}
        public void add(String side, String bucket, boolean held) {
            int[] c = counts.computeIfAbsent(side + "|" + bucket, k -> new int[2]);
            c[0]++; if (held) c[1]++;
        }
        public void addAll(Tally o) { o.counts.forEach((k, v) -> { int[] c = counts.computeIfAbsent(k, x -> new int[2]); c[0] += v[0]; c[1] += v[1]; }); }
        public int[] get(String side, String bucket) { return counts.get(side + "|" + bucket); }
    }

    /**
     * Replays the bars: every 5 sessions from bar 60, candidates are built from data up to that day only,
     * and each one's first later test is recorded once.
     */
    public static Tally calibrate(List<Bar> bars) {
        Tally t = new Tally();
        Double[] a = atr(bars);
        Set<String> seen = new HashSet<>();
        for (int i = MIN_BARS - 1; i < bars.size() - 1; i += CALIB_STEP) {
            if (a[i] == null || a[i] <= 0) continue;
            for (Level lv : candidates(bars, i, a[i])) {
                int[] res = firstTest(bars, lv, a[i], i + 1);
                if (res == null) continue;
                String key = lv.kindGroup() + "|" + Math.round(lv.price() / (0.25 * a[i])) + "|" + res[0];
                if (!seen.add(key)) continue;
                t.add(lv.side(), lv.bucket(), res[1] == 1);
            }
        }
        return t;
    }

    // ── Step 4: what is shown ────────────────────────────────────────────────────────────────

    /**
     * Keeps candidates whose bucket held >= 70% in >= 30 tests (own tally first, else the pooled one),
     * merges kept levels within 0.5 ATR (higher hold rate wins), and returns the two nearest per side:
     * index 0 = supports (nearest first), index 1 = resistances.
     */
    public static List<List<Shown>> select(List<Level> cands, Tally own, Tally pool, double close, double atr) {
        return select(cands, own, pool, close, atr, MIN_HOLD_RATE);
    }

    /**
     * The nearest measured levels whatever their hold rate, for a day on which nothing reaches 70%. They still
     * need 30 past tests. They are never stored, and the screen must say that they are below the standard.
     */
    public static List<List<Shown>> nearest(List<Level> cands, Tally own, Tally pool, double close, double atr) {
        return select(cands, own, pool, close, atr, 0);
    }

    private static List<List<Shown>> select(List<Level> cands, Tally own, Tally pool, double close, double atr, double minRate) {
        List<Shown> keep = new ArrayList<>();
        for (Level lv : cands) {
            int[] c = own == null ? null : own.get(lv.side(), lv.bucket());
            String scope = "OWN";
            if (c == null || c[0] < MIN_TESTS) { c = pool == null ? null : pool.get(lv.side(), lv.bucket()); scope = "POOL"; }
            if (c == null || c[0] < MIN_TESTS) continue;
            double rate = (double) c[1] / c[0];
            if (rate < minRate) continue;
            keep.add(new Shown(lv, rate, c[0], scope));
        }
        keep.sort(Comparator.comparingDouble(s -> s.level().price()));
        List<Shown> merged = new ArrayList<>();
        for (Shown s : keep) {
            if (!merged.isEmpty()) {
                Shown last = merged.get(merged.size() - 1);
                if (s.level().side().equals(last.level().side()) && s.level().price() - last.level().price() < MERGE_ATR * atr) {
                    if (s.holdRate() > last.holdRate()) merged.set(merged.size() - 1, s);
                    continue;
                }
            }
            merged.add(s);
        }
        List<Shown> sup = merged.stream().filter(s -> s.level().side().equals("SUPPORT"))
            .sorted(Comparator.comparingDouble(s -> close - s.level().price())).limit(PER_SIDE).toList();
        List<Shown> res = merged.stream().filter(s -> s.level().side().equals("RESISTANCE"))
            .sorted(Comparator.comparingDouble(s -> s.level().price() - close)).limit(PER_SIDE).toList();
        return List.of(sup, res);
    }

    /** Distance from the close in %: (level - close) / close x 100. */
    public static double distancePct(double level, double close) { return (level - close) / close * 100; }
}
