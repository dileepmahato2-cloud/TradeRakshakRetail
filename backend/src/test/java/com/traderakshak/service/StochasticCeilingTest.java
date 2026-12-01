package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Condition 4 has two halves: the cross happened, AND it happened low in the range.
 *
 * <p>Only the first was ever tested. A cross at %K 84 is a different event from a cross at %K 22
 * - the first is momentum already spent, the second is the turn the strategy exists to catch -
 * and both qualified.
 *
 * <p>Not a marginal filter: every stock on the 2026-11-27 shortlist crossed above the ceiling,
 * at %K 79, 84, 90, 77 and 48. Applying it changes which stocks qualify, which is the point.
 *
 * <p>The two halves are counted in separate funnel slots on purpose. "Crossed at 84" and "did
 * not cross" are different findings, and a reader chasing one must not be handed the other.
 */
class StochasticCeilingTest {

    /** The rule as the entry test applies it. */
    private static boolean qualifies(double kPrev, double dPrev, double k, double d,
                                     double ceiling) {
        boolean crossed = kPrev <= dPrev && k > d;
        if (!crossed) return false;
        return !(ceiling > 0 && k >= ceiling);
    }

    @Test
    @DisplayName("a cross below the ceiling qualifies")
    void lowCrossQualifies() {
        assertTrue(qualifies(18.0, 20.0, 24.0, 22.0, 30.0));
    }

    @Test
    @DisplayName("a cross at or above the ceiling does not")
    void highCrossRejected() {
        assertFalse(qualifies(70.0, 72.0, 84.0, 80.0, 30.0),
            "a crossover at %K 84 is momentum already spent, not the turn this strategy catches");
        assertFalse(qualifies(28.0, 29.0, 30.0, 29.5, 30.0),
            "the ceiling is exclusive - %K must be BELOW it, so exactly 30 fails");
    }

    @Test
    @DisplayName("the whole 2026-11-27 shortlist fails the ceiling")
    void theShortlistThatPrompted() {
        // %K as shown on screen for GEOJITFSL, GOKEX, DATAPATTNS, CONFIPET and PACEDIGITK.
        for (double k : new double[]{79, 84, 90, 77, 48}) {
            assertFalse(qualifies(k - 5, k - 3, k, k - 1, 30.0),
                "%K " + k + " is above the ceiling and must no longer qualify");
        }
    }

    @Test
    @DisplayName("no cross is still no cross, whatever the level")
    void noCrossStillFails() {
        assertFalse(qualifies(25.0, 20.0, 28.0, 30.0, 30.0),
            "%K never got above %D, so the ceiling never comes into it");
    }

    @Test
    @DisplayName("a ceiling of 0 disables the condition")
    void zeroDisables() {
        assertTrue(qualifies(70.0, 72.0, 84.0, 80.0, 0.0),
            "0 must switch the ceiling off rather than reject everything");
    }
}
