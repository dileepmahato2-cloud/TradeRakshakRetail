package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static com.traderakshak.service.BacktestOptimizerService.Axis;
import static com.traderakshak.service.BacktestOptimizerService.expand;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Grid expansion for the backtest sweep.
 *
 * <p>The combinatorics are what this guards. A sweep that silently drops an axis, or repeats a
 * combination, produces a comparison report that looks complete and is not - and nothing on
 * screen would reveal it, because every row carries a plausible backtest result.
 */
class BacktestOptimizerServiceTest {

    @Test
    @DisplayName("the specification's own grid expands to exactly 100 combinations")
    void specGridIsOneHundred() {
        List<Axis> axes = List.of(
            new Axis("rsiLevel", List.of(40.0, 45.0, 50.0, 55.0, 60.0)),
            new Axis("volumeLookback", List.of(10.0, 20.0, 30.0, 50.0)),
            new Axis("holdingDays", List.of(1.0, 2.0, 3.0, 5.0, 10.0)));
        List<Map<String, Double>> combos = expand(axes);
        assertEquals(100, combos.size());
        // 5 x 4 x 5, and every one distinct.
        assertEquals(100, Set.copyOf(combos).size());
    }

    @Test
    @DisplayName("every combination carries a value for every axis")
    void noAxisIsDropped() {
        List<Axis> axes = List.of(
            new Axis("rsiLevel", List.of(45.0, 55.0)),
            new Axis("holdingDays", List.of(1.0, 5.0)));
        for (Map<String, Double> c : expand(axes)) {
            assertTrue(c.containsKey("rsiLevel"), "rsiLevel missing from " + c);
            assertTrue(c.containsKey("holdingDays"), "holdingDays missing from " + c);
            assertEquals(2, c.size());
        }
    }

    @Test
    @DisplayName("each axis value appears the right number of times")
    void valuesAreEvenlySpread() {
        List<Map<String, Double>> combos = expand(List.of(
            new Axis("a", List.of(1.0, 2.0, 3.0)),
            new Axis("b", List.of(10.0, 20.0))));
        assertEquals(6, combos.size());
        Map<Double, Long> byA = combos.stream()
            .collect(Collectors.groupingBy(c -> c.get("a"), Collectors.counting()));
        assertEquals(3, byA.size());
        byA.values().forEach(n -> assertEquals(2L, n, "each 'a' must pair with both 'b' values"));
    }

    @Test
    @DisplayName("a single axis sweeps on its own")
    void singleAxis() {
        List<Map<String, Double>> combos = expand(List.of(
            new Axis("holdingDays", List.of(1.0, 2.0, 3.0, 5.0, 10.0))));
        assertEquals(5, combos.size());
        assertEquals(1.0, combos.get(0).get("holdingDays"));
        assertEquals(10.0, combos.get(4).get("holdingDays"));
    }

    @Test
    @DisplayName("an empty axis is skipped rather than collapsing the grid to nothing")
    void emptyAxisIsSkipped() {
        // A cartesian product with an empty set is empty - which would silently return no
        // combinations at all because one box was left blank on screen.
        List<Map<String, Double>> combos = expand(List.of(
            new Axis("rsiLevel", List.of(45.0, 55.0)),
            new Axis("volumeLookback", List.of())));
        assertEquals(2, combos.size());
        combos.forEach(c -> assertFalse(c.containsKey("volumeLookback")));
    }

    @Test
    @DisplayName("no axes at all yields nothing to run")
    void noAxesYieldsNothing() {
        assertTrue(expand(List.of()).isEmpty());
        assertTrue(expand(null).isEmpty());
    }

    @Test
    @DisplayName("the cap is set where a grid stops being a request and becomes a job")
    void capIsAboveTheSpecGrid() {
        // The specification's 100-combination grid must fit; a careless 3,000 must not.
        assertTrue(BacktestOptimizerService.MAX_COMBINATIONS >= 100);
        List<Map<String, Double>> huge = expand(List.of(
            new Axis("a", List.of(1.0, 2.0, 3.0, 4.0, 5.0, 6.0, 7.0, 8.0, 9.0, 10.0)),
            new Axis("b", List.of(1.0, 2.0, 3.0, 4.0, 5.0, 6.0, 7.0, 8.0, 9.0, 10.0)),
            new Axis("c", List.of(1.0, 2.0, 3.0, 4.0, 5.0))));
        assertEquals(500, huge.size());
        assertTrue(huge.size() > BacktestOptimizerService.MAX_COMBINATIONS,
            "a 500-run grid must be refused rather than started");
    }

    @Test
    @DisplayName("expansion order is stable, so two runs of one grid line up row for row")
    void orderIsStable() {
        List<Axis> axes = List.of(
            new Axis("a", List.of(1.0, 2.0)),
            new Axis("b", List.of(10.0, 20.0)));
        assertEquals(expand(axes).toString(), expand(axes).toString());
    }
}
