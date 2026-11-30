package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The Provisional row builder copies fields by name, and a forgotten name is invisible.
 *
 * <p>It builds a fresh map rather than passing the source row through, so a key left off the copy
 * list produces no error and no warning - just a column of dashes that looks like a broken
 * calculation. It has happened on this page at least four times: ATR, then volume ratio, then
 * Score and Weight Used, then seven columns at once (volume, its 20-session average, the ratio,
 * RSI and both stochastic readings). Every time the calculation underneath was correct.
 *
 * <p>Volume ratio matters most of the set: the Top 5 is RANKED by it, so a screen that cannot show
 * it cannot be checked against its own ordering.
 */
class ProvisionalColumnContractTest {

    @Test
    @DisplayName("the contract covers the columns the spec's Provisional table names")
    void contractMatchesTheSpecTable() {
        for (String required : new String[]{
                "rank", "symbol", "sector", "previous_close", "base_price", "current_price",
                "return_pct", "volume", "avg_20d_volume", "volume_ratio", "rsi14",
                "stoch_k", "stoch_d", "qualification_status"}) {
            assertTrue(StockTrackerService.PROVISIONAL_COLUMNS.contains(required),
                "the spec names a " + required + " column; the contract must list it");
        }
    }

    @Test
    @DisplayName("a complete row reports nothing missing")
    void completeRowPasses() {
        Map<String, Object> row = new HashMap<>();
        for (String k : StockTrackerService.PROVISIONAL_COLUMNS) row.put(k, 1.0);
        assertTrue(StockTrackerService.missingProvisionalColumns(row).isEmpty());
    }

    @Test
    @DisplayName("a null value is a reading, not an omission")
    void nullIsNotMissing() {
        Map<String, Object> row = new HashMap<>();
        for (String k : StockTrackerService.PROVISIONAL_COLUMNS) row.put(k, null);
        assertTrue(StockTrackerService.missingProvisionalColumns(row).isEmpty(),
            "an unmeasured stochastic is legitimately null; flagging it would cry wolf on "
          + "every thin row and the real omissions would be lost in the noise");
    }

    @Test
    @DisplayName("a dropped key is named")
    void droppedKeyIsReported() {
        Map<String, Object> row = new HashMap<>();
        for (String k : StockTrackerService.PROVISIONAL_COLUMNS) row.put(k, 1.0);
        row.remove("volume_ratio");
        assertEquals(java.util.List.of("volume_ratio"),
            StockTrackerService.missingProvisionalColumns(row),
            "the ranking key going missing must be the loudest case of all");
    }

    @Test
    @DisplayName("a null row is entirely missing, not an empty success")
    void nullRow() {
        assertEquals(StockTrackerService.PROVISIONAL_COLUMNS,
            StockTrackerService.missingProvisionalColumns(null));
    }
}
