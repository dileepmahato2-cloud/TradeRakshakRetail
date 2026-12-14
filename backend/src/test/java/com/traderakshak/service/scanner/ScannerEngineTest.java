package com.traderakshak.service.scanner;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ScannerEngineTest {

    private static final ObjectMapper M = new ObjectMapper();

    private static Candles candles(LocalDate start, double[] closes) {
        int n = closes.length;
        LocalDate[] d = new LocalDate[n];
        double[] o = new double[n], h = new double[n], l = new double[n], v = new double[n];
        LocalDate day = start;
        for (int i = 0; i < n; i++) {
            while (day.getDayOfWeek().getValue() >= 6) day = day.plusDays(1);
            d[i] = day;
            o[i] = closes[i];
            h[i] = closes[i] + 1;
            l[i] = closes[i] - 1;
            v[i] = 1000 + i;
            day = day.plusDays(1);
        }
        return new Candles(d, o, h, l, closes.clone(), v);
    }

    // ── candles ──────────────────────────────────────────────────────────────

    @Test
    void weeklyBarsFollowTheCalendarWeekIncludingAHolidayWeek() {
        // Mon 2026-11-02 .. Fri 11-06 (5), then Mon 11-09 .. Thu 11-12 (4: Friday a holiday), then Mon 11-16.
        LocalDate[] d = {
            LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 3), LocalDate.of(2026, 11, 4), LocalDate.of(2026, 11, 5),
            LocalDate.of(2026, 11, 6), LocalDate.of(2026, 11, 9), LocalDate.of(2026, 11, 10), LocalDate.of(2026, 11, 11),
            LocalDate.of(2026, 11, 12), LocalDate.of(2026, 11, 16)};
        double[] o = {10, 11, 12, 13, 14, 20, 21, 22, 23, 30};
        double[] h = {15, 16, 17, 18, 19, 25, 29, 27, 28, 35};
        double[] l = {9, 8, 10, 11, 12, 19, 18, 20, 21, 29};
        double[] c = {11, 12, 13, 14, 15, 21, 22, 23, 24, 31};
        double[] v = {1, 1, 1, 1, 1, 2, 2, 2, 2, 7};
        Candles w = new Candles(d, o, h, l, c, v).weekly();
        assertEquals(3, w.size());
        assertEquals(LocalDate.of(2026, 11, 12), w.date[1]);
        assertEquals(20, w.open[1]);
        assertEquals(29, w.high[1]);
        assertEquals(18, w.low[1]);
        assertEquals(24, w.close[1]);
        assertEquals(8, w.volume[1]);
        assertEquals(31, w.close[2], "the running week is the last bar");
    }

    @Test
    void monthlyBarsSplitAtTheMonthEvenMidWeek() {
        LocalDate[] d = {LocalDate.of(2026, 9, 29), LocalDate.of(2026, 9, 30), LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 2)};
        double[] x = {1, 2, 3, 4};
        Candles m = new Candles(d, x, x, x, x, x).monthly();
        assertEquals(2, m.size());
        assertEquals(2, m.close[0]);
        assertEquals(3, m.open[1]);
        assertEquals(7, m.volume[1]);
    }

    // ── indicators ───────────────────────────────────────────────────────────

    @Test
    void smaAndEmaAreUnknownUntilThereIsEnoughHistory() {
        double[] x = {1, 2, 3, 4, 5};
        double[] s = ScanIndicators.sma(x, 3);
        assertTrue(Double.isNaN(s[1]));
        assertEquals(2.0, s[2], 1e-12);
        assertEquals(4.0, s[4], 1e-12);
        double[] e = ScanIndicators.ema(x, 3);
        assertTrue(Double.isNaN(e[1]));
        assertEquals(2.0, e[2], 1e-12, "seeded with the SMA");
        assertEquals(4 * 0.5 + 2 * 0.5, e[3], 1e-12);
        assertTrue(Double.isNaN(ScanIndicators.ema(new double[]{1, 2}, 3)[1]), "no stand-in value when history is short");
    }

    @Test
    void emaIsNotRoundedAtEachStep() {
        double[] x = {1.003, 1.004, 1.006, 1.001, 1.009, 1.002};
        double[] e = ScanIndicators.ema(x, 2);
        double k = 2.0 / 3, v = (1.003 + 1.004) / 2;
        for (int i = 2; i < x.length; i++) v = x[i] * k + v * (1 - k);
        assertEquals(v, e[x.length - 1], 1e-15);
    }

    @Test
    void rsiUsesWilderSmoothing() {
        double[] c = {44.34, 44.09, 44.15, 43.61, 44.33, 44.83, 45.10, 45.42, 45.84, 46.08, 45.89, 46.03, 45.61,
            46.28, 46.28, 46.00, 46.03, 46.41, 46.22, 45.64};
        double[] r = ScanIndicators.rsi(c, 14);
        assertTrue(Double.isNaN(r[13]));
        // Independent recomputation.
        double g = 0, l = 0;
        for (int i = 1; i <= 14; i++) { double d = c[i] - c[i - 1]; if (d > 0) g += d; else l -= d; }
        g /= 14; l /= 14;
        assertEquals(100 - 100 / (1 + g / l), r[14], 1e-12);
        for (int i = 15; i < c.length; i++) {
            double d = c[i] - c[i - 1];
            g = (g * 13 + Math.max(d, 0)) / 14;
            l = (l * 13 + Math.max(-d, 0)) / 14;
        }
        assertEquals(100 - 100 / (1 + g / l), r[c.length - 1], 1e-12);
        assertEquals(100.0, ScanIndicators.rsi(new double[]{1, 2, 3, 4}, 2)[3], 1e-12, "only gains");
    }

    @Test
    void macdSignalIsAnEmaOfTheMacdLineAndHistogramTheirDifference() {
        double[] c = new double[80];
        for (int i = 0; i < c.length; i++) c[i] = 100 + 10 * Math.sin(i / 5.0) + i * 0.2;
        double[][] m = ScanIndicators.macd(c, 12, 26, 9);
        assertTrue(Double.isNaN(m[0][24]));
        assertFalse(Double.isNaN(m[0][25]));
        assertTrue(Double.isNaN(m[1][32]));
        assertFalse(Double.isNaN(m[1][33]), "signal starts after 26 + 9 - 1 bars");
        double[] f = ScanIndicators.ema(c, 12), s = ScanIndicators.ema(c, 26);
        int last = c.length - 1;
        assertEquals(f[last] - s[last], m[0][last], 1e-12);
        assertEquals(m[0][last] - m[1][last], m[2][last], 1e-12);
    }

    @Test
    void slowStochasticSmoothsKThenAveragesItForD() {
        double[] h = {10, 12, 11, 13, 14, 13, 15, 16};
        double[] l = {8, 9, 9, 10, 11, 11, 12, 13};
        double[] c = {9, 11, 10, 12, 13, 12, 14, 15};
        double[][] st = ScanIndicators.slowStochastic(h, l, c, 3, 2);
        double fk6 = 100 * (14 - 11) / (15 - 11.0), fk7 = 100 * (15 - 11) / (16 - 11.0);
        assertEquals((fk6 + fk7) / 2, st[0][7], 1e-12);
        assertEquals((st[0][6] + st[0][7]) / 2, st[1][7], 1e-12);
    }

    @Test
    void stochasticRsiMatchesTheFnoAndEligibleSections() {
        java.util.Random rnd = new java.util.Random(4);
        var engine = new com.traderakshak.service.TechnicalIndicatorEngine();
        for (int n = 0; n < 200; n++) {
            double[] c = new double[120];
            double v = 500;
            List<Double> list = new ArrayList<>();
            for (int i = 0; i < c.length; i++) { c[i] = v *= 1 + rnd.nextGaussian() * 0.01; list.add(c[i]); }
            double[][] s = ScanIndicators.stochasticRsi(c, 14, 28, 3, 3);
            double[] x = engine.stochasticRsi(list, 14, 28, 3, 3);
            assertEquals(x[0], s[0][119], 1e-6);
            assertEquals(x[1], s[1][119], 1e-6);
            assertEquals(x[2], s[0][118], 1e-6);
            assertEquals(x[3], s[1][118], 1e-6);
            assertTrue(Double.isNaN(s[0][42]) && !Double.isNaN(s[0][43]), "%K needs 14 + 28 + 3 - 1 candles");
            assertTrue(Double.isNaN(s[1][44]) && !Double.isNaN(s[1][45]));
        }
    }

    @Test
    void stochasticRsiIsOfferedAndReadable() throws Exception {
        String k = "{'kind':'indicator','indicator':'STOCH_RSI_K'}", d = "{'kind':'indicator','indicator':'STOCH_RSI_D'}";
        ScanModel.Group g = parse("{'items':[" + cond("AND", k, "crosses_below", d) + "," + cond("AND", k, ">", num(80)) + "]}");
        assertEquals("Daily Stoch RSI %K(14,28,3,3) Crosses Below Daily Stoch RSI %D(14,28,3,3) AND Daily Stoch RSI %K(14,28,3,3) > 80",
            ScanModel.describe(g));
        assertEquals(ScanEngine.Verdict.UNKNOWN, new ScanEngine(candles(LocalDate.of(2026, 11, 2), new double[]{10, 11, 12})).evaluate(g));
    }

    // ── engine ───────────────────────────────────────────────────────────────

    private static JsonNode def(String json) throws Exception {
        return M.readTree(json.replace('\'', '"'));
    }

    private static ScanModel.Group parse(String json) throws Exception {
        List<String> errors = new ArrayList<>();
        ScanModel.Group g = ScanModel.parse(def(json), errors);
        assertEquals(List.of(), errors);
        return g;
    }

    private static final String CLOSE = "{'kind':'price','field':'close'}";

    private static String num(double v) {
        return "{'kind':'number','value':" + v + "}";
    }

    private static String cond(String join, String left, String op, String right) {
        return "{'type':'condition','join':'" + join + "','left':" + left + ",'op':'" + op + "','right':" + right + "}";
    }

    @Test
    void andBindsTighterThanOrAndBracketsGroup() throws Exception {
        Candles c = candles(LocalDate.of(2026, 11, 2), new double[]{10, 11, 12});
        ScanEngine e = new ScanEngine(c);
        // close>100 AND close>5 OR close<20  ->  (false AND true) OR true  -> true
        assertEquals(ScanEngine.Verdict.TRUE, e.evaluate(parse("{'items':[" + cond("AND", CLOSE, ">", num(100)) + ","
            + cond("AND", CLOSE, ">", num(5)) + "," + cond("OR", CLOSE, "<", num(20)) + "]}")));
        // close>100 AND (close>5 OR close<20)  ->  false
        assertEquals(ScanEngine.Verdict.FALSE, e.evaluate(parse("{'items':[" + cond("AND", CLOSE, ">", num(100)) + ","
            + "{'type':'group','join':'AND','items':[" + cond("AND", CLOSE, ">", num(5)) + "," + cond("OR", CLOSE, "<", num(20)) + "]}]}")));
    }

    @Test
    void offsetMultiplierAndCrossingsReadTheRightBars() throws Exception {
        Candles c = candles(LocalDate.of(2026, 11, 2), new double[]{10, 9, 12});
        ScanEngine e = new ScanEngine(c);
        String prev = "{'kind':'price','field':'close','offset':1}";
        assertEquals(ScanEngine.Verdict.TRUE, e.evaluate(parse("{'items':[" + cond("AND", prev, "=", num(9)) + "]}")));
        String closeX = "{'kind':'price','field':'close','multiplier':1.5}";
        assertEquals(ScanEngine.Verdict.TRUE, e.evaluate(parse("{'items':[" + cond("AND", closeX, "=", num(18)) + "]}")));
        assertEquals(ScanEngine.Verdict.TRUE, e.evaluate(parse("{'items':[" + cond("AND", CLOSE, "crosses_above", num(10)) + "]}")));
        assertEquals(ScanEngine.Verdict.FALSE, e.evaluate(parse("{'items':[" + cond("AND", CLOSE, "crosses_below", num(10)) + "]}")));
    }

    @Test
    void tooLittleHistoryIsUnknownNotAPass() throws Exception {
        Candles c = candles(LocalDate.of(2026, 11, 2), new double[]{10, 11, 12});
        ScanEngine e = new ScanEngine(c);
        String rsi = "{'kind':'indicator','indicator':'RSI','params':{'period':14}}";
        assertEquals(ScanEngine.Verdict.UNKNOWN, e.evaluate(parse("{'items':[" + cond("AND", rsi, "<", num(60)) + "]}")));
        // ...but a definite FALSE elsewhere in the AND still decides it.
        assertEquals(ScanEngine.Verdict.FALSE, e.evaluate(parse("{'items':[" + cond("AND", rsi, "<", num(60)) + ","
            + cond("AND", CLOSE, ">", num(100)) + "]}")));
    }

    @Test
    void readableTextNamesTimeframeOffsetParamsAndMultiplier() throws Exception {
        String wClose = "{'kind':'price','timeframe':'W','field':'close'}";
        String wEma = "{'kind':'indicator','timeframe':'W','indicator':'EMA','params':{'source':'close','period':20}}";
        String vol = "{'kind':'price','field':'volume'}";
        String smaVol = "{'kind':'indicator','indicator':'SMA','params':{'source':'volume','period':20},'multiplier':1.5}";
        String k1 = "{'kind':'indicator','indicator':'STOCH_K','offset':1,'params':{'period':14,'smoothing':3}}";
        String d1 = "{'kind':'indicator','indicator':'STOCH_D','offset':1,'params':{'period':14,'smoothing':3}}";
        ScanModel.Group g = parse("{'items':[" + cond("AND", wClose, "<", wEma) + "," + cond("AND", vol, ">", smaVol)
            + "," + cond("OR", k1, "<=", d1) + "]}");
        assertEquals("Weekly Close < Weekly EMA(Close,20) AND Daily Volume > Daily SMA(Volume,20) × 1.5 "
            + "OR 1 day ago Daily Slow Stoch %K(14,3) <= 1 day ago Daily Slow Stoch %D(14,3)", ScanModel.describe(g));
    }

    @Test
    void invalidDefinitionsAreReportedWithTheirPlace() throws Exception {
        List<String> errors = new ArrayList<>();
        ScanModel.parse(def("{'items':[" + cond("AND", "{'kind':'indicator','indicator':'MACD_LINE','params':{'fast':30,'slow':26,'signal':9}}",
            "??", num(0)) + "]}"), errors);
        assertTrue(errors.stream().anyMatch(s -> s.contains("Unknown operator") && s.contains("(condition 1)")), errors.toString());
        assertTrue(errors.stream().anyMatch(s -> s.contains("MACD fast must be below slow")), errors.toString());
        errors.clear();
        ScanModel.parse(def("{'items':[]}"), errors);
        assertEquals(List.of("Add at least one condition."), errors);
    }
}
