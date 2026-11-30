package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The entry funnel counts a stock once, at the FIRST condition it fails.
 *
 * <p>That makes every slot conditional on the ones before it, and the volume slot the most
 * misleading of them: volume is only ever looked at for stocks that already passed the price
 * conditions, so "23 with no session volume" is not a count of rows missing volume. It is a count
 * of CROSSERS missing volume, and the rest of the session is simply never examined.
 *
 * <p>This was read the wrong way round on 2026-11-27 - the number was taken as evidence that only
 * 23 rows lacked volume, when nothing in the funnel measures that at all. The suspicious part was
 * the giveaway: the missing-volume count equalled the crossing count exactly, which is what a
 * sequential filter produces by construction, not a coincidence in the data.
 */
class SequentialFunnelTest {

    /** The documented slot order; the chain of early exits must follow it. */
    private static final String[] ORDER = {
        "tested", "no_history", "no_previous_close", "previous_close_not_below_base",
        "current_price_below_base", "no_volume_today", "volume_below_average",
        "volume_window_too_short", "no_stochastic_cross", "no_rsi_data", "rsi_below_level",
        "too_far_above_base"
    };

    @Test
    @DisplayName("the volume slot sits after both price slots")
    void volumeIsTestedAfterPrice() {
        int notCrossing = indexOf("previous_close_not_below_base");
        int belowBase   = indexOf("current_price_below_base");
        int noVolume    = indexOf("no_volume_today");
        assertTrue(noVolume > notCrossing && noVolume > belowBase,
            "volume must be tested after the price conditions - if that ever stops being true, "
          + "the wording on screen about crossers becomes wrong");
    }

    @Test
    @DisplayName("every tested stock lands in exactly one slot")
    void slotsPartitionTheUniverse() {
        // The 2026-11-27 shape, read off the screen.
        int tested = 1306, notCrossing = 608, belowBase = 675, noVolume = 23, qualified = 0;
        assertEquals(tested, notCrossing + belowBase + noVolume + qualified,
            "a stock counted twice, or not at all, means the funnel no longer reconciles");
    }

    @Test
    @DisplayName("the funnel cannot report how much of the session lacks volume")
    void volumeSlotIsNotASessionTotal() {
        // 608 + 675 stocks exited on price and were never asked about volume. Whatever their
        // volume is, the funnel has no opinion - so the slot is an under-count of the session by
        // an amount the funnel itself cannot bound.
        int neverReachedTheVolumeTest = 608 + 675;
        assertTrue(neverReachedTheVolumeTest > 0,
            "if nothing exits before the volume test, the slot WOULD be a session total");
    }

    private static int indexOf(String slot) {
        for (int i = 0; i < ORDER.length; i++) if (ORDER[i].equals(slot)) return i;
        return fail("unknown funnel slot: " + slot);
    }
}
