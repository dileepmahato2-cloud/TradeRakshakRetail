package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The RSI 45 shortlist order: highest RS (vs Nifty 500, 55 sessions) first; a stock without RS
 * (short history, or no Nifty 500 value) after every measured one by volume ratio; volume ratio
 * breaks ties.
 */
class RelativeStrengthOrderTest {

    private static Map<String, Object> row(String sym, Double ret55, double ratio) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("symbol", sym);
        m.put("rs_55d", ret55);
        m.put("volume_ratio", ratio);
        return m;
    }

    private static List<String> order(List<Map<String, Object>> rows) {
        List<Map<String, Object>> l = new ArrayList<>(rows);
        l.sort(StockTrackerService.RS_ORDER);
        return l.stream().map(m -> (String) m.get("symbol")).toList();
    }

    @Test
    @DisplayName("Highest RS first, regardless of volume ratio")
    void rsDecides() {
        assertEquals(List.of("B", "C", "A"), order(List.of(
            row("A", -4.0, 150.0), row("B", 22.5, 1.2), row("C", 3.1, 40.0))));
    }

    @Test
    @DisplayName("Unmeasured RS goes after every measured stock, ordered by volume ratio")
    void unmeasuredLast() {
        assertEquals(List.of("A", "Y", "X"), order(List.of(
            row("X", null, 5.0), row("A", -30.0, 1.1), row("Y", null, 9.0))));
    }

    @Test
    @DisplayName("No Nifty 500 value: nobody has RS, so the list is in volume-ratio order")
    void benchmarkMissing() {
        assertEquals(List.of("B", "C", "A"), order(List.of(
            row("A", null, 1.5), row("B", null, 40.0), row("C", null, 3.0))));
    }

    @Test
    @DisplayName("Equal RS: higher volume ratio first")
    void tieBreak() {
        assertEquals(List.of("Q", "P"), order(List.of(row("P", 10.0, 2.0), row("Q", 10.0, 8.0))));
    }
}
