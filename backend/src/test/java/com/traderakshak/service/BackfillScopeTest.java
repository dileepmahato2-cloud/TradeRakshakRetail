package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The backfill scope a Data Warehouse request asks for. */
class BackfillScopeTest {

    @Test
    @DisplayName("NIFTY500 in any spelling selects the Nifty 500 constituents")
    void nifty500() {
        for (String v : new String[]{"NIFTY500", "nifty500", "NIFTY_500", "Nifty 500"}) {
            assertEquals(DhanHistoricalBackfillService.SCOPE_NIFTY500,
                         DhanHistoricalBackfillService.backfillScope(v), v);
        }
    }

    @Test
    @DisplayName("TRACKED stays tracked; anything else, or nothing, is the whole category as before")
    void others() {
        assertEquals("TRACKED", DhanHistoricalBackfillService.backfillScope("tracked"));
        assertEquals("ALL", DhanHistoricalBackfillService.backfillScope("ALL"));
        assertEquals("ALL", DhanHistoricalBackfillService.backfillScope(null));
        assertEquals("ALL", DhanHistoricalBackfillService.backfillScope("something"));
    }
}
