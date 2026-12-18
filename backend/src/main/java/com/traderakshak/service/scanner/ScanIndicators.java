package com.traderakshak.service.scanner;

import java.util.Arrays;

/**
 * The one place the app's indicator formulas live: the scanner, the Qualified Stocks filter and
 * Telegram alerts call it directly, and TechnicalIndicatorEngine (screens, strategy conditions,
 * Market Intelligence) and the F&amp;O / sector services call it through thin adapters.
 * IndicatorReferenceTest checks it bar for bar against TA-Lib on three real stocks. (The Strategy
 * Builder's backtests run in their own Node.js engine, checked against the same values.)
 *
 * <p>Standard formulas, as TradingView and Chartink use them.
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

    /**
     * Wilder's moving average (RMA, alpha = 1/n), seeded with the plain average of the first n
     * values after any leading NaN. The smoothing behind RSI, ATR and ADX.
     */
    public static double[] rma(double[] x, int n) {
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
        double r = sum / n;
        out[s + n - 1] = r;
        for (int i = s + n; i < x.length; i++) {
            if (Double.isNaN(x[i])) return out;
            r = (r * (n - 1) + x[i]) / n;
            out[i] = r;
        }
        return out;
    }

    /** True range from the second bar on (the first has no previous close); NaN on bar 0. */
    public static double[] trueRange(double[] h, double[] l, double[] c) {
        double[] tr = nanArray(c.length);
        for (int i = 1; i < c.length; i++) {
            tr[i] = Math.max(h[i] - l[i], Math.max(Math.abs(h[i] - c[i - 1]), Math.abs(l[i] - c[i - 1])));
        }
        return tr;
    }

    /** ATR: Wilder's average of the true range, as TA-Lib and TradingView's ta.atr. */
    public static double[] atr(double[] h, double[] l, double[] c, int n) {
        return rma(trueRange(h, l, c), n);
    }

    /**
     * [+DI, -DI, ADX] by Wilder: +DM, -DM and TR each smoothed with RMA(n); DI = 100 x DM / TR;
     * DX = 100 x |+DI - -DI| / (+DI + -DI); ADX = RMA(DX, n). ADX needs about 2n bars.
     */
    public static double[][] dmi(double[] h, double[] l, double[] c, int n) {
        int len = c.length;
        double[] pdm = nanArray(len), mdm = nanArray(len);
        for (int i = 1; i < len; i++) {
            double up = h[i] - h[i - 1], down = l[i - 1] - l[i];
            pdm[i] = up > down && up > 0 ? up : 0;
            mdm[i] = down > up && down > 0 ? down : 0;
        }
        double[] tr = rma(trueRange(h, l, c), n), sp = rma(pdm, n), sm = rma(mdm, n);
        double[] pdi = nanArray(len), mdi = nanArray(len), dx = nanArray(len);
        for (int i = 0; i < len; i++) {
            if (Double.isNaN(tr[i])) continue;
            pdi[i] = tr[i] == 0 ? 0 : 100.0 * sp[i] / tr[i];
            mdi[i] = tr[i] == 0 ? 0 : 100.0 * sm[i] / tr[i];
            double sum = pdi[i] + mdi[i];
            dx[i] = sum == 0 ? 0 : 100.0 * Math.abs(pdi[i] - mdi[i]) / sum;
        }
        return new double[][]{pdi, mdi, rma(dx, n)};
    }

    /**
     * [line, direction] of the Supertrend, TradingView's ta.supertrend: bands hl2 +/- mult x ATR
     * (Wilder), each band only allowed to tighten while price stays inside it. Direction is +1
     * for an up trend (line under price) and -1 for a down trend.
     */
    public static double[][] supertrend(double[] h, double[] l, double[] c, int period, double mult) {
        int len = c.length;
        double[] a = atr(h, l, c, period), line = nanArray(len), dir = nanArray(len);
        double upper = Double.NaN, lower = Double.NaN;
        int d = -1;
        boolean first = true;
        for (int i = 0; i < len; i++) {
            if (Double.isNaN(a[i])) continue;
            double hl2 = (h[i] + l[i]) / 2, nu = hl2 + mult * a[i], nl = hl2 - mult * a[i];
            if (first) {
                upper = nu;
                lower = nl;
                d = c[i] > upper ? 1 : -1;
                first = false;
            } else {
                double prevUpper = upper, prevLower = lower;
                upper = nu < prevUpper || c[i - 1] > prevUpper ? nu : prevUpper;
                lower = nl > prevLower || c[i - 1] < prevLower ? nl : prevLower;
                if (d == -1 && c[i] > upper) d = 1;
                else if (d == 1 && c[i] < lower) d = -1;
            }
            line[i] = d == 1 ? lower : upper;
            dir[i] = d;
        }
        return new double[][]{line, dir};
    }

    /**
     * [upper, middle, lower] Bollinger Bands: middle = SMA(n), bands = middle +/- mult x the
     * population standard deviation of the same n closes (TA-Lib BBANDS and TradingView's ta.bb).
     */
    public static double[][] bollinger(double[] c, int n, double mult) {
        double[] mid = sma(c, n), up = nanArray(c.length), lo = nanArray(c.length);
        for (int i = 0; i < c.length; i++) {
            if (Double.isNaN(mid[i])) continue;
            double ss = 0;
            for (int j = i - n + 1; j <= i; j++) { double d = c[j] - mid[i]; ss += d * d; }
            double sd = Math.sqrt(ss / n);
            up[i] = mid[i] + mult * sd;
            lo[i] = mid[i] - mult * sd;
        }
        return new double[][]{up, mid, lo};
    }

    /**
     * Session VWAP: the running sum of typical price ((H + L + C) / 3) x volume over the running
     * sum of volume, starting again whenever {@code session[i]} differs from the bar before (one
     * value per trading day for intraday bars). NaN until the session has traded any volume.
     */
    public static double[] vwap(double[] h, double[] l, double[] c, double[] v, long[] session) {
        double[] out = nanArray(c.length);
        double pv = 0, vol = 0;
        for (int i = 0; i < c.length; i++) {
            if (i == 0 || session[i] != session[i - 1]) { pv = 0; vol = 0; }
            if (!Double.isNaN(v[i]) && v[i] > 0) {
                pv += (h[i] + l[i] + c[i]) / 3.0 * v[i];
                vol += v[i];
            }
            if (vol > 0) out[i] = pv / vol;
        }
        return out;
    }

    /** WMA: weights 1..n, the newest value weighted n (TA-Lib WMA). NaN while any value in the window is. */
    public static double[] wma(double[] x, int n) {
        double[] out = nanArray(x.length);
        if (n < 1) return out;
        double den = n * (n + 1) / 2.0;
        for (int i = n - 1; i < x.length; i++) {
            double num = 0;
            boolean ok = true;
            for (int j = 0; j < n && ok; j++) {
                double v = x[i - n + 1 + j];
                if (Double.isNaN(v)) ok = false; else num += v * (j + 1);
            }
            if (ok) out[i] = num / den;
        }
        return out;
    }

    /** Highest value of the last n (this one included); NaN while any value in the window is. */
    public static double[] highest(double[] x, int n) { return extreme(x, n, true); }

    /** Lowest value of the last n (this one included); NaN while any value in the window is. */
    public static double[] lowest(double[] x, int n) { return extreme(x, n, false); }

    private static double[] extreme(double[] x, int n, boolean high) {
        double[] out = nanArray(x.length);
        if (n < 1) return out;
        for (int i = n - 1; i < x.length; i++) {
            double m = high ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY;
            boolean ok = true;
            for (int j = i - n + 1; j <= i && ok; j++) {
                if (Double.isNaN(x[j])) ok = false;
                else m = high ? Math.max(m, x[j]) : Math.min(m, x[j]);
            }
            if (ok) out[i] = m;
        }
        return out;
    }

    /** x - x n bars ago. */
    public static double[] change(double[] x, int n) {
        double[] out = nanArray(x.length);
        if (n < 1) return out;
        for (int i = n; i < x.length; i++) out[i] = x[i] - x[i - n];
        return out;
    }

    /** Rate of change in per cent: 100 x (x - x n bars ago) / x n bars ago (TA-Lib ROC). NaN when that is 0. */
    public static double[] roc(double[] x, int n) {
        double[] out = nanArray(x.length);
        if (n < 1) return out;
        for (int i = n; i < x.length; i++) out[i] = x[i - n] == 0 ? Double.NaN : 100.0 * (x[i] - x[i - n]) / x[i - n];
        return out;
    }

    /** The newest value, NaN for an empty series. */
    public static double last(double[] x) {
        return x.length == 0 ? Double.NaN : x[x.length - 1];
    }

    /** A list of prices as an array; a null entry becomes NaN, so it is never read as zero. */
    public static double[] array(java.util.List<Double> x) {
        if (x == null) return new double[0];
        double[] a = new double[x.size()];
        for (int i = 0; i < a.length; i++) {
            Double v = x.get(i);
            a[i] = v == null ? Double.NaN : v;
        }
        return a;
    }
}
