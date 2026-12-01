package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The live candle watchdog must measure HOW MANY STOCKS are being stored, not only how many
 * bucket times are.
 *
 * <p>This is the gap that hid a real outage. On 2026-11-30 this database held an intraday bar in
 * every bucket from 09:16 to 15:29, so the watchdog - which counted distinct bucket times and
 * nothing else - reported the session complete. Only 194 of 1,266 subscribed symbols had produced
 * a bar all day; 1,072 had none, and the 15:15 cut-off bar that the Entry price is read from
 * existed for 177 symbols instead of the whole universe. Every screen built from candles was
 * showing a sliver of the market under a green badge.
 *
 * <p>A count of bucket times cannot ever detect that, because one symbol ticking is enough to
 * create the bucket. The symbol dimension is therefore not a refinement of the old check - it is
 * the only one of the two that can see this failure at all.
 */
class LiveCandleUniverseCoverageTest {

    private static final double FLOOR = 0.5;

    @Test
    @DisplayName("the 30 Nov 2026 session is reported short, not complete")
    void theRealOutageIsDetected() {
        // Every bucket present, 194 of 1,266 symbols covered.
        assertTrue(LiveCandleAggregator.universeIsShort(194, 1266, 375, FLOOR),
            "194 of 1,266 symbols is 15% of the universe; the session this came from was "
          + "reported complete and must now be reported short");
    }

    @Test
    @DisplayName("a healthy session is not flagged")
    void aFullUniverseIsNotShort() {
        assertFalse(LiveCandleAggregator.universeIsShort(1240, 1266, 375, FLOOR),
            "a few illiquid names not printing in the newest bucket is a normal market, not a "
          + "fault - crying wolf here would retire the check within a week");
    }

    @Test
    @DisplayName("exactly at the floor is not short")
    void theFloorItselfPasses() {
        assertFalse(LiveCandleAggregator.universeIsShort(633, 1266, 375, FLOOR),
            "the floor is the lowest acceptable coverage, not the first unacceptable one");
        assertTrue(LiveCandleAggregator.universeIsShort(632, 1266, 375, FLOOR),
            "one symbol below the floor is below the floor");
    }

    @Test
    @DisplayName("an unmeasurable universe is not a short one")
    void nothingToJudgeAgainstIsNotAFault() {
        // No subscriptions recorded: the feed may not have connected, or this may be a database
        // restored from a backup. Either way the watchdog knows nothing about the universe, and
        // reporting "most of the market is not being stored" from no evidence would be the same
        // class of mistake as the one this check fixes.
        assertFalse(LiveCandleAggregator.universeIsShort(0, 0, 375, FLOOR),
            "no subscription rows means no judgement, not a fault");
        assertFalse(LiveCandleAggregator.universeIsShort(0, 1266, 0, FLOOR),
            "before any bucket is stored there is nothing to measure coverage of - the empty "
          + "session is already reported by the bucket count");
    }

    @Test
    @DisplayName("a feed that delivers nothing at all is short")
    void zeroSymbolsInAStoredBucketIsShort() {
        // Buckets exist, no symbol resolves in the newest one. Pathological, but it must not fall
        // through to OK on the strength of the bucket count.
        assertTrue(LiveCandleAggregator.universeIsShort(0, 1266, 375, FLOOR));
    }
}
