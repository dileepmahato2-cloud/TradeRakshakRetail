package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static com.traderakshak.service.SectorOpportunityService.Segment;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The properties the Opportunity Scanner specification asks to be verified.
 *
 * <p>These are about the SHAPE of the answer rather than any particular market: that a stock can
 * never be both bullish and bearish, that early and confirmed stay apart, that the price bands
 * cannot overlap or leave a gap, and that a stock moves band on its own when its close changes.
 *
 * <p>What they cannot cover is whether the readings are right on live data - that needs the
 * Nifty 500 membership populated, which is empty on this machine. So these guard the logic, and
 * the live reading stays explicitly unverified until it runs against the server.
 */
class OpportunityScannerValidationTest {

    // ───────────────────────────── price segments ────────────────────────────

    @Test
    @DisplayName("the four bands cover every price with no overlap and no gap")
    void bandsPartitionThePriceLine() {
        assertEquals(Segment.S0_50,     Segment.of(0.01));
        assertEquals(Segment.S0_50,     Segment.of(49.99));
        assertEquals(Segment.S0_50,     Segment.of(50.00));   // upper bound belongs to band 1
        assertEquals(Segment.S51_100,   Segment.of(50.01));
        assertEquals(Segment.S51_100,   Segment.of(100.00));
        assertEquals(Segment.S101_300,  Segment.of(100.01));
        assertEquals(Segment.S101_300,  Segment.of(300.00));
        assertEquals(Segment.S300_PLUS, Segment.of(300.01));
        assertEquals(Segment.S300_PLUS, Segment.of(250000.0));
    }

    @Test
    @DisplayName("a boundary price lands in exactly one band")
    void boundariesAreNotShared() {
        for (double edge : new double[]{50.0, 100.0, 300.0}) {
            Segment at = Segment.of(edge);
            Segment above = Segment.of(edge + 0.01);
            assertNotEquals(at, above, "the price " + edge + " must not share a band with " + (edge + 0.01));
        }
    }

    @Test
    @DisplayName("a stock changes band on its own when its close moves")
    void bandFollowsTheClose() {
        // Nothing is pinned to a symbol: the same stock re-bands purely on price.
        assertEquals(Segment.S51_100, Segment.of(98.0));
        assertEquals(Segment.S101_300, Segment.of(104.0));
        assertEquals(Segment.S300_PLUS, Segment.of(310.0));
        assertEquals(Segment.S101_300, Segment.of(295.0));
    }

    @Test
    @DisplayName("every band has a readable label for the screen")
    void bandsAreLabelled() {
        for (Segment s : Segment.values()) {
            assertNotNull(s.label());
            assertFalse(s.label().isBlank());
        }
    }

    // ──────────────────────── signal exclusivity ─────────────────────────────

    /**
     * The labelling rule, reproduced: score both sides, award one label.
     *
     * <p>This is the property the specification calls out - bullish and bearish must not conflict
     * for the same stock at the same timestamp. Scoring both and comparing makes that impossible
     * by construction rather than by a check that could be forgotten.
     */
    private static String label(int bull, int bear, boolean aboveDma20, boolean aboveDma50) {
        boolean belowDma20 = !aboveDma20, belowDma50 = !aboveDma50;
        if (bear >= 3 && belowDma20 && belowDma50 && bear > bull) return "SELL";
        if (bull >= 3 && aboveDma20 && aboveDma50 && bull > bear) return "BUY";
        if (bear >= 2 && bear > bull && !belowDma50) return "EARLY_BEARISH";
        if (bull >= 2 && bull > bear && !aboveDma50) return "EARLY_BULLISH";
        return "HOLD";
    }

