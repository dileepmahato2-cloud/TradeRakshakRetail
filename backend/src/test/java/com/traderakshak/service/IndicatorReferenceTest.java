package com.traderakshak.service;

import com.traderakshak.service.scanner.ScanIndicators;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.IntToDoubleFunction;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every indicator the app calculates, checked against TA-Lib 0.8.4 on three real NSE stocks.
 *
 * <p>The fixtures in {@code resources/indicators} are 416 stored daily candles each (1 Apr 2025 to
 * 4 Dec 2026) with TA-Lib's values next to them, made by {@code make_ref.py} in the same folder.
 * TA-Lib is not a dependency of the app: the values are produced once, outside it, and kept here.
 *
 * <p>Each indicator is computed the way the app calls it - on the closes up to that bar, oldest
 * first - and compared on the last {@link #COMPARED} bars, well past every warm-up. Tolerances are
 * the audit's: 0.01 for price-type values, 0.1 for 0-100 oscillators. Smoothed indicators
 * (Wilder, EMA) depend a little on their seed, which has faded long before the compared bars.
 */
class IndicatorReferenceTest {

    static final String[] STOCKS = {"RELIANCE", "TCS", "YESBANK"};
    static final int COMPARED = 200;
    static final double PRICE = 0.01, OSC = 0.1;

    final TechnicalIndicatorEngine e = new TechnicalIndicatorEngine();

    record Data(String symbol, int n, Map<String, double[]> col) {
        double[] c(String k) { return col.get(k); }
        List<Double> list(String k, int toInclusive) {
            double[] a = col.get(k);
            List<Double> out = new ArrayList<>(toInclusive + 1);
            for (int i = 0; i <= toInclusive; i++) out.add(a[i]);
            return out;
        }
    }

    static Data load(String symbol) throws Exception {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                IndicatorReferenceTest.class.getResourceAsStream("/indicators/" + symbol + "-ref.csv"),
                StandardCharsets.UTF_8))) {
            String[] head = r.readLine().split(",");
            List<String[]> rows = new ArrayList<>();
            for (String line; (line = r.readLine()) != null; ) rows.add(line.split(",", -1));
            Map<String, double[]> col = new LinkedHashMap<>();
            for (int j = 1; j < head.length; j++) {
                double[] a = new double[rows.size()];
                for (int i = 0; i < rows.size(); i++) {
                    String s = j < rows.get(i).length ? rows.get(i)[j] : "";
                    a[i] = s.isEmpty() ? Double.NaN : Double.parseDouble(s);
                }
                col.put(head[j], a);
            }
            return new Data(symbol, rows.size(), col);
        }
    }

    /** Largest |app - TA-Lib| over the compared bars; NaN on either side counts as a failure. */
    static double maxDiff(Data d, String ref, IntToDoubleFunction app) {
        double[] want = d.c(ref);
        double worst = 0;
        for (int i = d.n() - COMPARED; i < d.n(); i++) {
            double got = app.applyAsDouble(i);
            if (Double.isNaN(got) || Double.isNaN(want[i])) return Double.POSITIVE_INFINITY;
            worst = Math.max(worst, Math.abs(got - want[i]));
        }
        return worst;
    }

    final List<String> report = new ArrayList<>();
    final List<String> failures = new ArrayList<>();

    void check(Data d, String name, String ref, double tol, IntToDoubleFunction app) {
        double m = maxDiff(d, ref, app);
        String line = String.format("%-9s %-44s max diff %-10s tol %s", d.symbol(), name,
            Double.isInfinite(m) ? "missing" : String.format("%.5f", m), tol);
        report.add(line);
        if (!(m <= tol)) failures.add(line);
    }

    @Test
    void everyIndicatorMatchesTaLib() throws Exception {
        for (String s : STOCKS) {
            Data d = load(s);
            double[] h = d.c("high"), l = d.c("low"), c = d.c("close"), v = d.c("volume");

            // ── TechnicalIndicatorEngine: screens, strategy conditions, Market Intelligence ──
            check(d, "engine.rsiExact(14)", "rsi14", OSC, i -> e.rsiExact(d.list("close", i), 14));
            check(d, "engine.rsi(14) (1 dp)", "rsi14", OSC, i -> e.rsi(d.list("close", i), 14));
            check(d, "engine.sma(20)", "sma20", PRICE, i -> e.sma(d.list("close", i), 20));
            check(d, "engine.sma(200)", "sma200", PRICE, i -> e.sma(d.list("close", i), 200));
            check(d, "engine.ema(20)", "ema20", PRICE, i -> e.ema(d.list("close", i), 20));
            check(d, "engine.ema(50)", "ema50", PRICE, i -> e.ema(d.list("close", i), 50));
            check(d, "engine.wma(20)", "wma20", PRICE, i -> e.wma(d.list("close", i), 20));
            check(d, "engine.macd line", "macd", PRICE, i -> e.macd(d.list("close", i), 12, 26, 9)[0]);
            check(d, "engine.macd signal", "macd_signal", PRICE, i -> e.macd(d.list("close", i), 12, 26, 9)[1]);
            check(d, "engine.macd histogram", "macd_hist", PRICE, i -> e.macd(d.list("close", i), 12, 26, 9)[2]);
            check(d, "engine.bollinger upper", "bb_upper", PRICE, i -> e.bollingerBands(d.list("close", i), 20, 2)[0]);
            check(d, "engine.bollinger lower", "bb_lower", PRICE, i -> e.bollingerBands(d.list("close", i), 20, 2)[2]);
            check(d, "engine.atr(14)", "atr14", PRICE, i -> e.atr(d.list("high", i), d.list("low", i), d.list("close", i), 14));
            check(d, "engine.adx(14)", "adx14", OSC, i -> e.adx(d.list("high", i), d.list("low", i), d.list("close", i), 14));
            check(d, "engine.dmi +DI(14)", "plus_di14", OSC, i -> e.dmi(d.list("high", i), d.list("low", i), d.list("close", i), 14)[0]);
            check(d, "engine.dmi -DI(14)", "minus_di14", OSC, i -> e.dmi(d.list("high", i), d.list("low", i), d.list("close", i), 14)[1]);
            check(d, "engine.stochastic(14,3,3) %K", "stoch_k", OSC, i -> e.stochastic(d.list("high", i), d.list("low", i), d.list("close", i), 14, 3, 3)[0]);
            check(d, "engine.stochastic(14,3,3) %D", "stoch_d", OSC, i -> e.stochastic(d.list("high", i), d.list("low", i), d.list("close", i), 14, 3, 3)[1]);
            check(d, "engine.stochasticRsi(14,28,3,3) %K", "stochrsi28_k", OSC, i -> e.stochasticRsi(d.list("close", i), 14, 28, 3, 3)[0]);
            check(d, "engine.stochasticRsi(14,28,3,3) %D", "stochrsi28_d", OSC, i -> e.stochasticRsi(d.list("close", i), 14, 28, 3, 3)[1]);
            check(d, "engine.stochasticRsi(14,14) %K (2-arg)", "stochrsi_k", OSC, i -> e.stochasticRsi(d.list("close", i), 14, 14)[0]);
            check(d, "engine.stochasticRsi(14,14) %D (2-arg)", "stochrsi_d", OSC, i -> e.stochasticRsi(d.list("close", i), 14, 14)[1]);
            check(d, "engine.cci(20)", "cci20", OSC, i -> e.cci(d.list("high", i), d.list("low", i), d.list("close", i), 20));
            check(d, "engine.williamsR(14)", "willr14", OSC, i -> e.williamsR(d.list("high", i), d.list("low", i), d.list("close", i), 14));
            check(d, "engine.mfi(14)", "mfi14", OSC, i -> e.mfi(d.list("high", i), d.list("low", i), d.list("close", i), d.list("volume", i), 14));
            // OBV starts at 0 on the first bar, as TradingView; TA-Lib starts at the first bar's volume.
            check(d, "engine.obv (+ first volume)", "obv", 1, i -> e.obv(d.list("close", i), d.list("volume", i)) + v[0]);
            check(d, "engine.supertrend(10,3)", "supertrend10_3", PRICE, i -> e.supertrend(d.list("high", i), d.list("low", i), d.list("close", i), 10, 3)[0]);
            check(d, "engine.supertrend(10,3) direction", "supertrend_dir", 0, i -> e.supertrend(d.list("high", i), d.list("low", i), d.list("close", i), 10, 3)[1]);
            check(d, "engine.parabolicSar", "sar", PRICE, i -> e.parabolicSar(d.list("high", i), d.list("low", i), d.list("close", i), 0.02, 0.02, 0.2)[0]);

            // ── Market Intelligence stock health: RSI on the 250 sessions it reads ──
            check(d, "stock health RSI (250 closes)", "rsi14", OSC, i -> e.rsi(d.list("close", i).subList(Math.max(0, i - 249), i + 1), 14));
            check(d, "engine.supertrendBullish(10,3)", "supertrend_dir", 0,
                i -> e.supertrendBullish(d.list("high", i), d.list("low", i), d.list("close", i), 10, 3) ? 1 : -1);

            // ── The new shared ATR / DMI / Supertrend in ScanIndicators ──
            double[] sAtr = ScanIndicators.atr(h, l, c, 14);
            double[][] sDmi = ScanIndicators.dmi(h, l, c, 14);
            double[][] sSt = ScanIndicators.supertrend(h, l, c, 10, 3);
            check(d, "scanner atr(14)", "atr14", PRICE, i -> sAtr[i]);
            check(d, "scanner adx(14)", "adx14", OSC, i -> sDmi[2][i]);
            check(d, "scanner +DI(14)", "plus_di14", OSC, i -> sDmi[0][i]);
            check(d, "scanner -DI(14)", "minus_di14", OSC, i -> sDmi[1][i]);
            check(d, "scanner supertrend(10,3)", "supertrend10_3", PRICE, i -> sSt[0][i]);
            check(d, "scanner supertrend direction", "supertrend_dir", 0, i -> sSt[1][i]);

            // ── ScanIndicators: the Strategy Builder scanner and the Qualified Stocks base filter ──
            double[] sRsi = ScanIndicators.rsi(c, 14), sSma = ScanIndicators.sma(c, 20), sEma = ScanIndicators.ema(c, 20);
            double[][] sMacd = ScanIndicators.macd(c, 12, 26, 9);
            double[][] sSto = ScanIndicators.slowStochastic(h, l, c, 14, 3);
            double[][] sSr = ScanIndicators.stochasticRsi(c, 14, 14, 3, 3);
            double[][] sBb = ScanIndicators.bollinger(c, 20, 2);
            check(d, "scanner bollinger upper", "bb_upper", PRICE, i -> sBb[0][i]);
            check(d, "scanner bollinger middle", "bb_mid", PRICE, i -> sBb[1][i]);
            check(d, "scanner bollinger lower", "bb_lower", PRICE, i -> sBb[2][i]);
            check(d, "scanner macd histogram", "macd_hist", PRICE, i -> sMacd[2][i]);
            double[] sWma = ScanIndicators.wma(c, 20);
            check(d, "scanner wma(20)", "wma20", PRICE, i -> sWma[i]);
            check(d, "scanner rsi(14)", "rsi14", OSC, i -> sRsi[i]);
            check(d, "scanner sma(20)", "sma20", PRICE, i -> sSma[i]);
            check(d, "scanner ema(20)", "ema20", PRICE, i -> sEma[i]);
            check(d, "scanner macd line", "macd", PRICE, i -> sMacd[0][i]);
            check(d, "scanner macd signal", "macd_signal", PRICE, i -> sMacd[1][i]);
            check(d, "scanner slow stochastic %K", "stoch_k", OSC, i -> sSto[0][i]);
            check(d, "scanner slow stochastic %D", "stoch_d", OSC, i -> sSto[1][i]);
            check(d, "scanner stoch RSI(14,14,3,3) %K", "stochrsi_k", OSC, i -> sSr[0][i]);
            check(d, "scanner stoch RSI(14,14,3,3) %D", "stochrsi_d", OSC, i -> sSr[1][i]);

            // ── Copies in other services ──
            SectorTrendService st = new SectorTrendService();
            check(d, "SectorTrendService.rsi(14)", "rsi14", OSC, i -> st.rsi(d.list("close", i), 14));
            check(d, "SectorTrendService.ema(20)", "ema20", PRICE, i -> st.ema(d.list("close", i), 20));
            check(d, "FnoSellRules.ema(20)", "ema20", PRICE, i -> FnoSellRules.ema(d.list("close", i), 20));
        }
        report.forEach(System.out::println);
        assertTrue(failures.isEmpty(), "Indicators off TA-Lib:\n" + String.join("\n", failures));
    }

    /** Five sample values per indicator, app beside TA-Lib, for the audit report (target/indicator-samples.csv). */
    @Test
    void writeSamples() throws Exception {
        Data d = load("RELIANCE");
        String[][] rows = {
            {"RSI 14", "rsi14"}, {"SMA 20", "sma20"}, {"EMA 20", "ema20"}, {"MACD 12,26,9 line", "macd"},
            {"Bollinger 20,2 upper", "bb_upper"}, {"ATR 14", "atr14"}, {"ADX 14", "adx14"},
            {"Stochastic 14,3,3 %K", "stoch_k"}, {"Stoch RSI 14,28,3,3 %K", "stochrsi28_k"},
            {"Stoch RSI 14,14,3,3 %K", "stochrsi_k"}, {"Supertrend 10,3", "supertrend10_3"}};
        StringBuilder out = new StringBuilder("indicator,bar,app,ta_lib\n");
        for (String[] r : rows) {
            for (int i = d.n() - 5; i < d.n(); i++) {
                List<Double> h = d.list("high", i), l = d.list("low", i), c = d.list("close", i);
                double app = switch (r[1]) {
                    case "rsi14" -> e.rsiExact(c, 14);
                    case "sma20" -> e.sma(c, 20);
                    case "ema20" -> e.ema(c, 20);
                    case "macd" -> e.macd(c, 12, 26, 9)[0];
                    case "bb_upper" -> e.bollingerBands(c, 20, 2)[0];
                    case "atr14" -> e.atr(h, l, c, 14);
                    case "adx14" -> e.adx(h, l, c, 14);
                    case "stoch_k" -> e.stochastic(h, l, c, 14, 3, 3)[0];
                    case "stochrsi28_k" -> e.stochasticRsi(c, 14, 28, 3, 3)[0];
                    case "stochrsi_k" -> e.stochasticRsi(c, 14, 14)[0];
                    default -> e.supertrend(h, l, c, 10, 3)[0];
                };
                out.append(r[0]).append(',').append(i + 1).append(',')
                   .append(String.format("%.4f", app)).append(',').append(String.format("%.4f", d.c(r[1])[i])).append('\n');
            }
        }
        java.nio.file.Files.writeString(java.nio.file.Path.of("target", "indicator-samples.csv"), out);
    }

    static List<Double> repeat(double v, int n) { return new ArrayList<>(Collections.nCopies(n, v)); }

    @Test
    void fewerBarsThanThePeriodGiveNoValue() {
        List<Double> ten = new ArrayList<>();
        for (int i = 0; i < 10; i++) ten.add(100.0 + i);
        assertTrue(e.rsiExact(ten, 14) == null, "RSI on 10 closes");
        assertTrue(Double.isNaN(ScanIndicators.last(ScanIndicators.rsi(ScanIndicators.array(ten), 14))));
        assertTrue(Double.isNaN(ScanIndicators.last(ScanIndicators.ema(ScanIndicators.array(ten), 20))));
        assertTrue(Double.isNaN(ScanIndicators.last(ScanIndicators.atr(ScanIndicators.array(ten),
            ScanIndicators.array(ten), ScanIndicators.array(ten), 14))));
        assertTrue(e.stochasticRsi(ten, 14, 28, 3, 3) == null, "Stoch RSI on 10 closes");
        assertTrue(Double.isNaN(e.stochasticRsi(ten, 14, 14)[0]), "2-arg Stoch RSI on 10 closes");
        assertTrue(!e.supertrendBullish(ten, ten, ten, 10, 3), "no trend claimed without data");

        Map<String, Object> all = e.computeAll(ten, ten, ten, ten, repeat(1000, 10));
        assertTrue(all.get("rsi_14") == null && all.get("sma_200") == null && all.get("adx_14") == null,
            "computeAll reports not enough data, not 50 / last price / 25: " + all);
        assertTrue(((List<?>) all.get("insufficient_data")).contains("ema_50"));
    }

    @Test
    void flatPrices() {
        List<Double> flat = repeat(250.0, 60);
        // Pine's ta.rsi convention: no losses means 100. TA-Lib gives 0 and the Strategy Builder
        // engine 50 on a perfectly flat series; the audit report lists this difference.
        assertTrue(e.rsiExact(flat, 14) == 100.0);
        assertTrue(e.ema(flat, 20) == 250.0 && e.sma(flat, 20) == 250.0);
        assertTrue(e.atr(flat, flat, flat, 14) == 0.0);
        assertTrue(e.stochasticRsi(flat, 14, 28, 3, 3) == null, "RSI did not move: Stoch RSI unknown");
        double[] bb = e.bollingerBands(flat, 20, 2);
        assertTrue(bb[0] == 250.0 && bb[2] == 250.0, "zero width bands");
    }

    @Test
    void aBigGapIsCarriedThroughTheTrueRange() {
        List<Double> c = repeat(100.0, 30), h = repeat(101.0, 30), l = repeat(99.0, 30);
        c.add(130.0); h.add(131.0); l.add(129.0);      // a 30% gap up
        // True range of the gap bar is 131 - 100 = 31, not the bar's own 2-point range.
        double atr = e.atr(h, l, c, 14);
        double want = (2.0 * 13 + 31) / 14;
        assertTrue(Math.abs(atr - want) < 0.01, "ATR after a gap " + atr + " vs " + want);
        assertTrue(e.rsiExact(c, 14) == 100.0);
    }

    @Test
    void aMissingPriceIsNeverReadAsZero() {
        List<Double> c = new ArrayList<>(repeat(100.0, 40));
        c.set(35, null);
        assertTrue(e.rsiExact(c, 14) == null, "a null close makes RSI unknown, not a crash to 0");
    }
}
