package com.traderakshak.service.mhc;

import java.util.*;

/**
 * Health Score calculations (docs/04 "Health Score"). Pure functions over a list of NSE trading days
 * in ascending order; no database, no clock, so every rule is unit-tested with plain numbers.
 *
 * <p>Where the two design documents differ, docs/04 (the calculation logic) is followed:
 * <ul>
 *   <li>standard deviation is the sample one (divide by n - 1); the LLD's pseudo-code used n;</li>
 *   <li>an EMA is seeded with the simple average of its first n closes, then
 *       {@code EMA_t = a x close_t + (1 - a) x EMA_t-1}, with a = 2 / (n + 1).</li>
 * </ul>
 * Values are kept at full precision; only the screen rounds.
 */
public final class HealthScoreEngine {

    private HealthScoreEngine() {}

    public static final String METHODOLOGY = "1.0.0";
    public static final int WINDOW = 45;
    public static final double Z_CLIP = 3.0;
    public static final int EMA_FAST = 30, EMA_SLOW = 90, GOLD_LOOKBACK = 10, MIN_FACTORS = 5;

    /** The six published factors, in screen order. VOL_SKEW is the average of VIX and SKEW. */
    public static final List<String> FACTORS = List.of("FII", "VOL_SKEW", "MOMENTUM", "BREADTH", "PRICE_STRENGTH", "GOLD");
    /** Sign d: +1 when a higher raw value means greed, -1 when it means fear. */
    public static final Map<String, Integer> SIGN = Map.of("FII", 1, "VIX", -1, "SKEW", -1, "MOMENTUM", 1,
        "BREADTH", -1, "PRICE_STRENGTH", 1, "GOLD", -1);

    /** One trading day's inputs. Any of them may be null (not loaded); the factor is then missing. */
    public record Inputs(String date, Double fiiLong, Double fiiShort, Double vix, Double skew, Double nifty500,
                         Double advances, Double declines, Double advVolume, Double decVolume,
                         Double pctNearHigh, Double pctNearLow, Double gold) {}

    /** One factor on one day: raw value, its 45-day mean and SD, z and the 0-100 score. */
    public record FactorDay(String code, Double raw, Double mean, Double sd, Double z, Double score) {}

    /** One published day. */
    public record ScoreDay(String date, double score, String zone, int factorsUsed, boolean provisional,
                           Map<String, FactorDay> factors, Double nifty500) {}

    // ── Step 1: raw values ────────────────────────────────────────────────────────────────────

    /** Raw value of every factor (VIX and SKEW separately) for every day; null while not measurable. */
    public static Map<String, Double[]> rawFactors(List<Inputs> days) {
        int n = days.size();
        Double[] fii = new Double[n], vix = new Double[n], skew = new Double[n], mom = new Double[n],
                 breadth = new Double[n], strength = new Double[n], gold = new Double[n];
        Double[] closes = new Double[n];
        for (int i = 0; i < n; i++) closes[i] = days.get(i).nifty500();
        Double[] fast = ema(closes, EMA_FAST), slow = ema(closes, EMA_SLOW);
        for (int i = 0; i < n; i++) {
            Inputs d = days.get(i);
            if (d.fiiLong() != null && d.fiiShort() != null && d.fiiLong() + d.fiiShort() > 0)
                fii[i] = 100.0 * d.fiiLong() / (d.fiiLong() + d.fiiShort());
            vix[i] = d.vix();
            skew[i] = d.skew();
            if (fast[i] != null && slow[i] != null && slow[i] != 0) mom[i] = 100.0 * (fast[i] - slow[i]) / slow[i];
            breadth[i] = lnArms(d.advances(), d.declines(), d.advVolume(), d.decVolume());
            if (d.pctNearHigh() != null && d.pctNearLow() != null) strength[i] = d.pctNearHigh() - d.pctNearLow();
            if (i >= GOLD_LOOKBACK) {
                Double g0 = days.get(i - GOLD_LOOKBACK).gold(), g1 = d.gold();
                Double n0 = days.get(i - GOLD_LOOKBACK).nifty500(), n1 = d.nifty500();
                if (g0 != null && g1 != null && n0 != null && n1 != null && g0 > 0 && n0 > 0)
                    gold[i] = (g1 / g0 - 1) * 100.0 - (n1 / n0 - 1) * 100.0;
            }
        }
        Map<String, Double[]> out = new LinkedHashMap<>();
        out.put("FII", fii); out.put("VIX", vix); out.put("SKEW", skew); out.put("MOMENTUM", mom);
        out.put("BREADTH", breadth); out.put("PRICE_STRENGTH", strength); out.put("GOLD", gold);
        return out;
    }

