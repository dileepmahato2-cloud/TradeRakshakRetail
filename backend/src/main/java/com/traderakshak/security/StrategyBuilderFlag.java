package com.traderakshak.security;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The Strategy Builder's sub-menu. /strategy-builder is always the new Strategy Builder
 * (tools/strategy-builder): the old scanner, canvas and Strategy Tester were removed on 2026-12-17
 * (V112), and with them the feature.strategy_builder_v2 switch. The class keeps its name so the
 * access answer still carries {@code features.strategy_builder_v2 = true} for pages loaded before
 * the upgrade. It takes no permission of its own: whoever may open the Strategy Builder gets it.
 */
@Component
public class StrategyBuilderFlag {

    public static final String KEY = "strategy_builder_v2";
    static final String ROUTE = "/strategy-builder";

    /** The module's screens (INTEGRATION.md section 3). Create Strategy is left out: Build and Run is where a strategy is made now; /strategy-builder/create still opens for links and edits. */
    /** The first is the one-page builder (Save and run, alert, results) that /strategy-builder itself opens on. */
    static final List<Map<String, Object>> SCREENS = List.of(
        Map.of("label", "Build and Run",   "route", ROUTE),
        Map.of("label", "My Strategies",   "route", ROUTE + "/strategies"),
        Map.of("label", "Backtest",        "route", ROUTE + "/backtest"),
        Map.of("label", "Run History",     "route", ROUTE + "/runs"),
        Map.of("label", "Compare Runs",    "route", ROUTE + "/compare"),
        Map.of("label", "Optimize",        "route", ROUTE + "/optimize"),
        Map.of("label", "Paper Trading",   "route", ROUTE + "/paper"));

    /** Adds the sub-menu under the Strategy Builder entry of what {@link PermissionService#me} answers. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> addTo(Map<String, Object> me) {
        me.put("features", Map.of(KEY, true));
        for (Map<String, Object> section : (Iterable<Map<String, Object>>) me.get("menu")) {
            for (Map<String, Object> item : (List<Map<String, Object>>) section.get("items")) {
                if (ROUTE.equals(item.get("route"))) item.put("children", new ArrayList<>(SCREENS));
            }
        }
        return me;
    }
}
