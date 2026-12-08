package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Live NSE index bars are stored, and stored apart from the equities. */
class LiveIndexCandleTest {

    @Test
    @DisplayName("The feed's index segment and the master's spelling both count as an index; equities do not")
    void indexSegment() {
        assertTrue(LiveCandleAggregator.isIndexSegment("IDX_I"));
        assertTrue(LiveCandleAggregator.isIndexSegment("NSE_I"));
        assertFalse(LiveCandleAggregator.isIndexSegment("NSE_EQ"));
        assertFalse(LiveCandleAggregator.isIndexSegment(null));
    }

    @Test
    @DisplayName("The index daily fold reads and writes only the index table, labelled INDEX")
    void indexFoldStaysInItsTable() {
        String sql = LiveCandleAggregator.INDEX_DAILY_FOLD_SQL;
        assertFalse(sql.contains("broker_market_candles"), "index fold must never touch the equity table");
        assertEquals(2, sql.split(LiveCandleAggregator.INDEX_TABLE, -1).length - 1,
            "inserts into and reads from broker_index_candles");
        assertTrue(sql.contains("'INDEX', 'INDEX'"));
        assertFalse(sql.contains("'EQUITY'"));
        // The equity fold is untouched by the derivation.
        assertTrue(LiveCandleAggregator.DAILY_FOLD_SQL.contains("'EQUITY', 'EQUITY'"));
        assertFalse(LiveCandleAggregator.DAILY_FOLD_SQL.contains(LiveCandleAggregator.INDEX_TABLE));
    }
}
