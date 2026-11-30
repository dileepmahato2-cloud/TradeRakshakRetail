package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A day is "already fetched" only when it is also COMPLETE.
 *
 * <p>The incremental fetch asked {@code COUNT(*) > 0} and skipped the day on any row at all. On
 * 2026-11-27 that meant daily rows carrying a price but no volume read as data in hand: 23 stocks
 * that had genuinely crossed their base price were never judged, because the volume test had
 * nothing to read, and every repair attempt skipped the day again. The dialog even told the user
 * to "use force-fetch" - a control that does not exist in this codebase.
 *
 * <p>Re-fetching heals the day, because the equity import upserts and sets volume from the new
 * row. So the asymmetry is deliberate: skipping a day that is actually incomplete costs a
 * permanent hole, while re-fetching a complete one costs one idempotent download.
 */
class IncrementalFetchSkipTest {

    @Test
    @DisplayName("a day with no rows has not been fetched")
    void emptyDayIsNotComplete() {
        assertFalse(DataFetchEngine.dailyEquityDayIsComplete(0, 0));
    }

    @Test
    @DisplayName("a fully usable day is skipped")
    void completeDayIsSkipped() {
        assertTrue(DataFetchEngine.dailyEquityDayIsComplete(2940, 0));
    }

    @Test
    @DisplayName("one row missing volume is enough to re-fetch the day")
    void singleGapForcesRefetch() {
        assertFalse(DataFetchEngine.dailyEquityDayIsComplete(2940, 1),
            "a day that still has a hole must not be reported as already fetched");
    }

    @Test
    @DisplayName("the 2026-11-27 shape re-fetches")
    void theSessionThatStartedThis() {
        assertFalse(DataFetchEngine.dailyEquityDayIsComplete(1306, 23),
            "1306 daily rows with 23 missing volume is an incomplete session, not a fetched one");
    }
}
