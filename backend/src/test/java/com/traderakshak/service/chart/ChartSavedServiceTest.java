package com.traderakshak.service.chart;

import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** The checks on what a user saves on the Chart: layouts, drawings and the words that are never shown. */
class ChartSavedServiceTest {

    @Test
    void forbiddenWordsAreRefusedWholeWordOnly() {
        for (String bad : new String[]{"Buy here", "SELL", "long run", "short", "bullish", "Bear flag", "target 2", "Stop-loss",
                                       "stop loss", "stoploss", "SL", "entry", "exit now", "signals", "Buying zone"})
            assertFalse(ChartWords.allowed(bad), bad);
        for (String ok : new String[]{"Support zone", "Resistance", "Gap up", "Logarithmic", "Shorter? no", "Selling" + "x", "Bullet",
                                      "Bearing", "Exited"})
            assertTrue(ChartWords.allowed(ok), ok);
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> ChartWords.check("buy"));
        assertEquals("This word is not allowed. This platform is for education only.", e.getMessage());
    }

    @Test
    void layoutSettingsAreRebuiltFromCheckedFields() {
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("symbol", "tcs");
        raw.put("tf", "15m");
        raw.put("type", "heikin");
        raw.put("log", true);
        raw.put("indicators", List.of("EMA:20", Map.of("key", "vwap", "color", "#F59E0B", "width", 3, "hidden", true), "bb", "my:12"));
        raw.put("drawings", List.of(Map.of("type", "fib", "points", List.of(pt(1763337600L, 100), pt(1763424000L, 120)), "locked", true)));
        raw.put("script", "alert(1)");                       // unknown fields are dropped
        Map<String, Object> s = ChartSavedService.settings(raw);
        assertEquals(List.of("symbol", "tf", "type", "log", "indicators", "drawings"), new ArrayList<>(s.keySet()));
        assertEquals("TCS", s.get("symbol"));
        assertEquals(List.of(
            Map.of("key", "ema:20", "width", 2, "hidden", false),
            Map.of("key", "vwap", "color", "#f59e0b", "width", 3, "hidden", true),
            Map.of("key", "bb:20:2", "width", 2, "hidden", false),
            Map.of("key", "my:12", "width", 2, "hidden", false)), s.get("indicators"));
        assertEquals(true, ((List<Map<String, Object>>) s.get("drawings")).get(0).get("locked"));
        assertThrows(IllegalArgumentException.class, () -> ChartSavedService.settings(Map.of("indicators", List.of(Map.of("key", "ema:5", "color", "red")))));
        assertThrows(IllegalArgumentException.class, () -> ChartSavedService.settings(Map.of("indicators", List.of(Map.of("key", "ema:5", "width", 9)))));

        assertThrows(IllegalArgumentException.class, () -> ChartSavedService.settings(Map.of("tf", "2D")));
        assertThrows(IllegalArgumentException.class, () -> ChartSavedService.settings(Map.of("type", "renko")));
        assertThrows(IllegalArgumentException.class, () -> ChartSavedService.settings(Map.of("tf", "1D", "indicators", List.of("vwap"))));
        assertThrows(IllegalArgumentException.class, () -> ChartSavedService.settings(Map.of("symbol", "<script>")));
        assertThrows(IllegalArgumentException.class, () -> ChartSavedService.settings("x"));
    }

    @Test
    void layoutNamesAreChecked() {
        assertEquals("My daily view", ChartSavedService.name(Map.of("name", "  My   daily view ")));
        assertThrows(IllegalArgumentException.class, () -> ChartSavedService.name(Map.of("name", "")));
        assertThrows(IllegalArgumentException.class, () -> ChartSavedService.name(Map.of("name", "x".repeat(41))));
        assertThrows(IllegalArgumentException.class, () -> ChartSavedService.name(Map.of("name", "<b>hi</b>")));
        assertThrows(IllegalArgumentException.class, () -> ChartSavedService.name(Map.of("name", "Buy setup")));
    }

    static Map<String, Object> pt(long t, double p) { return Map.of("t", t, "p", p); }

    @Test
    void drawingsAreChecked() {
        long t = 1763337600L;                                 // 17 Nov 2025
        List<Object> ok = List.of(
            Map.of("type", "trend", "points", List.of(pt(t, 100), pt(t + 86400, 110.123456)), "color", "#2563EB"),
            Map.of("type", "hline", "points", List.of(pt(t, 105)), "color", "#f59e0b"),
            Map.of("type", "text", "points", List.of(pt(t, 99)), "color", "#64748b", "text", " Gap fill ", "extra", "dropped"));
        List<Map<String, Object>> out = ChartSavedService.drawingItems(ok);
        assertEquals(3, out.size());
        assertEquals("#2563eb", out.get(0).get("color"));
        assertEquals(110.1235, ((List<Map<String, Object>>) out.get(0).get("points")).get(1).get("p"));
        assertEquals("Gap fill", out.get(2).get("text"));
        assertFalse(out.get(2).containsKey("extra"));
        assertTrue(ChartSavedService.drawingItems(List.of()).isEmpty());

        Object[] bad = {
            List.of(Map.of("type", "circle", "points", List.of(pt(t, 1)))),
            List.of(Map.of("type", "trend", "points", List.of(pt(t, 1)))),
            List.of(Map.of("type", "hline", "points", List.of(pt(t, -1)))),
            List.of(Map.of("type", "hline", "points", List.of(pt(1, 5)))),
            List.of(Map.of("type", "hline", "points", List.of(pt(t, 5)), "color", "red")),
            List.of(Map.of("type", "text", "points", List.of(pt(t, 5)), "text", "Target zone")),
            List.of(Map.of("type", "text", "points", List.of(pt(t, 5)), "text", "x".repeat(41))),
            List.of(Map.of("type", "text", "points", List.of(pt(t, 5)), "text", "")),
            "not a list",
        };
        for (Object b : bad) assertThrows(IllegalArgumentException.class, () -> ChartSavedService.drawingItems(b), String.valueOf(b));
        List<Object> many = new ArrayList<>();
        for (int i = 0; i <= ChartSavedService.MAX_DRAWINGS; i++) many.add(Map.of("type", "hline", "points", List.of(pt(t, 5))));
        assertThrows(IllegalArgumentException.class, () -> ChartSavedService.drawingItems(many));
    }
}