    /** ln(Arms index); Arms = (advances / declines) / (advancing volume / declining volume), capped 0.1-10. */
    public static Double lnArms(Double adv, Double dec, Double advVol, Double decVol) {
        if (adv == null || dec == null || advVol == null || decVol == null) return null;
        double arms;
        if (dec == 0 || decVol == 0 || adv == 0 || advVol == 0) {
            // A zero part makes the ratio 0 or infinite; the cap keeps it inside 0.1-10.
            double ad = dec == 0 ? Double.POSITIVE_INFINITY : adv / dec;
            double av = decVol == 0 ? Double.POSITIVE_INFINITY : advVol / decVol;
            arms = Double.isInfinite(ad) && Double.isInfinite(av) ? 1.0
                 : Double.isInfinite(av) ? 0.1 : Double.isInfinite(ad) ? 10.0 : (av == 0 ? 10.0 : ad / av);
        } else {
            arms = (adv / dec) / (advVol / decVol);
        }
        return Math.log(Math.max(0.1, Math.min(10.0, arms)));
    }

    /** EMA seeded with the simple average of the first n values; null until n values exist. A gap restarts it. */
    public static Double[] ema(Double[] v, int n) {
        Double[] out = new Double[v.length];
        double a = 2.0 / (n + 1);
        Double prev = null;
        int run = 0;
        double sum = 0;
        for (int i = 0; i < v.length; i++) {
            if (v[i] == null) { prev = null; run = 0; sum = 0; continue; }
            if (prev == null) {
                run++; sum += v[i];
                if (run == n) { prev = sum / n; out[i] = prev; }
            } else {
                prev = a * v[i] + (1 - a) * prev;
                out[i] = prev;
            }
        }
        return out;
    }

    /** What one measure has: unbroken stored days up to the newest, the days it needs, and the day that breaks the run. */
    public record Readiness(String name, String file, int stored, int need, String gap) {
        public boolean ready() { return stored >= need; }
    }

    /**
     * How far each of the six measures is from being scored on the newest day. Every measure is compared with
     * its own last 45 values, so one day's file is never enough: an unbroken run is needed, longer for the
     * measures that look further back (Momentum's 90-day average, Gold's 10 days, Price strength's 250 days).
     */
    public static List<Readiness> readiness(List<Inputs> days) {
        List<Readiness> out = new ArrayList<>();
        out.add(ready("Momentum", "Index closes", days, 0, EMA_SLOW - 1 + WINDOW, d -> d.nifty500() != null));
        out.add(ready("FII activity", "Participant open interest", days, 0, WINDOW, d -> d.fiiLong() != null && d.fiiShort() != null));
        out.add(ready("Volatility and skew: India VIX", "Index closes", days, 0, WINDOW, d -> d.vix() != null));
        out.add(ready("Volatility and skew: skew", "F&O bhavcopy", days, 0, WINDOW, d -> d.skew() != null));
        out.add(ready("Market breadth", "NSE delivery file", days, 0, WINDOW, d -> d.advances() != null));
        // The first day with a 52-week figure already has 249 delivery days behind it.
        int before = LevelsEngine.FULL_BARS - 1, need = before + WINDOW;
        boolean started = !days.isEmpty() && days.get(days.size() - 1).pctNearHigh() != null;
        Readiness ps = started ? ready("Price strength", "NSE delivery file", days, before, need, d -> d.pctNearHigh() != null)
                               : ready("Price strength", "NSE delivery file", days, 0, need, d -> d.advances() != null);
        out.add(started ? ps : new Readiness(ps.name(), ps.file(), Math.min(ps.stored(), before), need, ps.gap()));
        out.add(ready("Gold demand", "NSE delivery file", days, 0, GOLD_LOOKBACK + WINDOW, d -> d.gold() != null));
        return out;
    }

    private static Readiness ready(String name, String file, List<Inputs> days, int before, int need, java.util.function.Predicate<Inputs> has) {
        int i = days.size() - 1;
        while (i >= 0 && has.test(days.get(i))) i--;
        int run = days.size() - 1 - i;
        int stored = run == 0 ? 0 : run + before;
        return new Readiness(name, file, stored, need, stored < need && i >= 0 ? days.get(i).date() : null);
    }

