package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A finalized row must record whether its conditions were MET or merely unevaluated.
 *
 * <p>The 2026-11-27 session is the reason this distinction is stored rather than inferred: 23
 * stocks had crossed their base price and were dropped before the volume, RSI and stochastic
 * tests could run, and the screen reported that as "0 qualified" in the same words it would use
 * for a day where every stock was judged and genuinely failed. One is a result, the other an
 * outage. Written into the permanent record, that confusion would outlive the screen.
 */
class QualificationStatusTest {

    private static Map<String, Object> row(Object volRatio, Object rsi, Object k, Object d,
                                           Boolean windowFull) {
        Map<String, Object> r = new HashMap<>();
        r.put("volume_ratio", volRatio);
        r.put("rsi14", rsi);
        r.put("stoch_k", k);
        r.put("stoch_d", d);
        r.put("volume_window_full", windowFull);
        return r;
    }

    @Test
    @DisplayName("every condition measured on a full window is Qualified")
    void fullyMeasured() {
        assertEquals("Qualified", StockTrackerService.qualificationStatusOf(
            row(1.8, 52.0, 30.0, 25.0, true)));
    }

    @Test
    @DisplayName("an unmeasured stochastic is Pending, not Qualified")
    void missingStochasticIsPending() {
        assertEquals("Pending", StockTrackerService.qualificationStatusOf(
            row(1.8, 52.0, null, 25.0, true)));
    }

    @Test
    @DisplayName("an unmeasured volume ratio is Pending")
    void missingVolumeIsPending() {
        assertEquals("Pending", StockTrackerService.qualificationStatusOf(
            row(null, 52.0, 30.0, 25.0, true)));
    }

    @Test
    @DisplayName("a short volume window is Pending even when every figure is present")
    void shortWindowIsPending() {
        assertEquals("Pending", StockTrackerService.qualificationStatusOf(
            row(1.8, 52.0, 30.0, 25.0, false)),
            "a ratio measured over six sessions is not the twenty-session ratio the rule names");
    }

    @Test
    @DisplayName("zero is a reading, not a missing value")
    void zeroIsMeasured() {
        // %K of 0 is a real reading at the bottom of the range. getD would return 0.0 for an
        // absent key too, which is exactly why storage goes through dOrNull instead.
        assertEquals("Qualified", StockTrackerService.qualificationStatusOf(
            row(1.8, 52.0, 0.0, 0.0, true)));
        assertNull(StockTrackerService.dOrNull(row(null, null, null, null, true), "stoch_k"));
        assertEquals(0.0, StockTrackerService.dOrNull(row(1.0, 1.0, 0.0, 1.0, true), "stoch_k"));
    }

    @Test
    @DisplayName("a stale price freezes the row Pending however good the conditions")
    void stalePriceIsAlwaysPending() {
        Map<String, Object> perfect = row(1.8, 52.0, 30.0, 25.0, true);
        assertEquals("Qualified", StockTrackerService.finalizedStatus(perfect, true));
        assertEquals("Pending", StockTrackerService.finalizedStatus(perfect, false),
            "the four conditions were evaluated against figures that are not this session's, so "
          + "the row cannot claim to be qualified AS OF this session");
    }

    @Test
    @DisplayName("a stale price never upgrades an already-pending row")
    void stalePriceDoesNotUpgrade() {
        Map<String, Object> thin = row(1.8, 52.0, null, 25.0, true);
        assertEquals("Pending", StockTrackerService.finalizedStatus(thin, true));
        assertEquals("Pending", StockTrackerService.finalizedStatus(thin, false));
    }

    @Test
    @DisplayName("the four return states are the strings the spec names")
    void returnStatesAreNamed() {
        assertEquals("Entry Price Unavailable", StockTrackerService.RS_ENTRY_UNAVAILABLE);
        assertEquals("Exit Price Pending",      StockTrackerService.RS_EXIT_PENDING);
        assertEquals("Exit Price Unavailable",  StockTrackerService.RS_EXIT_UNAVAILABLE);
        assertEquals("Return Available",        StockTrackerService.RS_AVAILABLE);
    }
}
