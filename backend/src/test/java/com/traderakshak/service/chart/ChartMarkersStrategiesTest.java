package com.traderakshak.service.chart;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.service.chart.ChartDataProvider.ChartBar;
import com.traderakshak.service.chart.ChartDataProvider.ChartSymbol;
import com.traderakshak.service.qsw.QswMessages;
import com.traderakshak.service.qsw.QswRules;
import com.traderakshak.service.scanner.ScanIndicators;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.*;

import static com.traderakshak.service.chart.ChartBuilderTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Condition markers (phase 4), strategies on the chart (phase 5) and the alert message (phase 6). */
class ChartMarkersStrategiesTest {

    static final ObjectMapper JSON = new ObjectMapper();

    /** RSI(14) of close crosses above 50: one condition step. */
    static Map<String, Object> rsiCross() {
        return def(st("r", "RSI", "rsi", true, src("close"), num(14)),
                   st("c", "RSI over 50", "cross_above", false, ref("r"), num(50)));
    }

    static List<ChartBar> demo(String symbol, int n) {
        LocalDateTime until = LocalDateTime.of(2026, 11, 17, 23, 59);
        return new DemoChartDataProvider().bars(symbol, ChartTimeframe.D1, until.plusDays(1), until, n).bars();
    }

    // ── Phase 4 ──────────────────────────────────────────────────────────────

    @Test
    void markerStyleIsCheckedAndForbiddenWordsRefused() {
        ChartMarkers.Style s = ChartMarkers.style(Map.of());
        assertEquals("arrow_up", s.shape());
        assertEquals("#2563eb", s.color(), "neutral blue by default");
        for (String shape : List.of("arrow_up", "arrow_down", "triangle_up", "triangle_down", "circle", "square", "diamond", "flag", "cross"))
            assertEquals(shape, ChartMarkers.style(Map.of("shape", shape)).shape());
        assertThrows(IllegalArgumentException.class, () -> ChartMarkers.style(Map.of("shape", "star")));
        assertThrows(IllegalArgumentException.class, () -> ChartMarkers.style(Map.of("color", "#ff0000")), "no red/green");
        assertThrows(IllegalArgumentException.class, () -> ChartMarkers.style(Map.of("label", "1234567890123")), "12 characters at most");
        for (String bad : List.of("Buy", "sell now", "Bullish", "Target", "SL", "Entry", "Exit", "Signal", "Long", "short"))
            assertThrows(IllegalArgumentException.class, () -> ChartMarkers.style(Map.of("label", bad)), bad);
        assertEquals("RSI 50 up", ChartMarkers.style(Map.of("label", "RSI 50 up")).label());
        assertThrows(IllegalArgumentException.class, () -> ChartMarkerService.name(Map.of("name", "My buy rule")));
    }

    @Test
    void everyStartingConditionIsSoundAndEndsInACondition() {
        List<ChartBar> b = demo("INFY", 600);
        for (Map<String, Object> t : ChartBuilderTemplates.conditions()) {
            ChartBuilder.Checked c = ChartBuilder.check(t.get("definition"));
            assertTrue(c.ok(), t.get("name") + ": " + c.problems());
            assertTrue(ChartWords.allowed((String) t.get("name")) && ChartWords.allowed((String) t.get("about")), String.valueOf(t.get("name")));
            List<Map<String, Object>> conds = ChartMarkers.conditionSteps(c.definition());
            assertFalse(conds.isEmpty(), t.get("name") + " has a condition");
            ChartMarkers.compute(c.definition(), (String) conds.get(conds.size() - 1).get("id"), b, 0, false);
        }
    }

    @Test
    void onlyConditionStepsCanBeMarked() {
        Map<String, Object> d = ChartBuilder.check(rsiCross()).definition();
        assertEquals(List.of("c"), ChartMarkers.conditionSteps(d).stream().map(m -> m.get("id")).toList());
        assertEquals("c", ChartMarkers.conditionStep(d, "c"));
        assertThrows(IllegalArgumentException.class, () -> ChartMarkers.conditionStep(d, "r"), "a number step is not a condition");
        assertThrows(IllegalArgumentException.class, () -> ChartMarkers.conditionStep(d, "zz"));
    }

    @Test
    void markersSitWhereTheConditionIsTrueWithHoverValues() {
        Map<String, Object> d = ChartBuilder.check(rsiCross()).definition();
        List<ChartBar> b = demo("INFY", 800);
        Map<String, Object> out = ChartMarkers.compute(d, "c", b, 0, false);
        double[] rsi = ScanIndicators.rsi(b.stream().mapToDouble(ChartBar::close).toArray(), 14);
        List<Long> expected = new ArrayList<>();
        for (int i = 1; i < b.size(); i++)
            if (!Double.isNaN(rsi[i - 1]) && rsi[i] > 50 && rsi[i - 1] <= 50) expected.add(b.get(i).start().toEpochSecond(java.time.ZoneOffset.UTC));
        assertFalse(expected.isEmpty());
        assertEquals(expected, out.get("times"));
        List<?> values = (List<?>) out.get("values");
        assertEquals(expected.size(), values.size());
        assertTrue(((Map<?, ?>) values.get(0)).containsKey("RSI"), "hover shows the rule's values");
    }

