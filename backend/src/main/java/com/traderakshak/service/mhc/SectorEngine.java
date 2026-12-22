package com.traderakshak.service.mhc;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/**
 * Sector Strength (docs/04 "Sector Strength"). Pure functions: each NSE Industry's median stock against
 * the median counted NSE stock, five signals, percentile ranks, two fixed-weight scores and a stage.
 *
 * <p>Inputs are per-stock daily rows from the NSE delivery file (series, close, previous close, traded
 * value, delivery %) in ascending date order, plus each symbol's Industry as of each day.
 */
public final class SectorEngine {

    private SectorEngine() {}

    public static final Set<String> SERIES = Set.of("EQ", "BE", "BZ");
    public static final double MIN_PRICE = 10, MIN_TRADED_VALUE = 50_00_000;     // Rs 50 lakh, 20-session average
    public static final int MIN_LIQUID = 5, MOMENTUM_LAG = 5;
    public static final Map<String, Double> WEEK = linked("momentum", .25, "strength", .15, "breadth", .15, "breadth_chg", .15, "volume", .15, "delivery", .15);
    public static final Map<String, Double> MONTH = linked("momentum", .20, "strength", .30, "breadth", .20, "breadth_chg", .10, "volume", .10, "delivery", .10);

    private static Map<String, Double> linked(Object... kv) {
        Map<String, Double> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], (Double) kv[i + 1]);
        return Collections.unmodifiableMap(m);
    }

    /** One stock on one day, from the NSE delivery file. delivPct may be null ("-" in the file). */
    public record StockDay(String symbol, String date, String series, double close, double prevClose,
                           double tradedValue, Double delivPct) {}

    /** Per-stock values on one day (Step 2). */
    public record StockValue(String symbol, String date, double close, double idx, Double r21, Double r63,
                             Boolean above50, Double volRatio, Double delivChg, boolean liquid) {}

    /** One Industry on one day (Steps 3-5). */
    public record SectorDay(String date, String sector, int liquidStocks, double r1mVsMkt, double r3mVsMkt, double strength,
                            Double momentum, double breadth, Double breadthChg, Double volume, Double delivery,
                            Map<String, Double> ranks, Double scoreWeek, Double scoreMonth, Integer rankWeek, Integer rankMonth,
                            String stage) {}

    // ── Step 2: per stock ────────────────────────────────────────────────────────────────────

    /**
     * Per-stock values for every day, chained from NSE's previous close (adjusted on ex-dates) so a
     * split does not look like a crash. Rows of other series are ignored.
     */
    public static Map<String, List<StockValue>> stockValues(List<StockDay> rows) {
        Map<String, List<StockDay>> by = new TreeMap<>();
        for (StockDay r : rows) if (SERIES.contains(r.series())) by.computeIfAbsent(r.symbol(), k -> new ArrayList<>()).add(r);
        Map<String, List<StockValue>> out = new TreeMap<>();
        by.forEach((sym, list) -> {
            list.sort(Comparator.comparing(StockDay::date));
            List<StockValue> v = new ArrayList<>(list.size());
            double idx = 1;
            for (int i = 0; i < list.size(); i++) {
                StockDay d = list.get(i);
                if (i > 0 && d.prevClose() > 0) idx = idx * d.close() / d.prevClose();
                Double r21 = i >= 21 ? idx / v.get(i - 21).idx() - 1 : null;
                Double r63 = i >= 63 ? idx / v.get(i - 63).idx() - 1 : null;
                Boolean above = i >= 49 ? d.close() > avg(list, i - 49, i, StockDay::close) : null;
                Double tv20 = i >= 19 ? avg(list, i - 19, i, StockDay::tradedValue) : null;
                Double vr = null;
                if (i >= 49) { double a50 = avg(list, i - 49, i, StockDay::tradedValue); if (a50 > 0) vr = avg(list, i - 4, i, StockDay::tradedValue) / a50; }
                Double dc = null;
                if (i >= 49) { Double a5 = avgN(list, i - 4, i), a50 = avgN(list, i - 49, i); if (a5 != null && a50 != null) dc = a5 - a50; }
                boolean liquid = d.close() >= MIN_PRICE && tv20 != null && tv20 >= MIN_TRADED_VALUE;
                v.add(new StockValue(sym, d.date(), d.close(), idx, r21, r63, above, vr, dc, liquid));
            }
            out.put(sym, v);
        });
        return out;
    }

    private static double avg(List<StockDay> l, int a, int b, java.util.function.ToDoubleFunction<StockDay> f) {
        double s = 0; for (int i = a; i <= b; i++) s += f.applyAsDouble(l.get(i)); return s / (b - a + 1);
    }

    /** Average delivery % over a window, or null when any day in it has no delivery figure. */
    private static Double avgN(List<StockDay> l, int a, int b) {
        double s = 0; for (int i = a; i <= b; i++) { Double x = l.get(i).delivPct(); if (x == null) return null; s += x; } return s / (b - a + 1);
    }

    // ── Steps 3-5 ────────────────────────────────────────────────────────────────────────────

    /**
     * Every ranked Industry on every date of `dates` (ascending). industryOf(symbol, date) gives the
     * Industry in force; null means not classified (not counted).
     */
    public static Map<String, List<SectorDay>> run(Map<String, List<StockValue>> values, List<String> dates,
                                                   java.util.function.BiFunction<String, String, String> industryOf) {
        Map<String, Map<String, StockValue>> byDate = new HashMap<>();
        values.forEach((sym, list) -> list.forEach(v -> byDate.computeIfAbsent(v.date(), k -> new HashMap<>()).put(sym, v)));
        Map<String, Map<String, double[]>> base = new LinkedHashMap<>();   // date -> sector -> {n, r21, r63, breadth, vol, deliv, mkt21, mkt63}
        Map<String, List<SectorDay>> out = new LinkedHashMap<>();
        Map<String, Map<String, Double>> strengthHist = new HashMap<>(), breadthHist = new HashMap<>();
        for (int di = 0; di < dates.size(); di++) {
            String date = dates.get(di);
            Map<String, StockValue> day = byDate.getOrDefault(date, Map.of());
            List<Double> m21 = new ArrayList<>(), m63 = new ArrayList<>();
            Map<String, List<StockValue>> groups = new TreeMap<>();
            for (StockValue v : day.values()) {
                if (!v.liquid() || v.r21() == null || v.r63() == null) continue;
                String ind = industryOf.apply(v.symbol(), date);
                if (ind == null || ind.isBlank()) continue;
                m21.add(v.r21()); m63.add(v.r63());
                groups.computeIfAbsent(ind, k -> new ArrayList<>()).add(v);
            }
            if (m21.isEmpty()) { out.put(date, List.of()); continue; }
            double mk21 = median(m21), mk63 = median(m63);
            List<SectorDay> rows = new ArrayList<>();
            Map<String, Double> sToday = new HashMap<>(), bToday = new HashMap<>();
            for (Map.Entry<String, List<StockValue>> g : groups.entrySet()) {
                List<StockValue> st = g.getValue();
                if (st.size() < MIN_LIQUID) continue;
                double a = median(st.stream().map(StockValue::r21).toList()) - mk21;
                double b = median(st.stream().map(StockValue::r63).toList()) - mk63;
                double strength = 100 * (a + b) / 2;
                long above = st.stream().filter(x -> Boolean.TRUE.equals(x.above50())).count();
                long known = st.stream().filter(x -> x.above50() != null).count();
                double breadth = known == 0 ? 0 : 100.0 * above / known;
                Double vol = medianOrNull(st.stream().map(StockValue::volRatio).filter(Objects::nonNull).toList());
                Double del = medianOrNull(st.stream().map(StockValue::delivChg).filter(Objects::nonNull).toList());
                String back = di >= MOMENTUM_LAG ? dates.get(di - MOMENTUM_LAG) : null;
                Double sBack = back == null ? null : strengthHist.getOrDefault(back, Map.of()).get(g.getKey());
                Double bBack = back == null ? null : breadthHist.getOrDefault(back, Map.of()).get(g.getKey());
                sToday.put(g.getKey(), strength); bToday.put(g.getKey(), breadth);
                rows.add(new SectorDay(date, g.getKey(), st.size(), 100 * a, 100 * b, strength,
                    sBack == null ? null : strength - sBack, breadth, bBack == null ? null : breadth - bBack, vol, del,
                    null, null, null, null, null, null));
            }
            strengthHist.put(date, sToday); breadthHist.put(date, bToday);
            out.put(date, finish(rows));
        }
        return out;
    }

    /** Ranks, scores, order and stage for one day's Industries. Rows without momentum are not scored. */
    public static List<SectorDay> finish(List<SectorDay> rows) {
        List<SectorDay> full = rows.stream().filter(r -> r.momentum() != null && r.breadthChg() != null
            && r.volume() != null && r.delivery() != null).toList();
        Map<String, Map<String, Double>> ranks = new HashMap<>();
        for (String sig : WEEK.keySet()) {
            Map<String, Double> pr = percentileRanks(full, sig);
            pr.forEach((sector, v) -> ranks.computeIfAbsent(sector, k -> new LinkedHashMap<>()).put(sig, v));
        }
        List<SectorDay> scored = new ArrayList<>();
        for (SectorDay r : full) {
            Map<String, Double> rk = ranks.get(r.sector());
            double w = 0, m = 0;
            for (var e : WEEK.entrySet()) w += e.getValue() * rk.get(e.getKey());
            for (var e : MONTH.entrySet()) m += e.getValue() * rk.get(e.getKey());
            scored.add(new SectorDay(r.date(), r.sector(), r.liquidStocks(), r.r1mVsMkt(), r.r3mVsMkt(), r.strength(), r.momentum(),
                r.breadth(), r.breadthChg(), r.volume(), r.delivery(), rk, w, m, null, null, stage(r.strength(), r.momentum())));
        }
        List<SectorDay> byWeek = new ArrayList<>(scored);
        byWeek.sort(Comparator.comparingDouble((SectorDay s) -> -s.scoreWeek()).thenComparing(SectorDay::sector));
        List<SectorDay> byMonth = new ArrayList<>(scored);
        byMonth.sort(Comparator.comparingDouble((SectorDay s) -> -s.scoreMonth()).thenComparing(SectorDay::sector));
        Map<String, Integer> rm = new HashMap<>();
        for (int i = 0; i < byMonth.size(); i++) rm.put(byMonth.get(i).sector(), i + 1);
        List<SectorDay> out = new ArrayList<>();
        for (int i = 0; i < byWeek.size(); i++) {
            SectorDay s = byWeek.get(i);
            out.add(new SectorDay(s.date(), s.sector(), s.liquidStocks(), s.r1mVsMkt(), s.r3mVsMkt(), s.strength(), s.momentum(),
                s.breadth(), s.breadthChg(), s.volume(), s.delivery(), s.ranks(), s.scoreWeek(), s.scoreMonth(), i + 1, rm.get(s.sector()), s.stage()));
        }
        return out;
    }

    /** Percentile rank among the rows, 100 = highest value, ties share the average rank. */
    static Map<String, Double> percentileRanks(List<SectorDay> rows, String signal) {
        List<double[]> v = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) v.add(new double[]{signalValue(rows.get(i), signal), i});
        v.sort(Comparator.comparingDouble(x -> x[0]));
        Map<String, Double> out = new HashMap<>();
        int n = v.size();
        for (int i = 0; i < n; ) {
            int j = i;
            while (j + 1 < n && v.get(j + 1)[0] == v.get(i)[0]) j++;
            double avgRank = (i + 1 + j + 1) / 2.0;
            for (int k = i; k <= j; k++) out.put(rows.get((int) v.get(k)[1]).sector(), 100.0 * avgRank / n);
            i = j + 1;
        }
        return out;
    }

    static double signalValue(SectorDay r, String s) {
        return switch (s) {
            case "momentum" -> r.momentum();
            case "strength" -> r.strength();
            case "breadth" -> r.breadth();
            case "breadth_chg" -> r.breadthChg();
            case "volume" -> r.volume();
            case "delivery" -> r.delivery();
            default -> throw new IllegalArgumentException(s);
        };
    }

    /** Leading: strength > 0 and momentum > 0; Weakening: strength > 0; Emerging: momentum > 0; else Lagging. */
    public static String stage(double strength, double momentum) {
        if (strength > 0 && momentum > 0) return "LEADING";
        if (strength > 0) return "WEAKENING";
        if (momentum > 0) return "EMERGING";
        return "LAGGING";
    }

    /** Week or Month score from six percentile ranks (momentum, strength, breadth, breadth_chg, volume, delivery). */
    public static double score(Map<String, Double> weights, Map<String, Double> ranks) {
        double s = 0; for (var e : weights.entrySet()) s += e.getValue() * ranks.get(e.getKey()); return s;
    }

    /** Whole number, half up, as shown. */
    public static long shown(double v) { return BigDecimal.valueOf(v).setScale(0, RoundingMode.HALF_UP).longValue(); }

    // ── Step 6: labels ───────────────────────────────────────────────────────────────────────

    public static String actionLabel(String stage, Integer rank) {
        return switch (stage == null ? "NOT_RANKED" : stage) {
            case "LEADING" -> rank != null && rank <= 10 ? "Confirmed (strongest: ranked 1-10)" : "Confirmed";
            case "WEAKENING" -> "Confirmed, with smaller size or a tighter stop-loss";
            case "EMERGING" -> "Watch only; wait for Leading";
            case "LAGGING" -> "Skip";
            default -> "Unconfirmed";
        };
    }

    public static String neutralLabel(String stage) {
        return switch (stage == null ? "NOT_RANKED" : stage) {
            case "LEADING" -> "Sector ahead of market, gaining";
            case "WEAKENING" -> "Sector ahead of market, lead shrinking";
            case "EMERGING" -> "Sector behind market, catching up";
            case "LAGGING" -> "Sector lagging";
            default -> "Sector not ranked";
        };
    }

    // ── Step 7: forward results and track record ─────────────────────────────────────────────

    /**
     * Forward result of each Industry over k sessions from date index di: median over its counted stocks
     * of idx(t+k)/idx(t) - 1, minus the same median over all counted stocks. Null when t+k is not stored.
     */
    public static Map<String, Double> forward(Map<String, List<StockValue>> values, List<String> dates, int di, int k,
                                              java.util.function.BiFunction<String, String, String> industryOf) {
        if (di + k >= dates.size()) return null;
        String d0 = dates.get(di), d1 = dates.get(di + k);
        List<Double> all = new ArrayList<>();
        Map<String, List<Double>> by = new TreeMap<>();
        values.forEach((sym, list) -> {
            StockValue a = find(list, d0), b = find(list, d1);
            if (a == null || b == null || !a.liquid()) return;
            String ind = industryOf.apply(sym, d0);
            if (ind == null) return;
            double r = b.idx() / a.idx() - 1;
            all.add(r);
            by.computeIfAbsent(ind, x -> new ArrayList<>()).add(r);
        });
        if (all.isEmpty()) return null;
        double mk = median(all);
        Map<String, Double> out = new TreeMap<>();
        by.forEach((ind, l) -> out.put(ind, median(l) - mk));
        return out;
    }

    private static StockValue find(List<StockValue> l, String date) {
        int lo = 0, hi = l.size() - 1;
        while (lo <= hi) { int m = (lo + hi) >>> 1; int c = l.get(m).date().compareTo(date); if (c == 0) return l.get(m); if (c < 0) lo = m + 1; else hi = m - 1; }
        return null;
    }

    /** Track record of one horizon over the given graded days. */
    public record TrackRecord(int horizon, int daysTested, Double top3HitRate, Double chanceRate, Double top3AvgVsMkt,
                              Double bottom3AvgVsMkt, Double emergingHitRate) {}

    /**
     * days: for each tested day, the ranked rows (ordered by the horizon's score) and the forward result
     * per Industry. Week uses score_week order, Month score_month order.
     */
    public static TrackRecord track(int horizon, List<Map.Entry<List<SectorDay>, Map<String, Double>>> days) {
        int tested = 0, topHits = 0, topN = 0, allHits = 0, allN = 0, emHits = 0, emN = 0;
        double topSum = 0, botSum = 0; int botN = 0;
        for (var e : days) {
            List<SectorDay> rows = new ArrayList<>(e.getKey());
            Map<String, Double> fwd = e.getValue();
            if (fwd == null || rows.size() < 6) continue;
            rows.sort(Comparator.comparingDouble(r -> -(horizon == 5 ? r.scoreWeek() : r.scoreMonth())));
            tested++;
            for (int i = 0; i < rows.size(); i++) {
                Double f = fwd.get(rows.get(i).sector());
                if (f == null) continue;
                allN++; if (f > 0) allHits++;
                if (i < 3) { topN++; topSum += f; if (f > 0) topHits++; }
                if (i >= rows.size() - 3) { botN++; botSum += f; }
                if ("EMERGING".equals(rows.get(i).stage())) { emN++; if (f > 0) emHits++; }
            }
        }
        return new TrackRecord(horizon, tested, topN == 0 ? null : (double) topHits / topN, allN == 0 ? null : (double) allHits / allN,
            topN == 0 ? null : 100 * topSum / topN, botN == 0 ? null : 100 * botSum / botN, emN == 0 ? null : (double) emHits / emN);
    }

    static double median(List<Double> v) {
        List<Double> s = new ArrayList<>(v); Collections.sort(s);
        int n = s.size(); return n % 2 == 1 ? s.get(n / 2) : (s.get(n / 2 - 1) + s.get(n / 2)) / 2;
    }

    static Double medianOrNull(List<Double> v) { return v.isEmpty() ? null : median(v); }
}
