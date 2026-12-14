package com.traderakshak.service.scanner;

import java.util.Arrays;

/**
 * Indicator series for the scanner, by the standard formulas TradingView and Chartink use.
 *
 * <p>Every function returns a series the same length as its input, aligned bar for bar, with
 * {@code NaN} where the value cannot be computed yet. Nothing is rounded on the way - rounding an
 * EMA at every step compounds, and MACD built from rounded EMAs can change sign on a low-priced
 * stock - and nothing is invented when history is short: no "last price" stand-in for an average,
 * no 50 for an RSI. An unknown value makes its condition unknown, which the scan reports.
 *
 * <ul>
 *   <li>SMA: arithmetic mean of the last n values.</li>
 *   <li>EMA: alpha = 2/(n+1), seeded with the SMA of the first n values.</li>
 *   <li>RSI: Wilder's smoothing (RMA, alpha = 1/n), seeded with the plain average of the first n
 *       gains and losses.</li>
 *   <li>MACD: EMA(fast) - EMA(slow); signal = EMA(signal) of the MACD line; histogram = line -
 *       signal.</li>
 *   <li>Slow stochastic: fast %K = 100 (C - LL(n)) / (HH(n) - LL(n)); slow %K = SMA(fast %K, s);
 *       %D = SMA(slow %K, s).</li>
 *   <li>Stochastic RSI: the stochastic formula on the RSI line instead of on price, %K = SMA(raw, k),
 *       %D = SMA(%K, d). The same values as the F&amp;O Volume Sell and Eligible sections.</li>
 * </ul>
 */
public final class ScanIndicators {

    private ScanIndicators() {}

    private static double[] nanArray(int n) {
        double[] a = new double[n];
        Arrays.fill(a, Double.NaN);
        return a;
    }

    public static double[] sma(double[] x, int n) {
        double[] out = nanArray(x.length);
        if (n < 1) return out;
        double sum = 0;
        int valid = 0;                                   // non-NaN values in the window
        for (int i = 0; i < x.length; i++) {
            if (!Double.isNaN(x[i])) { sum += x[i]; valid++; }
            if (i >= n) {
                double old = x[i - n];
                if (!Double.isNaN(old)) { sum -= old; valid--; }
            }
            if (i >= n - 1 && valid == n) out[i] = sum / n;
        }
        return out;
    }

    /** EMA seeded with the SMA of the first n values after any leading NaN. */
    public static double[] ema(double[] x, int n) {
        double[] out = nanArray(x.length);
        if (n < 1) return out;
        int s = 0;
        while (s < x.length && Double.isNaN(x[s])) s++;
        if (s + n > x.length) return out;
        double sum = 0;
        for (int i = s; i < s + n; i++) {
            if (Double.isNaN(x[i])) return out;
            sum += x[i];
        }
        double k = 2.0 / (n + 1);
        double e = sum / n;
        out[s + n - 1] = e;
        for (int i = s + n; i < x.length; i++) {
            if (Double.isNaN(x[i])) return out;          // a gap ends the series rather than bridging it
            e = x[i] * k + e * (1 - k);
            out[i] = e;
        }
        return out;
    }

    public static double[] rsi(double[] c, int n) {
        double[] out = nanArray(c.length);
        if (n < 1 || c.length <= n) return out;
        double gain = 0, loss = 0;
        for (int i = 1; i <= n; i++) {
            double d = c[i] - c[i - 1];
            if (d > 0) gain += d; else loss -= d;
        }
        double ag = gain / n, al = loss / n;
        out[n] = rsiOf(ag, al);
        for (int i = n + 1; i < c.length; i++) {
            double d = c[i] - c[i - 1];
            ag = (ag * (n - 1) + Math.max(d, 0)) / n;
            al = (al * (n - 1) + Math.max(-d, 0)) / n;
            out[i] = rsiOf(ag, al);
        }
        return out;
    }

    private static double rsiOf(double ag, double al) {
        // Exactly Pine's ta.rsi: down == 0 ? 100 : up == 0 ? 0 : 100 - 100 / (1 + up / down).
        if (al == 0) return 100.0;
        if (ag == 0) return 0.0;
        return 100.0 - 100.0 / (1 + ag / al);
    }

    /** [line, signal, histogram]. */
    public static double[][] macd(double[] c, int fast, int slow, int signal) {
        double[] f = ema(c, fast), s = ema(c, slow);
        double[] line = new double[c.length];
        for (int i = 0; i < c.length; i++) line[i] = f[i] - s[i];      // NaN wherever either is
        double[] sig = ema(line, signal);
        double[] hist = new double[c.length];
        for (int i = 0; i < c.length; i++) hist[i] = line[i] - sig[i];
        return new double[][]{line, sig, hist};
    }

    /** [slow %K, %D]. */
    public static double[][] slowStochastic(double[] h, double[] l, double[] c, int period, int smoothing) {
        double[] fastK = nanArray(c.length);
        for (int i = period - 1; i < c.length; i++) {
            double hh = Double.NEGATIVE_INFINITY, ll = Double.POSITIVE_INFINITY;
            for (int j = i - period + 1; j <= i; j++) {
                hh = Math.max(hh, h[j]);
                ll = Math.min(ll, l[j]);
            }
            fastK[i] = hh == ll ? Double.NaN : 100.0 * (c[i] - ll) / (hh - ll);
        }
        double[] k = sma(fastK, smoothing);
        double[] d = sma(k, smoothing);
        return new double[][]{k, d};
    }

    /** [%K, %D] of the Stochastic RSI. Unknown where the RSI did not move over the look-back. */
    public static double[][] stochasticRsi(double[] c, int rsiPeriod, int period, int smoothK, int smoothD) {
        double[] r = rsi(c, rsiPeriod);
        double[] raw = nanArray(c.length);
        for (int i = rsiPeriod + period - 1; i < c.length; i++) {
            double hi = Double.NEGATIVE_INFINITY, lo = Double.POSITIVE_INFINITY;
            for (int j = i - period + 1; j <= i; j++) {
                hi = Math.max(hi, r[j]);
                lo = Math.min(lo, r[j]);
            }
            raw[i] = hi == lo ? Double.NaN : 100.0 * (r[i] - lo) / (hi - lo);
        }
        double[] k = sma(raw, smoothK);
        return new double[][]{k, sma(k, smoothD)};
    }
}