    /** No repaint: adding newer candles never moves or removes an earlier marker; a forming candle gets none. */
    @Test
    void markersNeverRepaint() {
        Map<String, Object> d = ChartBuilder.check(rsiCross()).definition();
        List<ChartBar> all = demo("TCS", 900);
        List<?> full = (List<?>) ChartMarkers.compute(d, "c", all, 0, false).get("times");
        for (int cut = 400; cut < all.size(); cut += 37) {
            List<ChartBar> part = all.subList(0, cut);
            List<?> earlier = (List<?>) ChartMarkers.compute(d, "c", part, 0, false).get("times");
            long lastT = part.get(cut - 1).start().toEpochSecond(java.time.ZoneOffset.UTC);
            List<?> fullUpTo = full.stream().filter(t -> ((Number) t).longValue() <= lastT).toList();
            assertEquals(fullUpTo, earlier, "markers up to candle " + cut + " are the same later");
        }
        // the forming last candle is left out even when the condition is true on it
        List<?> withForming = (List<?>) ChartMarkers.compute(d, "c", all, 0, true).get("times");
        long lastT = all.get(all.size() - 1).start().toEpochSecond(java.time.ZoneOffset.UTC);
        assertFalse(withForming.contains(lastT));
    }

    @Test
    void becameTrueOnlyOnTheFirstCandle() {
        // close > 100: false, true, true -> became true at index 1 only
        Map<String, Object> d = ChartBuilder.check(def(st("g", "Above 100", "gt", false, src("close"), num(100)))).definition();
        assertFalse(ChartMarkers.becameTrue(d, "g", bars(99), false));
        assertTrue(ChartMarkers.becameTrue(d, "g", bars(99, 101), false));
        assertFalse(ChartMarkers.becameTrue(d, "g", bars(99, 101, 102), false), "stays true: reported once");
        assertFalse(ChartMarkers.becameTrue(d, "g", bars(99, 98, 101), true), "a forming candle does not count");
    }

    @Test
    void fiveThousandCandlesWithTenRulesIsQuick() {
        List<ChartBar> b = demo("RELIANCE", 5000);
        Map<String, Object> d = ChartBuilder.check(rsiCross()).definition();
        long t0 = System.nanoTime();
        for (int k = 0; k < 10; k++) ChartMarkers.compute(d, "c", b, 0, false);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertTrue(ms < 1500, "10 rules on 5,000 candles took " + ms + " ms");
    }

    // ── Phase 5 ──────────────────────────────────────────────────────────────

    @Test
    void columnsTheChartCanAndCannotWorkOut() {
        for (String ok : List.of("Close", "LTP", "RSI", "RSI (14)", "rsi_14", "EMA 20", "SMA(50)", "ATR 14", "Volume", "Change %", "% Change", "Avg Volume 20", "MACD", "Prev Close"))
            assertTrue(ChartStrategies.column(ok, ChartTimeframe.D1).ok(), ok);
        for (String no : List.of("Sector", "Market Cap", "Delivery %", "EMA", "Promoter holding"))
            assertFalse(ChartStrategies.column(no, ChartTimeframe.D1).ok(), no);
        assertFalse(ChartStrategies.column("VWAP", ChartTimeframe.D1).ok(), "VWAP needs intraday");
        assertNotNull(ChartStrategies.column("VWAP", ChartTimeframe.D1).reason());
    }

    @Test
    void ignoringAColumnDropsOnlyItsRules() throws Exception {
        JsonNode rules = JSON.readTree("""
            {"type":"group","op":"AND","items":[
              {"type":"rule","column":"RSI 14","op":"lt","value":{"kind":"number","number":45}},
              {"type":"rule","column":"Sector","op":"eq","value":{"kind":"text","text":"IT"}},
              {"type":"group","op":"OR","items":[{"type":"rule","column":"Close","op":"gt","value":{"kind":"column","column":"Market Cap"}}]}]}""");
        JsonNode kept = ChartStrategies.without(rules, Set.of("Sector", "Market Cap"));
        assertEquals(Set.of("RSI 14"), QswRules.columns(kept));
        assertFalse(ChartStrategies.hasRules(ChartStrategies.without(rules, Set.of("Sector", "Market Cap", "RSI 14"))));
    }