    // ── Steps 2-3: z-score and 0-100 score ───────────────────────────────────────────────────

    /** Score one raw series: 45-day mean and sample SD (today included), z clipped to +-3, 100 x Phi(d x z). */
    public static FactorDay[] score(String code, Double[] raw) {
        int sign = SIGN.get(code);
        FactorDay[] out = new FactorDay[raw.length];
        for (int i = 0; i < raw.length; i++) {
            if (raw[i] == null || i + 1 < WINDOW) { out[i] = new FactorDay(code, raw[i], null, null, null, null); continue; }
            double sum = 0; boolean full = true;
            for (int j = i - WINDOW + 1; j <= i; j++) { if (raw[j] == null) { full = false; break; } sum += raw[j]; }
            if (!full) { out[i] = new FactorDay(code, raw[i], null, null, null, null); continue; }
            double mean = sum / WINDOW, ss = 0;
            for (int j = i - WINDOW + 1; j <= i; j++) ss += (raw[j] - mean) * (raw[j] - mean);
            double sd = Math.sqrt(ss / (WINDOW - 1));
            out[i] = scoreOne(code, raw[i], mean, sd, sign);
        }
        return out;
    }

    /** One factor score from today's raw value and the window's mean and SD. SD 0 gives 50. */
    public static FactorDay scoreOne(String code, double raw, double mean, double sd, int sign) {
        if (sd == 0) return new FactorDay(code, raw, mean, sd, 0.0, 50.0);
        double z = (raw - mean) / sd;
        double clipped = Math.max(-Z_CLIP, Math.min(Z_CLIP, z));
        return new FactorDay(code, raw, mean, sd, z, 100.0 * phi(sign * clipped));
    }

    // ── Step 4: Health Score ─────────────────────────────────────────────────────────────────

    /**
     * The Health Score of every day that has at least five of the six factors. A day with five is
     * provisional. Factor scores: FII, VOL_SKEW (average of VIX and SKEW, both needed), MOMENTUM,
     * BREADTH, PRICE_STRENGTH, GOLD.
     */
    public static List<ScoreDay> scoreDays(List<Inputs> days) {
        Map<String, Double[]> raw = rawFactors(days);
        Map<String, FactorDay[]> sc = new LinkedHashMap<>();
        raw.forEach((k, v) -> sc.put(k, score(k, v)));
        List<ScoreDay> out = new ArrayList<>();
        for (int i = 0; i < days.size(); i++) {
            Map<String, FactorDay> f = new LinkedHashMap<>();
            for (String code : List.of("FII", "MOMENTUM", "BREADTH", "PRICE_STRENGTH", "GOLD")) f.put(code, sc.get(code)[i]);
            FactorDay v = sc.get("VIX")[i], s = sc.get("SKEW")[i];
            Double vs = v.score() != null && s.score() != null ? (v.score() + s.score()) / 2 : null;
            f.put("VIX", v); f.put("SKEW", s);
            f.put("VOL_SKEW", new FactorDay("VOL_SKEW", null, null, null, null, vs));
            double sum = 0; int used = 0;
            for (String code : FACTORS) { Double x = f.get(code).score(); if (x != null) { sum += x; used++; } }
            if (used < MIN_FACTORS) continue;
            double hs = sum / used;
            out.add(new ScoreDay(days.get(i).date(), hs, zoneOf(hs), used, used < FACTORS.size(), f, days.get(i).nifty500()));
        }
        return out;
    }

    /** Health Score from six factor scores, the worked example's arithmetic. */
    public static double healthScore(double... factorScores) {
        double s = 0; for (double x : factorScores) s += x; return s / factorScores.length;
    }

    // ── Zones, trajectory, gauge, markers ────────────────────────────────────────────────────

    /** Rounded half up to 1 decimal, as shown. */
    public static double round1(double v) { return java.math.BigDecimal.valueOf(v).setScale(1, java.math.RoundingMode.HALF_UP).doubleValue(); }

    /** Zone from the 1-decimal value: below 30 Extreme Fear, below 50 Fear, 50-70 Greed, above 70 Extreme Greed. */
    public static String zoneOf(double v) {
        double r = round1(v);
        if (r < 30) return "EXTREME_FEAR";
        if (r < 50) return "FEAR";
        if (r <= 70) return "GREED";
        return "EXTREME_GREED";
    }

    /** The last zone, different from today's, found walking back through earlier days (newest first). */
    public static String cameFrom(String zone, List<String> earlierZonesNewestFirst) {
        for (String z : earlierZonesNewestFirst) if (!z.equals(zone)) return z;
        return null;
    }

