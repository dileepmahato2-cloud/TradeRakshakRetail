package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The two writers of a folded daily bar must mark it the same way.
 *
 * <p>{@code StartupSyncService.newestBrokerDailySession()} decides which sessions have really
 * been fetched from the broker by excluding this marker. {@code LiveCandleAggregator} writes
 * folded bars during the session. If the two strings drift apart, a folded bar reads as an
 * official one, the next morning's gap fill starts after it, and any earlier session holding
 * only a folded bar is never asked for again - keeping its partial symbol coverage and its
 * missing volume for good.
 *
 * <p>That is not hypothetical: the aggregator wrote {@code 'CANDLE'} while the sync excluded
 * {@code 'Daily Candles (derived from intraday)'}, and 27 Nov 2026 sat on 1,304 tick-folded
 * bars with no volume while looking, to the fetcher, like a session already in hand.
 */
class DerivedDailyMarkerTest {

    @Test
    @DisplayName("both writers use the identical derived marker")
    void markersMatch() {
        assertEquals(StartupSyncService.DERIVED_DAILY_TYPE,
                     LiveCandleAggregator.DERIVED_DAILY_TYPE,
            "a folded bar must be recognisable as folded by the fetch that decides what to re-ask for");
    }

    @Test
    @DisplayName("the marker is not blank and not the plain candle type")
    void markerIsDistinctive() {
        String m = LiveCandleAggregator.DERIVED_DAILY_TYPE;
        assertNotNull(m);
        assertFalse(m.isBlank());
        assertNotEquals("CANDLE", m, "a folded bar must not wear the ordinary candle marker");
    }
}