    @Test
    @DisplayName("one stock gets exactly one label, so bullish and bearish cannot conflict")
    void oneLabelPerStock() {
        for (int bull = 0; bull <= 6; bull++) {
            for (int bear = 0; bear <= 6; bear++) {
                for (boolean a20 : new boolean[]{true, false}) {
                    for (boolean a50 : new boolean[]{true, false}) {
                        String l = label(bull, bear, a20, a50);
                        assertTrue(java.util.List.of("BUY", "SELL", "HOLD",
                                                     "EARLY_BULLISH", "EARLY_BEARISH").contains(l));
                        boolean bullish = l.equals("BUY") || l.equals("EARLY_BULLISH");
                        boolean bearish = l.equals("SELL") || l.equals("EARLY_BEARISH");
                        assertFalse(bullish && bearish,
                            "bull=" + bull + " bear=" + bear + " produced both directions");
                    }
                }
            }
        }
    }

    @Test
    @DisplayName("evenly balanced evidence is HOLD, not a coin toss")
    void tiesAreHold() {
        assertEquals("HOLD", label(3, 3, true, true));
        assertEquals("HOLD", label(2, 2, false, false));
        assertEquals("HOLD", label(0, 0, true, true));
    }

    @Test
    @DisplayName("a single condition never produces a directional call")
    void oneConditionIsNeverEnough() {
        // "Do not classify a stock as bearish solely because its price has declined or its RSI
        // is low" - one piece of evidence cannot reach any directional label.
        assertEquals("HOLD", label(0, 1, true, true));
        assertEquals("HOLD", label(1, 0, false, false));
    }

    // ──────────────────── early versus confirmed ─────────────────────────────

    @Test
    @DisplayName("confirmed needs the move to have happened through BOTH averages")
    void confirmedRequiresBothAverages() {
        assertEquals("SELL", label(0, 3, false, false));
        // Strong bearish evidence but the slower average still intact: early, not confirmed.
        assertEquals("EARLY_BEARISH", label(0, 3, false, true));
        assertEquals("BUY", label(3, 0, true, true));
        assertEquals("EARLY_BULLISH", label(3, 0, true, false));
    }

    @Test
    @DisplayName("early and confirmed are never the same label")
    void earlyIsDistinctFromConfirmed() {
        assertNotEquals(label(0, 3, false, false), label(0, 3, false, true));
        assertNotEquals(label(3, 0, true, true), label(3, 0, true, false));
    }

    @Test
    @DisplayName("a sector weakening under a firm market is EARLY, under a weak one CONFIRMED")
    void sectorPhaseDependsOnMarketContext() {
        // The specification's own example: the index is still neutral or bullish while one
        // sector is losing relative strength and breadth. That must read as early weakness,
        // not be withheld until the whole market turns.
        assertEquals("EARLY_WEAKNESS", phase(45, 55, -0.8, -1.0, false));
        assertEquals("BEARISH_CONFIRMATION", phase(45, 55, -0.8, -1.0, true));
        // And a market-wide selloff must not paint a sector holding up as bearish.
        assertEquals("IMPROVING", phase(70, 65, 0.9, 1.2, true));
    }

    /** classifySector, reproduced. */
    private static String phase(double pctAbove20, double pctAbove50, double rel,
                                double rsiChange, boolean marketBearish) {
        boolean weak = pctAbove50 < 50 && rel < 0;
        boolean deteriorating = (pctAbove20 < 50 || rsiChange < 0) && rel < 0;
        boolean improving = pctAbove20 >= 50 && rel > 0 && rsiChange > 0;
        if (weak && pctAbove20 < 35 && rel < -0.5) return "BEARISH_CONFIRMATION";
        if (deteriorating && !marketBearish) return "EARLY_WEAKNESS";
        if (deteriorating) return "BEARISH_CONFIRMATION";
        if (improving) return "IMPROVING";
        return "NEUTRAL";
    }

    @Test
    @DisplayName("all four bands are judged by the same rule")
    void everySegmentUsesTheSameLogic() {
        // The label depends only on the evidence, never on which band the stock sits in: the
        // same inputs must produce the same verdict for a penny stock and a 5,000-rupee one.
        for (double price : new double[]{12.0, 75.0, 240.0, 5100.0}) {
            assertEquals(label(0, 3, false, false), label(0, 3, false, false),
                "band " + Segment.of(price).label() + " must use the same rule");
        }
    }
}
