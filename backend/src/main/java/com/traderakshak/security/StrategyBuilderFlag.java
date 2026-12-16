package com.traderakshak.security;

import com.traderakshak.service.AppConfigService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Whether the new Strategy Builder (tools/strategy-builder) has taken over /strategy-builder.
 *
 * <p>The setting is {@code feature.strategy_builder_v2} in Application Settings, off until someone
 * turns it on. Off, nothing changes: /strategy-builder is the scanner and the sidebar shows one
 * entry. On, that entry opens into the new module's screens, with the scanner as the last of them.
 * It takes no permission of its own: whoever may open the Strategy Builder gets the new one.
 */
@Component @RequiredArgsConstructor
public class StrategyBuilderFlag {

    public static final String KEY = "strategy_builder_v2";
    static final String ROUTE = "/strategy-builder";

    /** The module's screens (INTEGRATION.md section 3), then the scanner it does not replace. */
    static final List<Map<String, Object>> SCREENS = List.of(
        Map.of("label", "Create Strategy", "route", ROUTE + "/create"),
        Map.of("label", "My Strategies",   "route", ROUTE + "/strategies"),
        Map.of("label", "Backtest",        "route", ROUTE + "/backtest"),
        Map.of("label", "Run History",     "route", ROUTE + "/runs"),
        Map.of("label", "Compare Runs",    "route", ROUTE + "/compare"),
        Map.of("label", "Optimize",        "route", ROUTE + "/optimize"),
        Map.of("label", "Paper Trading",   "route", ROUTE + "/paper"),
        Map.of("label", "Stock Scanner",   "route", ROUTE + "/scanner"));

    private final AppConfigService settings;

    public boolean on() { return settings.getBoolean("feature." + KEY, false); }

    /** Adds the flag, and the sub-menu when it is on, to what {@link PermissionService#me} answers. */
    public Map<String, Object> addTo(Map<String, Object> me) { return addTo(me, on()); }

    @SuppressWarnings("unchecked")
    static Map<String, Object> addTo(Map<String, Object> me, boolean on) {
        me.put("features", Map.of(KEY, on));
        if (!on) return me;
        for (Map<String, Object> section : (Iterable<Map<String, Object>>) me.get("menu")) {
            for (Map<String, Object> item : (List<Map<String, Object>>) section.get("items")) {
                if (ROUTE.equals(item.get("route"))) item.put("children", new ArrayList<>(SCREENS));
            }
        }
        return me;
    }
}
