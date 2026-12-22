package com.traderakshak.service.mhc;

import java.util.*;

/**
 * Stock Picks (docs/04 "Stock Picks"). Pure functions: the values filled once at upload, the daily
 * update and the close on the 22nd trading day, and the Strategy fit groups.
 */
public final class StockPicksEngine {

    private StockPicksEngine() {}

    public static final int HOLD_DAYS = 22, MIN_HISTORY = 60, TOO_FEW = 10;

    /** Wilder RSI(14) of the last close; null with fewer than 15 closes. */
    public static Double rsi14(List<Double> closes) {
        int n = 14;
        if (closes.size() < n + 1) return null;
        double g = 0, l = 0;
        for (int i = 1; i <= n; i++) { double c = closes.get(i) - closes.get(i - 1); if (c > 0) g += c; else l -= c; }
        g /= n; l /= n;
        for (int i = n + 1; i < closes.size(); i++) {
            double c = closes.get(i) - closes.get(i - 1);
            g = (13 * g + Math.max(c, 0)) / 14;
            l = (13 * l + Math.max(-c, 0)) / 14;
        }
        if (l == 0) return 100.0;
        return 100 - 100 / (1 + g / l);
    }

    /** Average of the last n values; null with fewer than n. */
    public static Double lastAvg(List<Double> v, int n) {
        if (v.size() < n) return null;
        double s = 0; for (int i = v.size() - n; i < v.size(); i++) s += v.get(i); return s / n;
    }

    /** Values filled at upload. closes and quantities end on the run date (ascending). */
    public record Entry(double entryPrice, Double volume, Double deliveryPct, Double volumeRatio, Double rsi14, Double sma60) {}

    /**
     * RSI and SMA 60 need at least 60 earlier sessions (61 closes including the run date); with fewer
     * they are null and the screen shows a dash.
     */
    public static Entry entry(List<Double> closes, List<Double> quantities, Double deliveryQty) {
        double close = closes.get(closes.size() - 1);
        Double qty = quantities.isEmpty() ? null : quantities.get(quantities.size() - 1);
        boolean enough = closes.size() > MIN_HISTORY;
        Double a5 = lastAvg(quantities, 5), a50 = lastAvg(quantities, 50);
        return new Entry(close, qty,
            qty == null || qty == 0 || deliveryQty == null ? null : deliveryQty / qty * 100,
            a5 == null || a50 == null || a50 == 0 ? null : a5 / a50,
            enough ? rsi14(closes) : null,
            enough ? lastAvg(closes, 60) : null);
    }

    public static double returnPct(double entry, double price) { return (price / entry - 1) * 100; }

    public static boolean win(double returnPct) { return returnPct >= 0; }

    /** Days held: trading days after the run date up to `today`, capped at 22. tradingDays is ascending. */
    public static int daysHeld(List<String> tradingDays, String runDate, String today) {
        int n = 0;
        for (String d : tradingDays) if (d.compareTo(runDate) > 0 && d.compareTo(today) <= 0) n++;
        return Math.min(HOLD_DAYS, n);
    }

    /** The 22nd trading day after the run date, or null when it has not been reached in the given days. */
    public static String exitDay(List<String> tradingDays, String runDate) {
        int n = 0;
        for (String d : tradingDays) if (d.compareTo(runDate) > 0 && ++n == HOLD_DAYS) return d;
        return null;
    }

    /** Exit price: the close on the exit day, or the last close on or before it when the stock did not trade. */
    public static Double exitPrice(NavigableMap<String, Double> closesByDate, String exitDay) {
        Map.Entry<String, Double> e = closesByDate.floorEntry(exitDay);
        return e == null ? null : e.getValue();
    }

    public static String statusText(int day, boolean closed, Double ret) {
        if (!closed) return "Day " + day + " · Open";
        return "Day " + HOLD_DAYS + " · " + (ret != null && win(ret) ? "Win" : "Loss");
    }

    /** One group of the Strategy fit card. */
    public record Group(String name, int picks, Double winRate, Double avgReturn, Double medianReturn, boolean tooFew) {}

    public static Group group(String name, List<Double> returns) {
        int n = returns.size();
        if (n < TOO_FEW) return new Group(name, n, null, null, null, true);
        long wins = returns.stream().filter(StockPicksEngine::win).count();
        double avg = returns.stream().mapToDouble(Double::doubleValue).average().orElse(0);
        List<Double> s = new ArrayList<>(returns); Collections.sort(s);
        double med = n % 2 == 1 ? s.get(n / 2) : (s.get(n / 2 - 1) + s.get(n / 2)) / 2;
        return new Group(name, n, (double) wins / n, avg, med, false);
    }

    public static String rankBand(Integer weekRank) {
        if (weekRank == null) return null;
        return weekRank <= 10 ? "1-10" : weekRank <= 25 ? "11-25" : "26+";
    }
}
