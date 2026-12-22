package com.traderakshak.security;

import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class StrategyBuilderFlagTest {

    private final StrategyBuilderFlag menu = new StrategyBuilderFlag();

    private static Map<String, Object> item(String label, String route) {
        return new LinkedHashMap<>(Map.of("label", label, "route", route));
    }

    private static Map<String, Object> me(Map<String, Object> a, Map<String, Object> b) {
        Map<String, Object> section = new LinkedHashMap<>(Map.of("label", "Strategy", "items", new ArrayList<>(List.of(a, b))));
        return new LinkedHashMap<>(Map.of("menu", new ArrayList<>(List.of(section))));
    }

    @Test
    void theStrategyBuilderEntryAlwaysOpensTheNewScreensWithoutTheOldScanner() {
        Map<String, Object> builder = item("Strategy Builder", "/strategy-builder"), other = item("Auto Buy", "/auto-buy");
        Map<String, Object> out = menu.addTo(me(builder, other));
        assertEquals(Map.of("strategy_builder_v2", true), out.get("features"));
        assertFalse(other.containsKey("children"));
        List<?> children = (List<?>) builder.get("children");
        assertEquals(7, children.size());
        assertFalse(children.toString().contains("Create Strategy"));
        // The one-page builder (Save and run) is reachable from the menu, first.
        assertEquals(Map.of("label", "Build and Run", "route", "/strategy-builder"), children.get(0));
        assertFalse(children.toString().contains("scanner"));
    }

    @Test
    void aLoginWithoutTheStrategyBuilderGetsNothingNew() {
        Map<String, Object> a = item("Profile", "/profile"), b = item("Issues", "/issues");
        menu.addTo(me(a, b));
        assertFalse(a.containsKey("children") || b.containsKey("children"));
    }
}
