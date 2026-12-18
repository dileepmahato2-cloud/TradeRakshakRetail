package com.traderakshak.service.chart;

import com.traderakshak.service.chart.ChartDataProvider.ChartBar;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The Chart's indicators: the list is read safely, and the values the chart draws are TA-Lib's
 * (the same fixtures as IndicatorReferenceTest: RELIANCE, TCS, YESBANK, 416 daily candles each).
 */
class ChartIndicatorsTest {

    static final String[] STOCKS = {"RELIANCE", "TCS", "YESBANK"};
    static final int COMPARED = 200;

    record Ref(List<ChartBar> bars, Map<String, double[]> col) {}

    static Ref load(String symbol) throws Exception {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                ChartIndicatorsTest.class.getResourceAsStream("/indicators/" + symbol + "-ref.csv"), StandardCharsets.UTF_8))) {
            String[] head = r.readLine().split(",");
            List<String[]> rows = new ArrayList<>();
            for (String line; (line = r.readLine()) != null; ) rows.add(line.split(",", -1));
            Map<String, double[]> col = new HashMap<>();
            for (int j = 1; j < head.length; j++) {
                double[] a = new double[rows.size()];
                for (int i = 0; i < rows.size(); i++) {
                    String s = j < rows.get(i).length ? rows.get(i)[j] : "";
                    a[i] = s.isEmpty() ? Double.NaN : Double.parseDouble(s);
                }
                col.put(head[j], a);
            }
            List<ChartBar> bars = new ArrayList<>();
            for (int i = 0; i < rows.size(); i++)
                bars.add(new ChartBar(LocalDate.parse(rows.get(i)[0]).atStartOfDay(), col.get("open")[i], col.get("high")[i],
                    col.get("low")[i], col.get("close")[i], (long) col.get("volume")[i]));
            return new Ref(bars, col);
        }
    }

    static void same(String what, double[] got, double[] want, double tol) {
        int n = got.length;
        for (int i = n - COMPARED; i < n; i++) {
            assertFalse(Double.isNaN(got[i]) || Double.isNaN(want[i]), what + " has no value at bar " + i);
            assertEquals(want[i], got[i], tol, what + " at bar " + i);
        }
    }

    @Test
    void chartValuesMatchTaLibOnThreeStocks() throws Exception {
        List<ChartIndicators.Spec> specs = ChartIndicators.parse("sma:20,sma:50,ema:20,ema:50,bb:20:2,rsi:14,stochrsi:14:14:3:3,macd:12:26:9,atr:14", false);
        for (String s : STOCKS) {
            Ref ref = load(s);
            Map<String, Map<String, double[]>> v = ChartIndicators.compute(specs, ref.bars());
            same(s + " SMA 20", v.get("sma:20").get("value"), ref.col().get("sma20"), 0.01);
            same(s + " SMA 50", v.get("sma:50").get("value"), ref.col().get("sma50"), 0.01);
            same(s + " EMA 20", v.get("ema:20").get("value"), ref.col().get("ema20"), 0.01);
            same(s + " EMA 50", v.get("ema:50").get("value"), ref.col().get("ema50"), 0.01);
            same(s + " BB upper", v.get("bb:20:2").get("upper"), ref.col().get("bb_upper"), 0.01);
            same(s + " BB middle", v.get("bb:20:2").get("middle"), ref.col().get("bb_mid"), 0.01);
            same(s + " BB lower", v.get("bb:20:2").get("lower"), ref.col().get("bb_lower"), 0.01);
            same(s + " RSI 14", v.get("rsi:14").get("value"), ref.col().get("rsi14"), 0.1);
            same(s + " Stoch RSI %K", v.get("stochrsi:14:14:3:3").get("k"), ref.col().get("stochrsi_k"), 0.1);
            same(s + " Stoch RSI %D", v.get("stochrsi:14:14:3:3").get("d"), ref.col().get("stochrsi_d"), 0.1);
            same(s + " MACD", v.get("macd:12:26:9").get("macd"), ref.col().get("macd"), 0.01);
            same(s + " MACD average line", v.get("macd:12:26:9").get("average"), ref.col().get("macd_signal"), 0.01);
            same(s + " MACD histogram", v.get("macd:12:26:9").get("histogram"), ref.col().get("macd_hist"), 0.01);
            same(s + " ATR 14", v.get("atr:14").get("value"), ref.col().get("atr14"), 0.01);
        }
    }

    @Test
    void vwapStartsAgainEachDayAndMatchesAHandSum() {
        LocalDateTime d1 = LocalDateTime.of(2026, 11, 2, 9, 15), d2 = LocalDateTime.of(2026, 11, 3, 9, 15);
        List<ChartBar> bars = List.of(
            new ChartBar(d1, 100, 102, 99, 101, 1000),               // tp 100.6667
            new ChartBar(d1.plusMinutes(5), 101, 104, 100, 103, 3000), // tp 102.3333
            new ChartBar(d2, 200, 201, 198, 199, 500));               // new day: tp 199.3333
        double[] v = ChartIndicators.compute(ChartIndicators.parse("vwap", true), bars).get("vwap").get("value");
        assertEquals(100.66667, v[0], 1e-4);
        assertEquals((100.666667 * 1000 + 102.333333 * 3000) / 4000, v[1], 1e-4);
        assertEquals(199.33333, v[2], 1e-4);
    }

    @Test
    void readsTheListAndRefusesAnythingElse() {
        List<ChartIndicators.Spec> s = ChartIndicators.parse(" EMA:20 , bb , ema:20, macd:5:35:5 ", false);
        assertEquals(List.of("ema:20", "bb:20:2", "macd:5:35:5"), s.stream().map(ChartIndicators.Spec::key).toList());
        assertEquals("BB 20, 2", s.get(1).label());
        assertEquals("price", s.get(0).pane());
        assertEquals("macd", s.get(2).pane());

        for (String bad : new String[]{"foo:3", "ema:0", "ema:401", "ema:2.5", "ema:20:3", "bb:20:9", "macd:26:12:9",
                                       "rsi;drop table", "sma:20)", "eval(1)", "a".repeat(30)})
            assertThrows(IllegalArgumentException.class, () -> ChartIndicators.parse(bad, false), bad);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> ChartIndicators.parse("vwap", false));
        assertTrue(e.getMessage().contains("intraday"));
        assertThrows(IllegalArgumentException.class,
            () -> ChartIndicators.parse("sma:1,sma:2,sma:3,sma:4,sma:5,sma:6,sma:7,sma:8,sma:9,sma:10,sma:11", false));
        assertTrue(ChartIndicators.parse("", false).isEmpty());
    }

    /** The values on the oldest bar the screen shows do not depend on how much older history was read. */
    @Test
    void warmUpIsEnoughForTheFirstBarShown() {
        DemoChartDataProvider p = new DemoChartDataProvider();
        LocalDateTime until = LocalDateTime.of(2026, 11, 17, 23, 59);
        List<ChartIndicators.Spec> specs = ChartIndicators.parse("ema:200,rsi:14,macd:12:26:9,atr:14,stochrsi:14:14:3:3", false);
        int shown = 500;
        List<ChartBar> all = p.bars("TCS", ChartTimeframe.D1, until.plusDays(1), until, 6000).bars();
        List<ChartBar> part = all.subList(all.size() - shown - ChartIndicators.warmUp(specs), all.size());
        Map<String, Map<String, double[]>> a = ChartIndicators.compute(specs, all), b = ChartIndicators.compute(specs, part);
        for (ChartIndicators.Spec s : specs)
            a.get(s.key()).forEach((line, full) -> {
                double[] cut = b.get(s.key()).get(line);
                for (int k = 0; k < shown; k++) {
                    double x = full[full.length - shown + k], y = cut[cut.length - shown + k];
                    assertEquals(x, y, Math.max(0.01, Math.abs(x) * 1e-4), s.key() + " " + line + " at shown bar " + k);
                }
            });
    }
}
