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

    @Test
    void failedDatesAreSaidApartFromSkippedOnes() {
        assertEquals("Fetched 32 date(s) successfully. Skipped 16 (weekend, holiday or already stored). 2 could not be fetched; see Details for the reason.",
            DataFetchEngine.partialMessage(32, 16, 2));
        assertEquals("Fetched 5 date(s) successfully. Skipped 2 (weekend, holiday or already stored).", DataFetchEngine.partialMessage(5, 2, 0));
    }

    /** Dates checked against NSE's calendar and the stored prices of 2026-11-09 and 2026-11-25 (2,900+ stocks each). */
    @Test
    void holidaysComeFromTheStoredNseCalendar() {
        java.util.Set<java.time.LocalDate> nse = java.util.Set.of(java.time.LocalDate.of(2026, 11, 10), java.time.LocalDate.of(2026, 11, 24));
        assertTrue(DataFetchEngine.isExchangeHoliday(java.time.LocalDate.of(2026, 11, 24), nse));
        assertFalse(DataFetchEngine.isExchangeHoliday(java.time.LocalDate.of(2026, 11, 9), nse));
        assertFalse(DataFetchEngine.isExchangeHoliday(java.time.LocalDate.of(2026, 11, 25), nse));
        assertTrue(DataFetchEngine.isExchangeHoliday(java.time.LocalDate.of(2025, 12, 25), nse));
    }
}
