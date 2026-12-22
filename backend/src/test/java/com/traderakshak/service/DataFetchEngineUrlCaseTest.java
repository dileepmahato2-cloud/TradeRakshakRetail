package com.traderakshak.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Task 4 (R2): every data type has an explicit file list, or none; nothing falls through to the equity bhavcopy. */
class DataFetchEngineUrlCaseTest {

    @Test
    void dailyBhavcopyHasItsOwnCase() {
        assertEquals("daily", DataFetchEngine.urlCaseFor("daily bhavcopy (ohlcv)", "NSE"));
    }

    @Test
    void knownFileTypesKeepTheirCases() {
        assertEquals("fo", DataFetchEngine.urlCaseFor("f&o bhavcopy", "NSE"));
        assertEquals("delivery", DataFetchEngine.urlCaseFor("delivery volume", "NSE MTO"));
        assertEquals("snapshot", DataFetchEngine.urlCaseFor("52w/ath/snapshot", "NSE"));
    }

    @Test
    void typesWithoutABhavcopyFileAreNotSupported() {
        // These all used to download the equity bhavcopy through the catch-all case.
        for (String t : new String[]{"option chain", "fii/dii data", "fundamentals", ""})
            assertNull(DataFetchEngine.urlCaseFor(t, "NSE"), t);
    }

    @Test
    void corporateActionsComeFromTheNsePrZipOnly() {
        // fix/fundamental-fetch reads them from bcddmmyyyy.csv in NSE's daily PR zip.
        assertEquals("corporate", DataFetchEngine.urlCaseFor("corporate actions", "NSE"));
        assertNull(DataFetchEngine.urlCaseFor("corporate actions", "BSE"));
    }
}
