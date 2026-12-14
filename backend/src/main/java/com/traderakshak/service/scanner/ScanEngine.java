package com.traderakshak.service.scanner;

import com.traderakshak.service.scanner.ScanModel.Condition;
import com.traderakshak.service.scanner.ScanModel.Expr;
import com.traderakshak.service.scanner.ScanModel.Group;
import com.traderakshak.service.scanner.ScanModel.Node;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Evaluates a strategy on one symbol's daily candles.
 *
 * <p>Each side of a condition is read on its own timeframe and offset: offset 0 is the latest bar
 * of that timeframe, 1 the one before. A value that cannot be computed - too little history - makes
 * its condition UNKNOWN, and an unknown condition does not pass. The symbol is then counted as "not
 * enough data" rather than silently excluded or, worse, included on a made-up value.
 */
public final class ScanEngine {

    public enum Verdict { TRUE, FALSE, UNKNOWN }

    private final Candles daily;
    private final Map<String, Candles> byTf = new HashMap<>();
    private final Map<String, double[]> series = new HashMap<>();

    public ScanEngine(Candles daily) {
        this.daily = daily;
        byTf.put("D", daily);
    }

    private Candles candles(String tf) {
        return byTf.computeIfAbsent(tf, k -> "W".equals(k) ? daily.weekly() : daily.monthly());
    }

    /** The whole series behind an expression, before offset and multiplier. */
    double[] seriesOf(Expr e) {
        return series.computeIfAbsent(e.seriesKey(), k -> compute(e));
    }

    private double[] compute(Expr e) {
        Candles c = candles(e.timeframe());
        if ("price".equals(e.kind())) return c.source(e.field());
        return switch (e.indicator()) {
            case "SMA" -> ScanIndicators.sma(c.source(e.sourceParam()), e.intParam("period"));
            case "EMA" -> ScanIndicators.ema(c.source(e.sourceParam()), e.intParam("period"));
            case "RSI" -> ScanIndicators.rsi(c.close, e.intParam("period"));
            case "MACD_LINE" -> macd(c, e)[0];
            case "MACD_SIGNAL" -> macd(c, e)[1];
            case "MACD_HIST" -> macd(c, e)[2];
            case "STOCH_K" -> ScanIndicators.slowStochastic(c.high, c.low, c.close, e.intParam("period"), e.intParam("smoothing"))[0];
            case "STOCH_D" -> ScanIndicators.slowStochastic(c.high, c.low, c.close, e.intParam("period"), e.intParam("smoothing"))[1];
            case "STOCH_RSI_K" -> stochRsi(c, e)[0];
            case "STOCH_RSI_D" -> stochRsi(c, e)[1];
            default -> new double[0];
        };
    }

    private static double[][] stochRsi(Candles c, Expr e) {
        return ScanIndicators.stochasticRsi(c.close, e.intParam("rsi"), e.intParam("period"), e.intParam("k"), e.intParam("d"));
    }

    private static double[][] macd(Candles c, Expr e) {
        return ScanIndicators.macd(c.close, e.intParam("fast"), e.intParam("slow"), e.intParam("signal"));
    }

    /** The expression's value {@code extra} bars further back than its own offset; NaN if unknown. */
    public double value(Expr e, int extra) {
        if (e.isNumber()) return e.value();
        double[] s = seriesOf(e);
        int idx = s.length - 1 - e.offset() - extra;
        if (idx < 0) return Double.NaN;
        return s[idx] * e.multiplier();
    }

    /** The value shown in the results: before the multiplier, at the expression's offset. */
    public double shownValue(Expr e) {
        double[] s = seriesOf(e);
        int idx = s.length - 1 - e.offset();
        return idx < 0 ? Double.NaN : s[idx];
    }

    public Verdict evaluate(Group g) {
        // OR of AND-runs: split at each OR, AND within a run.
        List<List<Verdict>> runs = new ArrayList<>();
        List<Verdict> run = null;
        for (Node n : g.items()) {
            if (run == null || "OR".equals(n.join())) {
                run = new ArrayList<>();
                runs.add(run);
            }
            run.add(n instanceof Group sub ? evaluate(sub) : evaluate((Condition) n));
        }
        if (runs.isEmpty()) return Verdict.FALSE;
        boolean anyUnknown = false;
        for (List<Verdict> r : runs) {
            Verdict v = and(r);
            if (v == Verdict.TRUE) return Verdict.TRUE;
            if (v == Verdict.UNKNOWN) anyUnknown = true;
        }
        return anyUnknown ? Verdict.UNKNOWN : Verdict.FALSE;
    }

    private static Verdict and(List<Verdict> vs) {
        boolean unknown = false;
        for (Verdict v : vs) {
            if (v == Verdict.FALSE) return Verdict.FALSE;    // a definite false decides it
            if (v == Verdict.UNKNOWN) unknown = true;
        }
        return unknown ? Verdict.UNKNOWN : Verdict.TRUE;
    }

    public Verdict evaluate(Condition c) {
        double l0 = value(c.left(), 0), r0 = value(c.right(), 0);
        if (Double.isNaN(l0) || Double.isNaN(r0)) return Verdict.UNKNOWN;
        boolean result;
        switch (c.op()) {
            case ">" -> result = l0 > r0;
            case "<" -> result = l0 < r0;
            case ">=" -> result = l0 >= r0;
            case "<=" -> result = l0 <= r0;
            case "=" -> result = Math.abs(l0 - r0) <= 1e-9 * Math.max(1, Math.max(Math.abs(l0), Math.abs(r0)));
            case "crosses_above", "crosses_below" -> {
                double l1 = value(c.left(), 1), r1 = value(c.right(), 1);
                if (Double.isNaN(l1) || Double.isNaN(r1)) return Verdict.UNKNOWN;
                result = "crosses_above".equals(c.op()) ? l0 > r0 && l1 <= r1 : l0 < r0 && l1 >= r1;
            }
            default -> { return Verdict.UNKNOWN; }
        }
        return result ? Verdict.TRUE : Verdict.FALSE;
    }
}
