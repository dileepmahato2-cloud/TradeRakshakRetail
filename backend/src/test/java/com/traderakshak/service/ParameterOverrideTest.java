package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Substituting swept values into a strategy's rules.
 *
 * <p>The sweep runs one strategy at many settings. The rules it runs must change with the
 * setting, and the STORED strategy must not - a sweep that writes through to the saved rules
 * would leave whichever combination ran last baked into the strategy the user owns, and nothing
 * on screen would say so.
 *
 * <p>The override logic is reproduced here rather than reached through {@code BacktestEngine},
 * which needs a database, a price history and a live strategy row to construct.
 */
class ParameterOverrideTest {

    /** applyParameterOverrides, reproduced. */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> apply(List<Map<String, Object>> conditions,
                                                   Map<String, Double> overrides) {
        if (conditions == null || conditions.isEmpty() || overrides == null || overrides.isEmpty()) {
            return conditions;
        }
        Double rsiLevel = overrides.get("rsiLevel");
        Double volLookback = overrides.get("volumeLookback");
        if (rsiLevel == null && volLookback == null) return conditions;

        List<Map<String, Object>> out = new ArrayList<>(conditions.size());
        for (Map<String, Object> cond : conditions) {
            if (cond == null) { out.add(null); continue; }
            Map<String, Object> copy = new LinkedHashMap<>(cond);
            Object nested = copy.get("conditions");
            if (nested instanceof List<?> list && !list.isEmpty() && list.get(0) instanceof Map) {
                copy.put("conditions", apply((List<Map<String, Object>>) list, overrides));
            }
            String left = String.valueOf(copy.getOrDefault("indicatorLeft", "")).toUpperCase(Locale.ROOT);
            if (rsiLevel != null && left.startsWith("RSI") && copy.get("indicatorRight") == null) {
                copy.put("valueRight", rsiLevel);
            }
            if (volLookback != null && (left.contains("AVG_VOLUME") || left.contains("VOLUME_SMA")
                    || left.contains("VOLUME_EMA") || left.contains("VOLUME_RATIO"))) {
                Map<String, Object> params = copy.get("paramsLeft") instanceof Map
                    ? new LinkedHashMap<>((Map<String, Object>) copy.get("paramsLeft"))
                    : new LinkedHashMap<>();
                params.put("period", (int) Math.round(volLookback));
                copy.put("paramsLeft", params);
            }
            out.add(copy);
        }
        return out;
    }

    private static Map<String, Object> rsiRule(double level) {
        return new LinkedHashMap<>(Map.of(
            "indicatorLeft", "RSI", "comparator", ">=", "valueRight", level));
    }

    @Test
    @DisplayName("an RSI threshold is swept to the requested level")
    void rsiLevelIsSubstituted() {
        List<Map<String, Object>> rules = List.of(rsiRule(45));
        assertEquals(60.0, apply(rules, Map.of("rsiLevel", 60.0)).get(0).get("valueRight"));
        assertEquals(40.0, apply(rules, Map.of("rsiLevel", 40.0)).get(0).get("valueRight"));
    }

    @Test
    @DisplayName("the stored rules are never written through")
    void originalIsNotMutated() {
        Map<String, Object> original = rsiRule(45);
        List<Map<String, Object>> rules = List.of(original);
        apply(rules, Map.of("rsiLevel", 60.0));
        assertEquals(45.0, original.get("valueRight"),
            "the sweep must not edit the strategy the user owns");
    }

    @Test
    @DisplayName("a crossover rule has no threshold to move and is left alone")
    void indicatorComparisonIsUntouched() {
        // "RSI crosses above its own signal" compares two indicators - there is no level here,
        // and writing one would turn a crossover into a threshold test.
        Map<String, Object> cross = new LinkedHashMap<>(Map.of(
            "indicatorLeft", "RSI", "comparator", "CROSSABOVE", "indicatorRight", "SMA"));
        Map<String, Object> result = apply(List.of(cross), Map.of("rsiLevel", 60.0)).get(0);
        assertNull(result.get("valueRight"));
        assertEquals("SMA", result.get("indicatorRight"));
    }

    @Test
    @DisplayName("a threshold on a different indicator is not hijacked")
    void onlyRsiRulesTakeTheRsiLevel() {
        Map<String, Object> adx = new LinkedHashMap<>(Map.of(
            "indicatorLeft", "ADX", "comparator", ">=", "valueRight", 20.0));
        assertEquals(20.0, apply(List.of(adx), Map.of("rsiLevel", 60.0)).get(0).get("valueRight"));
    }

    @Test
    @DisplayName("the volume lookback lands on the period a volume average reads")
    void volumeLookbackIsSubstituted() {
        Map<String, Object> vol = new LinkedHashMap<>(Map.of(
            "indicatorLeft", "AVG_VOLUME", "comparator", "<",
            "paramsLeft", new LinkedHashMap<>(Map.of("period", 20))));
        for (double n : new double[]{10, 30, 50}) {
            Map<?, ?> p = (Map<?, ?>) apply(List.of(vol), Map.of("volumeLookback", n))
                .get(0).get("paramsLeft");
            assertEquals((int) n, p.get("period"));
        }
        // and the stored rule still reads 20
        assertEquals(20, ((Map<?, ?>) vol.get("paramsLeft")).get("period"));
    }

    @Test
    @DisplayName("a rule with no params map gets one rather than being skipped")
    void paramsAreCreatedWhenAbsent() {
        Map<String, Object> vol = new LinkedHashMap<>(Map.of(
            "indicatorLeft", "VOLUME_SMA", "comparator", "<"));
        Map<?, ?> p = (Map<?, ?>) apply(List.of(vol), Map.of("volumeLookback", 30.0))
            .get(0).get("paramsLeft");
        assertNotNull(p);
        assertEquals(30, p.get("period"));
    }

    @Test
    @DisplayName("rules nested inside an AND/OR group are swept too")
    void nestedGroupsAreReached() {
        Map<String, Object> group = new LinkedHashMap<>(Map.of(
            "logic", "AND",
            "conditions", new ArrayList<>(List.of(rsiRule(45)))));
        List<Map<String, Object>> out = apply(List.of(group), Map.of("rsiLevel", 55.0));
        List<?> inner = (List<?>) out.get(0).get("conditions");
        assertEquals(55.0, ((Map<?, ?>) inner.get(0)).get("valueRight"),
            "a rule inside a group must sweep like one at the top level");
    }

    @Test
    @DisplayName("an override naming nothing the strategy tests changes nothing")
    void unknownOverrideIsHarmless() {
        Map<String, Object> adx = new LinkedHashMap<>(Map.of(
            "indicatorLeft", "ADX", "comparator", ">=", "valueRight", 20.0));
        List<Map<String, Object>> before = List.of(adx);
        assertEquals(before.get(0).get("valueRight"),
                     apply(before, Map.of("rsiLevel", 60.0)).get(0).get("valueRight"));
        // Empty and null overrides return the list untouched.
        assertSame(before, apply(before, Map.of()));
        assertSame(before, apply(before, null));
    }

    @Test
    @DisplayName("only the injectable axes reach the engine")
    void injectableSetIsExplicit() {
        assertTrue(BacktestOptimizerService.INJECTABLE.contains("holdingDays"));
        assertTrue(BacktestOptimizerService.INJECTABLE.contains("rsiLevel"));
        assertTrue(BacktestOptimizerService.INJECTABLE.contains("volumeLookback"));
        assertFalse(BacktestOptimizerService.INJECTABLE.contains("somethingElse"));
    }
}
