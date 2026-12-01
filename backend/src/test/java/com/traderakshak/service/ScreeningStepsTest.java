package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The stepped screening table, which must account for every stock it starts with.
 *
 * <p>The flat funnel gives a count per slot but not the shape of the run. It cannot show that a
 * condition was asked of 180 stocks rather than 1,300, so a count of 40 reads as small when it
 * may be nearly everything that got there. Master Command F.9 asks for the stepped form, with
 * each condition measured against what survived the one before.
 *
 * <p>The reconciliation is the point. If a slot is double-counted or missed, the table describes
 * a run that did not happen - which is the one thing a diagnostic must never do, and exactly the
 * failure that produced "1306 evaluated, 0 qualified, 908 rejected, 23 pending" with 375 stocks
 * in none of the three.
 */
class ScreeningStepsTest {

    /** Slots: tested, noBars, noPrev, notCrossing, belowBase, noVol, volBelow, window,
     *  noStoch, noRsiData, rsiBelow, tooFarAbove, stochKHigh. */
    private static int[] funnel(int tested, int noBars, int noPrev, int notCrossing, int belowBase,
                                int noVol, int volBelow, int window, int noStoch, int noRsiData,
                                int rsiBelow, int tooFar, int stochHigh) {
        return new int[]{tested, noBars, noPrev, notCrossing, belowBase, noVol, volBelow,
                         window, noStoch, noRsiData, rsiBelow, tooFar, stochHigh};
    }

    private static Map<String, Object> find(List<Map<String, Object>> steps, String contains) {
        return steps.stream().filter(s -> String.valueOf(s.get("condition")).contains(contains))
                    .findFirst().orElseThrow(() -> new AssertionError("no step matching " + contains));
    }

    @Test
    @DisplayName("every stock is accounted for exactly once")
    void reconciles() {
        // 100 tested: 10 no bars, 5 no prev close, 20 not crossing, 30 below base,
        // 4 no volume, 8 below average, 2 short window, 6 no stoch cross, 1 no RSI,
        // 3 RSI below, 0 too far, 4 %K too high -> 7 qualify.
        int[] f = funnel(100, 10, 5, 20, 30, 4, 8, 2, 6, 1, 3, 0, 4);
        List<Map<String, Object>> steps =
            StockTrackerService.screeningSteps(f, 7, true, true, true, true, 0, 30);
        assertTrue(StockTrackerService.stepsReconcile(steps, 7),
            "failed + pending + qualified must equal the number tested");
    }

    @Test
    @DisplayName("a condition is measured against what reached it, not the whole universe")
    void testedShrinks() {
        int[] f = funnel(1000, 0, 0, 800, 100, 0, 40, 0, 0, 0, 0, 0, 0);
        List<Map<String, Object>> steps =
            StockTrackerService.screeningSteps(f, 60, true, true, true, true, 0, 30);
        // 1000 - 100 below base = 900 reach the previous-close test; 800 fail it;
        // 100 reach the volume test, 40 fail it, so 60 remain.
        assertEquals(900, ((Number) find(steps, "Previous Close").get("tested")).intValue());
        assertEquals(100, ((Number) find(steps, "20-session average").get("tested")).intValue(),
            "the volume condition saw 100 stocks, not 1000 - that is the whole point of the table");
    }

    @Test
    @DisplayName("missing data is pending, never failed")
    void missingDataIsPending() {
        int[] f = funnel(50, 0, 0, 0, 0, 23, 0, 0, 0, 0, 0, 0, 0);
        List<Map<String, Object>> steps =
            StockTrackerService.screeningSteps(f, 27, true, true, true, true, 0, 30);
        Map<String, Object> vol = find(steps, "Volume recorded");
        assertEquals(23, ((Number) vol.get("pending")).intValue());
        assertEquals(0, ((Number) vol.get("failed")).intValue(),
            "23 stocks with no volume have not failed the volume test - nothing measured them");
    }

    @Test
    @DisplayName("a condition the caller does not apply is not shown as a step")
    void unusedConditionsAreOmitted() {
        int[] f = funnel(10, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        List<Map<String, Object>> steps =
            StockTrackerService.screeningSteps(f, 10, true, false, false, false, 0, 30);
        assertTrue(steps.stream().noneMatch(
            st -> String.valueOf(st.get("condition")).contains("Stochastic")),
            "listing a condition that was never applied would misdescribe the run");
    }

    @Test
    @DisplayName("the ceiling step appears only when a ceiling is set")
    void ceilingStepIsConditional() {
        int[] f = funnel(10, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        assertTrue(StockTrackerService.screeningSteps(f, 10, true, true, true, true, 0, 0)
            .stream().noneMatch(st -> String.valueOf(st.get("condition")).contains("%K below")));
        assertTrue(StockTrackerService.screeningSteps(f, 10, true, true, true, true, 0, 30)
            .stream().anyMatch(st -> String.valueOf(st.get("condition")).contains("%K below 30")),
            "a whole-number threshold reads as 30, not 30.0");
    }

    @Test
    @DisplayName("a short funnel from older code does not throw")
    void shorterFunnelTolerated() {
        int[] old = new int[]{40, 1, 1, 10, 5};
        List<Map<String, Object>> steps =
            StockTrackerService.screeningSteps(old, 23, true, true, true, true, 0, 30);
        assertFalse(steps.isEmpty());
    }
}
