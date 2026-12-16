package com.traderakshak.security;

import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class StrategyBuilderFlagTest {

    private static Map<String, Object> item(String label, String route) {
        return new LinkedHashMap<>(Map.of("label", label, "route", route));
    }

    private static Map<String, Object> me(Map<String, Object> scanner, Map<String, Object> other) {
        Map<String, Object> section = new LinkedHashMap<>(Map.of("label", "Strategy", "items", new ArrayList<>(List.of(other, scanner))));
        return new LinkedHashMap<>(Map.of("menu", new ArrayList<>(List.of(section))));
    }

    @Test
    void offLeavesTheSidebarAsItWas() {
        Map<String, Object> builder = item("Strategy Builder", "/strategy-builder"), tester = item("Strategy Tester", "/strategy-tester");
        Map<String, Object> out = StrategyBuilderFlag.addTo(me(builder, tester), false);
        assertEquals(Map.of("strategy_builder_v2", false), out.get("features"));
        assertFalse(builder.containsKey("children"));
        assertFalse(tester.containsKey("children"));
    }

    @Test
    void onOpensOnlyTheStrategyBuilderEntryAndKeepsTheScanner() {
        Map<String, Object> builder = item("Strategy Builder", "/strategy-builder"), tester = item("Strategy Tester", "/strategy-tester");
        Map<String, Object> out = StrategyBuilderFlag.addTo(me(builder, tester), true);
        assertEquals(Map.of("strategy_builder_v2", true), out.get("features"));
        assertFalse(tester.containsKey("children"));
        List<?> children = (List<?>) builder.get("children");
        assertEquals(8, children.size());
        assertTrue(children.contains(Map.of("label", "Stock Scanner", "route", "/strategy-builder/scanner")));
    }

    @Test
    void aLoginWithoutTheStrategyBuilderGetsNothingNew() {
        Map<String, Object> a = item("Profile", "/profile"), b = item("Issues", "/issues");
        StrategyBuilderFlag.addTo(me(a, b), true);
        assertFalse(a.containsKey("children") || b.containsKey("children"));
    }
}
