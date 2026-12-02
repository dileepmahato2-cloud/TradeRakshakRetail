package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * The two strategies' frozen lists must never be mistaken for one another.
 *
 * <p>volbreakout_shortlist held one row set per session with nothing to say which strategy chose
 * it, so the second strategy to freeze a day collided with the first on the unique index and was
 * dropped by ON CONFLICT DO NOTHING - no error, no row. Only one list ever existed, which is why
 * the Volume section has never had a "Yesterday Qualified" list of its own to read.
 *
 * <p>strategy_key is a DATABASE key. A typo in it writes a third strategy nobody reads, on the
 * table whose entire purpose is to be the record of what was selected - so the value is produced
 * by one function and that function is pinned here.
 */
class StrategyKeyTest {

    @Test
    @DisplayName("the two keys are distinct")
    void twoStrategiesTwoKeys() {
        assertNotEquals(StockTrackerService.STRATEGY_STOCH, StockTrackerService.STRATEGY_VOLUME,
            "one key for both strategies is the collision this column exists to end");
    }

    @Test
    @DisplayName("VOLUME is recognised in any casing or spacing")
    void volumeNormalises() {
        for (String raw : new String[]{"VOLUME", "volume", " Volume ", "vOlUmE"}) {
            assertEquals(StockTrackerService.STRATEGY_VOLUME,
                StockTrackerService.normalizeStrategyKey(raw),
                "a query parameter typed by hand must still find its own list: " + raw);
        }
    }

    @Test
    @DisplayName("anything unrecognised falls back to the stochastic strategy, never to a new key")
    void unknownFallsBackRatherThanInventing() {
        // The danger is not an unknown key being rejected - it is one being STORED. A row written
        // under "VOLUMNE" is invisible to every reader and looks exactly like a day that was
        // never frozen.
        for (String raw : new String[]{null, "", "   ", "VOLUMNE", "BOTH", "stoch", "anything"}) {
            String k = StockTrackerService.normalizeStrategyKey(raw);
            assertEquals(StockTrackerService.STRATEGY_STOCH, k,
                "unrecognised input must resolve to a key the readers look for: " + raw);
        }
    }

    @Test
    @DisplayName("STOCH is the default, matching what is already stored")
    void defaultMatchesExistingHistory() {
        // V70 labels every pre-existing row STOCH because the stochastic strategy is the only one
        // the finalize path has ever run. The in-code default has to agree with the migration, or
        // history written before the column existed becomes unreadable by the section that wrote
        // it.
        assertEquals("STOCH", StockTrackerService.STRATEGY_STOCH);
        assertEquals(StockTrackerService.STRATEGY_STOCH,
            StockTrackerService.normalizeStrategyKey(null));
    }
}