    public static String trajectory(String zone, String cameFrom) {
        if (zone.equals("EXTREME_FEAR") || zone.equals("EXTREME_GREED")) return zone;
        if (zone.equals("FEAR")) {
            if ("EXTREME_FEAR".equals(cameFrom)) return "FEAR_EASING";
            if ("GREED".equals(cameFrom) || "EXTREME_GREED".equals(cameFrom)) return "FEAR_RISING";
        }
        if (zone.equals("GREED")) {
            if ("EXTREME_GREED".equals(cameFrom)) return "GREED_EASING";
            if ("FEAR".equals(cameFrom) || "EXTREME_FEAR".equals(cameFrom)) return "GREED_RISING";
        }
        return zone;
    }

    /** Needle angle from straight up: -90 + 1.8 x score (on the shown 1-decimal value). */
    public static double needleAngle(double score) { return -90 + 1.8 * round1(score); }

    public record Marker(String type, String episodeStart, String episodeEnd, String markerDate, double score, Double nifty500) {}

    /**
     * Tops and bottoms: runs of days above 70 (or below 30) on the shown value, merged when 5 or fewer
     * days separate two runs of the same kind; the marker is the run's highest (lowest) day. An open
     * run at the end has no episode end.
     */
    public static List<Marker> markers(List<ScoreDay> days, int mergeGap) {
        List<Marker> out = new ArrayList<>();
        for (String kind : List.of("TOP", "BOTTOM")) {
            List<int[]> runs = new ArrayList<>();
            int start = -1;
            for (int i = 0; i <= days.size(); i++) {
                boolean hit = i < days.size() && (kind.equals("TOP") ? round1(days.get(i).score()) > 70 : round1(days.get(i).score()) < 30);
                if (hit && start < 0) start = i;
                if (!hit && start >= 0) { runs.add(new int[]{start, i - 1}); start = -1; }
            }
            List<int[]> merged = new ArrayList<>();
            for (int[] r : runs) {
                if (!merged.isEmpty() && r[0] - merged.get(merged.size() - 1)[1] - 1 <= mergeGap) merged.get(merged.size() - 1)[1] = r[1];
                else merged.add(new int[]{r[0], r[1]});
            }
            for (int[] r : merged) {
                int best = -1;
                for (int i = r[0]; i <= r[1]; i++) {
                    double s = round1(days.get(i).score());
                    boolean inRun = kind.equals("TOP") ? s > 70 : s < 30;
                    if (!inRun) continue;
                    if (best < 0 || (kind.equals("TOP") ? s > round1(days.get(best).score()) : s < round1(days.get(best).score()))) best = i;
                }
                ScoreDay b = days.get(best);
                out.add(new Marker(kind, days.get(r[0]).date(), r[1] == days.size() - 1 ? null : days.get(r[1]).date(),
                    b.date(), b.score(), b.nifty500()));
            }
        }
        out.sort(Comparator.comparing(Marker::markerDate));
        return out;
    }

    // ── Normal distribution ─────────────────────────────────────────────────────────────────

    /** Standard normal cumulative distribution. */
    public static double phi(double x) { return 0.5 * erfc(-x / Math.sqrt(2)); }

    /**
     * Complementary error function. Below |x| = 3 (every clipped z) the Maclaurin series of erf is summed
     * to machine precision; beyond it a continued fraction is used.
     */
    static double erfc(double x) {
        double ax = Math.abs(x);
        if (ax < 3) {
            double term = x, sum = x, x2 = x * x;
            for (int n = 1; n < 200; n++) {
                term *= -x2 / n;
                double add = term / (2 * n + 1);
                sum += add;
                if (Math.abs(add) < 1e-17 * Math.abs(sum)) break;
            }
            return 1 - 2 / Math.sqrt(Math.PI) * sum;
        }
        // Lentz continued fraction for erfc(ax), ax >= 3.
        double f = ax, c = ax, d = 0;
        for (int n = 1; n < 200; n++) {
            double an = n / 2.0;
            d = ax + an * d; d = d == 0 ? 1e-300 : 1 / d;
            c = ax + an / c; if (c == 0) c = 1e-300;
            double delta = c * d; f *= delta;
            if (Math.abs(delta - 1) < 1e-16) break;
        }
        double v = Math.exp(-ax * ax) / Math.sqrt(Math.PI) / f;
        return x >= 0 ? v : 2 - v;
    }
}
