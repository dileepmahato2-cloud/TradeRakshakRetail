package com.traderakshak.service.fnobt;

import com.traderakshak.service.scanner.ScanIndicators;

import java.util.List;

/**
 * Stochastic RSI over a stock's bars, through the one shared formula.
 *
 * <p>{@link ScanIndicators#stochasticRsi} is the only place the formula exists in this codebase -
 * the Chart module, Eligible Stocks and the live F&amp;O scan all read it, and it was checked
 * against TA-Lib in the December audit. The study calls it rather than carrying its own copy,
 * because two implementations of one indicator eventually disagree and the screen that disagrees is
 * always the one nobody is looking at.
 *
 * <p>Computed <b>once per stock per timeframe per run</b> and shared by every entry/exit
 * combination. The values depend on the indicator settings and the bars, never on the rules, so
 * recomputing them per combination would be thirty-six times the arithmetic for an identical answer.
 */
public final class FnoBtIndicator {

    private FnoBtIndicator() {}

    /** %K and %D alongside the bars they belong to, index for index. */
    public record Series(List<FnoBtBars.Bar> bars, double[] k, double[] d, int firstUsableIndex) {

        public boolean usable(int i) {
            return i >= firstUsableIndex && i < k.length
                && !Double.isNaN(k[i]) && !Double.isNaN(d[i]);
        }

        public double k(int i) { return k[i]; }
        public double d(int i) { return d[i]; }
        public int size() { return bars.size(); }
    }

    /**
     * Computes the series. {@code minBars} is the warm-up the timeframe demands - 150 hourly, 100
     * daily, the live module's own figures, which allow for Wilder's RSI still remembering the value
     * it was seeded with rather than only for the formula's nominal look-back.
     *
     * <p>{@code firstUsableIndex} is the first bar a rule may be judged on. Anything earlier is
     * warm-up: the indicator has a value there, but it is still partly the seed, and a study that
     * opened positions on it would be reading the arithmetic of its own initialisation.
     */
    public static Series of(List<FnoBtBars.Bar> bars, FnoBtConfig cfg, int minBars) {
        double[] closes = FnoBtBars.closes(bars);
        int rsi = Math.max(2, cfg.integer("ind.rsiPeriod"));
        int stoch = Math.max(2, cfg.integer("ind.stochPeriod"));
        int sk = Math.max(1, cfg.integer("ind.smoothK"));
        int sd = Math.max(1, cfg.integer("ind.smoothD"));

        double[][] kd = ScanIndicators.stochasticRsi(closes, rsi, stoch, sk, sd);
        double[] k = kd[0], d = kd[1];

        // The warm-up the settings themselves imply, so a reader who shortens the periods is not
        // held to a figure chosen for the defaults, and one who lengthens them is not let off it.
        int implied = rsi + stoch + sk + sd;
        int firstUsable = Math.max(minBars, implied);
        return new Series(bars, k, d, Math.min(firstUsable, bars.size()));
    }

    /** Whether there are enough bars for the indicator to be worth computing at all. */
    public static boolean enoughBars(List<FnoBtBars.Bar> bars, FnoBtConfig cfg, int minBars) {
        if (bars == null) return false;
        int implied = Math.max(2, cfg.integer("ind.rsiPeriod")) + Math.max(2, cfg.integer("ind.stochPeriod"))
                    + Math.max(1, cfg.integer("ind.smoothK")) + Math.max(1, cfg.integer("ind.smoothD"));
        return bars.size() > Math.max(minBars, implied);
    }
}
