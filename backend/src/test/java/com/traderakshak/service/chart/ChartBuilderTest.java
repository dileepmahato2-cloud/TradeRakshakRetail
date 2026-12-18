package com.traderakshak.service.chart;

import com.traderakshak.service.chart.ChartDataProvider.ChartBar;
import com.traderakshak.service.scanner.ScanIndicators;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** The no-code indicator builder: checking definitions and working them out with the shared formulas. */
class ChartBuilderTest {

    static Map<String, Object> src(String s) { return Map.of("src", s); }
    static Map<String, Object> num(double v) { return Map.of("num", v); }
    static Map<String, Object> ref(String id) { return Map.of("step", id); }

    static Map<String, Object> st(String id, String name, String op, boolean plot, Object... args) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id); m.put("name", name); m.put("op", op); m.put("args", List.of(args)); m.put("plot", plot);
        return m;
    }

    static Map<String, Object> def(Object... steps) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("display", "pane"); d.put("levels", List.of(30, 70)); d.put("steps", List.of(steps));
        return d;
    }

    static List<ChartBar> bars(double... closes) {
        List<ChartBar> out = new ArrayList<>();
        LocalDateTime t = LocalDateTime.of(2026, 1, 1, 0, 0);
        for (int i = 0; i < closes.length; i++)
            out.add(new ChartBar(t.plusDays(i), closes[i], closes[i] + 1, closes[i] - 1, closes[i], 1000 + i));
        return out;
    }

    static List<ChartBar> demo(int n) {
        LocalDateTime until = LocalDateTime.of(2026, 11, 17, 23, 59);
        return new DemoChartDataProvider().bars("INFY", ChartTimeframe.D1, until.plusDays(1), until, n).bars();
    }

    @Test
    void everyTemplateIsSoundAndDrawsSomething() {
        List<Map<String, Object>> all = ChartBuilderTemplates.all();
        assertTrue(all.size() >= 8 && all.size() <= 10, "8 to 10 templates");
        List<ChartBar> b = demo(600);
        for (Map<String, Object> t : all) {
            ChartBuilder.Checked c = ChartBuilder.check(t.get("definition"));
            assertTrue(c.ok(), t.get("name") + ": " + c.problems());
            assertTrue(ChartWords.allowed((String) t.get("name")) && ChartWords.allowed((String) t.get("about")), String.valueOf(t.get("name")));
            Map<String, double[]> v = ChartBuilder.compute(c.definition(), b);
            boolean anyValue = v.values().stream().anyMatch(a -> !Double.isNaN(a[a.length - 1]));
            assertTrue(anyValue, t.get("name") + " has values on the last candle");
        }
    }

    @Test
    void aChainOfFiveStepsEqualsTheSharedFormulasByHand() {
        Map<String, Object> d = def(
            st("a", "EMA 10", "ema", false, src("close"), num(10)),
            st("b", "RSI of EMA", "rsi", false, ref("a"), num(14)),
            st("c", "Smoothed", "sma", false, ref("b"), num(5)),
            st("d", "Minus 50", "sub", false, ref("c"), num(50)),
            st("e", "Distance", "abs", true, ref("d")));
        ChartBuilder.Checked c = ChartBuilder.check(d);
        assertTrue(c.ok(), c.problems().toString());
        List<ChartBar> b = demo(500);
        double[] close = b.stream().mapToDouble(ChartBar::close).toArray();
        double[] ema = ScanIndicators.ema(close, 10);
        double[] rsiTail = ScanIndicators.rsi(Arrays.copyOfRange(ema, 9, ema.length), 14);
        double[] rsi = new double[close.length];
        Arrays.fill(rsi, Double.NaN);
        System.arraycopy(rsiTail, 0, rsi, 9, rsiTail.length);
        double[] sma = ScanIndicators.sma(rsi, 5);
        double[] got = ChartBuilder.compute(c.definition(), b).get("e");
        for (int i = 0; i < close.length; i++) {
            double want = Double.isNaN(sma[i]) ? Double.NaN : Math.abs(sma[i] - 50);
            if (Double.isNaN(want)) assertTrue(Double.isNaN(got[i]), "bar " + i + " should be empty");
            else assertEquals(want, got[i], 1e-9, "bar " + i);
        }
        // warm-up candles are empty, never zero: EMA needs 10, RSI 14 more, SMA 5 more
        for (int i = 0; i < 9 + 14 + 4; i++) assertTrue(Double.isNaN(got[i]), "warm-up bar " + i);
        assertFalse(Double.isNaN(got[9 + 14 + 4]));
    }

    @Test
    void crossesAtTheExactBoundary() {
        double[] a = {1, 2, 2, 3, 2, 1, 1, Double.NaN, 3};
        double[] b = {2, 2, 2, 2, 2, 2, 1, 1, 1};
        double[] up = ChartBuilder.cross(a, b, true), down = ChartBuilder.cross(a, b, false);
        // bar 1: equal is not above; bar 3: from equal (2=2) to above = cross; bar 4: back to equal = no cross below
        assertTrue(Double.isNaN(up[0]));
        assertArrayEquals(new double[]{0, 0, 1, 0, 0, 0}, Arrays.copyOfRange(up, 1, 7));
        assertArrayEquals(new double[]{0, 0, 0, 0, 1, 0}, Arrays.copyOfRange(down, 1, 7));
        assertTrue(Double.isNaN(up[7]) && Double.isNaN(up[8]), "unknown next to an unknown candle");
    }

    @Test
    void conditionsAndCombinations() {
        Map<String, Object> d = def(
            st("a", "Above 10", "gt", false, src("close"), num(10)),
            st("b", "Below 13", "lt", false, src("close"), num(13)),
            st("c", "Both", "and", false, ref("a"), ref("b")),
            st("d", "Neither", "not", false, ref("c")),
            st("e", "Either", "or", false, ref("a"), ref("b")),
            st("f", "Close", "add", true, src("close"), num(0)));
        ChartBuilder.Checked c = ChartBuilder.check(d);
        assertTrue(c.ok(), c.problems().toString());
        Map<String, double[]> v = ChartBuilder.compute(c.definition(), bars(9, 11, 14));
        assertArrayEquals(new double[]{0, 1, 0}, v.get("c"));
        assertArrayEquals(new double[]{1, 0, 1}, v.get("d"));
        assertArrayEquals(new double[]{1, 1, 1}, v.get("e"));
    }

    @Test
    void divideByZeroIsRefusedWhenTypedAndEmptyWhenItHappens() {
        ChartBuilder.Checked c = ChartBuilder.check(def(st("a", "Bad", "div", true, src("close"), num(0))));
        assertEquals(List.of("Divide by zero is not allowed."), c.stepErrors().get(0));
        ChartBuilder.Checked ok = ChartBuilder.check(def(
            st("a", "Zero", "sub", false, src("close"), src("close")),
            st("b", "Ratio", "div", true, src("close"), ref("a"))));
        assertTrue(ok.ok());
        double[] r = ChartBuilder.compute(ok.definition(), bars(10, 11)).get("b");
        assertTrue(Double.isNaN(r[0]) && Double.isNaN(r[1]), "x / 0 is empty, not infinity or zero");
    }

    @Test
    void findsEveryKindOfStepProblem() {
        ChartBuilder.Checked c = ChartBuilder.check(def(
            st("a", "No period", "sma", true, src("close")),
            st("b", "Uses itself", "ema", true, ref("b"), num(5)),
            st("c", "Uses a later one", "ema", true, ref("d"), num(5)),
            st("d", "Uses a deleted one", "ema", true, ref("zz"), num(5)),
            st("e", "Period too big", "rsi", true, src("close"), num(401)),
            st("f", "Not data", "sma", true, src("price"), num(5)),
            st("g", "Buy zone", "sma", true, src("close"), num(5)),
            st("h", "Cond in maths", "gt", false, src("close"), num(1)),
            st("i", "Maths of cond", "add", true, ref("h"), num(1)),
            st("j", "AND of numbers", "and", false, src("close"), ref("h")),
            st("k", "Drawn condition", "lt", true, src("close"), num(1)),
            st("l", "No such block", "magic", true),
            st("m", "No such block", "sma", true, src("close"), num(3))));
        Map<Integer, List<String>> e = c.stepErrors();
        assertEquals("Fill in the period.", e.get(0).get(0));
        assertEquals("This step uses itself.", e.get(1).get(0));
        assertTrue(e.get(2).get(0).contains("comes after it"));
        assertTrue(e.get(3).get(0).contains("deleted"));
        assertTrue(e.get(4).get(0).contains("1 to 400"));
        assertTrue(e.get(5).get(0).contains("not candle data"));
        assertEquals(ChartWords.MESSAGE, e.get(6).get(0));
        assertFalse(e.containsKey(7));
        assertTrue(e.get(8).get(0).contains("is a condition"));
        assertTrue(e.get(9).get(0).contains("compare or combine"));
        assertTrue(e.get(10).get(0).contains("not drawn"));
        assertEquals("Pick a block for this step.", e.get(11).get(0));
        assertTrue(e.get(12).get(0).contains("already called"));
        assertThrows(IllegalStateException.class, () -> { throw new IllegalStateException(c.firstError()); });
    }

    @Test
    void aBadImportFileIsRefusedNotRun() {
        Object[] bad = {
            null, "not an object", List.of(1, 2), Map.of(), Map.of("steps", "x"),
            Map.of("steps", List.of("x")),
            Map.of("display", "popup", "steps", List.of(st("a", "A", "sma", true, src("close"), num(5)))),
            Map.of("levels", List.of("x"), "steps", List.of(st("a", "A", "sma", true, src("close"), num(5)))),
            Map.of("steps", List.of(st("a", "A", "eval", true, Map.of("src", "System.exit(0)")))),
            Map.of("steps", List.of(st("a", "A", "sma", true, src("close"), num(5), num(6)))),
            Map.of("steps", List.of(st("a", "A", "sma", true, src("close"), Map.of("num", "1; drop table")))),
        };
        for (Object b : bad) assertFalse(ChartBuilder.check(b).ok(), String.valueOf(b));
        List<Object> many = new ArrayList<>();
        for (int i = 0; i <= ChartBuilder.MAX_STEPS; i++) many.add(st("s" + i, "S" + i, "sma", true, src("close"), num(5)));
        assertFalse(ChartBuilder.check(Map.of("steps", many)).ok());

        // unknown fields are dropped, numbers given as text are read
        Map<String, Object> s = st("a", "A", "sma", true, src("close"), Map.of("num", "5"));
        s.put("script", "<script>alert(1)</script>");
        ChartBuilder.Checked c = ChartBuilder.check(Map.of("steps", List.of(s), "extra", 1));
        assertTrue(c.ok(), c.problems().toString());
        assertFalse(c.definition().containsKey("extra"));
        assertFalse(((List<Map<String, Object>>) c.definition().get("steps")).get(0).containsKey("script"));
    }

    @Test
    void aFormingCandleGetsNoValue() {
        assertEquals(Arrays.asList(1.0, null, null), ChartService.values(new double[]{1, Double.NaN, 3}, 0, true));
        assertEquals(Arrays.asList(1.0, 3.0), ChartService.values(new double[]{0, 1, 3}, 1, false));
    }

    /** 10 builder indicators of 5 steps each on 5,000 candles. */
    @Test
    void fiveThousandCandlesWithTenIndicatorsIsQuick() {
        List<ChartBar> b = demo(5000);
        assertTrue(b.size() >= 4900);
        List<Map<String, Object>> defs = new ArrayList<>();
        for (int k = 0; k < 10; k++)
            defs.add(ChartBuilder.check(def(
                st("a", "EMA", "ema", false, src("close"), num(10 + k)),
                st("b", "SMA", "sma", false, src("close"), num(30 + k)),
                st("c", "Cross", "cross_above", false, ref("a"), ref("b")),
                st("d", "RSI", "rsi", false, src("close"), num(14)),
                st("e", "Gap", "sub", true, ref("a"), ref("b")))).definition());
        long t0 = System.nanoTime();
        for (Map<String, Object> d : defs) ChartBuilder.compute(d, b);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertTrue(ms < 1500, "took " + ms + " ms");
    }
}