    /**
     * Table and chart agree: for each of the 20 demo stocks the row the table would read (the chart's own
     * values on the latest closed candle) is judged by the table's engine (QswRules.run), and the chart
     * judges the same candle; both must pick the same stocks. Crosses compare with the candle before.
     */
    @Test
    void tableAndChartAgreeOnTwentyStocks() throws Exception {
        JsonNode base = JSON.readTree("""
            {"type":"group","op":"AND","items":[{"type":"rule","column":"Volume","op":"gt","value":{"kind":"number","number":0}}]}""");
        JsonNode rules = JSON.readTree("""
            {"type":"group","op":"OR","items":[
              {"type":"rule","column":"RSI 14","op":"lt","value":{"kind":"number","number":50}},
              {"type":"rule","column":"Close","op":"crosses_above","value":{"kind":"column","column":"EMA 20"}}]}""");
        List<String> names = List.of("Volume", "RSI 14", "Close", "EMA 20");
        List<ChartStrategies.Column> cols = names.stream().map(n -> ChartStrategies.column(n, ChartTimeframe.D1)).toList();
        Map<Integer, Map<String, Object>> rows = new LinkedHashMap<>();
        Map<String, Map<String, Object>> previous = new LinkedHashMap<>();
        Set<String> chartPicks = new TreeSet<>();
        int rowNo = 1;
        List<ChartSymbol> syms = new DemoChartDataProvider().symbols();
        assertEquals(20, syms.size());
        for (ChartSymbol s : syms) {
            List<ChartBar> b = demo(s.symbol(), 600);
            Map<String, double[]> v = ChartStrategies.calculate(cols, b);
            int last = b.size() - 1;
            Map<String, Object> row = new LinkedHashMap<>(ChartStrategies.row(v, last));
            row.put("Symbol", s.symbol());
            Map<String, Object> prev = new LinkedHashMap<>(ChartStrategies.row(v, last - 1));
            prev.put("Symbol", s.symbol());
            rows.put(rowNo++, row);
            previous.put(s.symbol(), prev);
            if (ChartStrategies.judge(base, rules, v, last).passed()) chartPicks.add(s.symbol());
        }
        QswRules.RunResult table = QswRules.run(base, rules, rows, previous, "Symbol");
        Set<String> tablePicks = new TreeSet<>();
        table.qualified().keySet().forEach(k -> tablePicks.add(String.valueOf(rows.get(k).get("Symbol"))));
        assertEquals(tablePicks, chartPicks);
        assertFalse(chartPicks.isEmpty(), "the test picks at least one stock");
        assertTrue(chartPicks.size() < 20, "and leaves at least one out");
    }

    @Test
    void crossesOnTheChartUseTheCandleBefore() throws Exception {
        JsonNode none = JSON.readTree("{\"type\":\"group\",\"op\":\"AND\",\"items\":[]}");
        JsonNode cross = JSON.readTree("""
            {"type":"group","op":"AND","items":[{"type":"rule","column":"Close","op":"crosses_above","value":{"kind":"number","number":100}}]}""");
        List<ChartStrategies.Column> cols = List.of(ChartStrategies.column("Close", ChartTimeframe.D1));
        Map<String, double[]> v = ChartStrategies.calculate(cols, bars(99, 100, 101, 102));
        assertFalse(ChartStrategies.judge(none, cross, v, 0).passed(), "first candle: nothing before it");
        assertFalse(ChartStrategies.judge(none, cross, v, 1).passed(), "touching 100 is not above");
        assertTrue(ChartStrategies.judge(none, cross, v, 2).passed(), "100 -> 101 crosses at the boundary");
        assertFalse(ChartStrategies.judge(none, cross, v, 3).passed());
    }

    // ── Phase 6 ──────────────────────────────────────────────────────────────

    @Test
    void alertMessagesUseTheAgreedFormatAndSplitAtTwenty() {
        List<ChartAlertService.Hit> hits = new ArrayList<>();
        for (int i = 0; i < 23; i++) hits.add(new ChartAlertService.Hit("SYM" + i, "Stock " + i, LocalDateTime.of(2026, 12, 17, 0, 0), 1234.5 + i));
        List<String> parts = ChartAlertService.messages("RSI over 50", hits, "1D");
        assertEquals(2, parts.size(), "20 stocks a message");
        String first = parts.get(0);
        assertTrue(first.startsWith(QswMessages.DISCLAIMER), "disclaimer first");
        assertTrue(first.contains("Date: 17 Dec 2026"));
        assertTrue(first.contains("Strategy: RSI over 50"));
        assertTrue(first.contains("1) Stock name: Stock 0"));
        assertTrue(first.contains("Symbol: SYM0"));
        assertTrue(first.contains("Time: 15:30 IST"));
        assertTrue(first.contains("Price: Rs. 1,234.50"));
        assertTrue(parts.get(1).contains("21) Stock name: Stock 20"));
        List<String> intraday = ChartAlertService.messages("Rule", List.of(new ChartAlertService.Hit("A", "A Ltd", LocalDateTime.of(2026, 12, 17, 10, 15), 10)), "15m");
        assertTrue(intraday.get(0).contains("Time: 10:30 IST"), "the time is when the candle closed");
        assertTrue(ChartAlertService.messages("Rule", List.of(), "1D").isEmpty());
        assertThrows(IllegalStateException.class,
            () -> ChartAlertService.messages("Rule", List.of(new ChartAlertService.Hit("A", "Bullish Ltd", LocalDateTime.of(2026, 12, 17, 0, 0), 10)), "1D"));
    }


}
