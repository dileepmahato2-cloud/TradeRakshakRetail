package com.traderakshak.service;

import org.junit.jupiter.api.Test;

import java.time.LocalTime;

import static com.traderakshak.service.StockTrackerService.Entry930Phase.*;
import static org.junit.jupiter.api.Assertions.*;

/** The clock rules of the 09:30 entry, without the database. */
class Entry930RulesTest {

    private static final LocalTime AT = LocalTime.of(9, 30);
    private static final LocalTime END = LocalTime.of(9, 35);

    private static StockTrackerService.Entry930Phase phase(String entryDay, String today, String now) {
        return StockTrackerService.entry930Phase(entryDay, today, LocalTime.parse(now), AT, END);
    }

    @Test
    void entryIsPendingUntil0930OnTheEntryDay() {
        assertEquals(PENDING, phase("2026-12-09", "2026-12-08", "15:20"), "entry day not reached");
        assertEquals(PENDING, phase("2026-12-09", "2026-12-09", "09:00"));
        assertEquals(PENDING, phase("2026-12-09", "2026-12-09", "09:29"));
    }

    @Test
    void capturedPriceOnlyInsideTheWindowThenFallbackIsAllowed() {
        assertEquals(CAPTURING, phase("2026-12-09", "2026-12-09", "09:30"));
        assertEquals(CAPTURING, phase("2026-12-09", "2026-12-09", "09:34"));
        assertEquals(DUE, phase("2026-12-09", "2026-12-09", "09:35"));
        assertEquals(DUE, phase("2026-12-09", "2026-12-12", "08:00"), "an earlier entry day");
    }

    @Test
    void exitOnlyFromTheClose() {
        assertFalse(StockTrackerService.exitDue("2026-12-09", "2026-12-09", LocalTime.of(15, 29)));
        assertTrue(StockTrackerService.exitDue("2026-12-09", "2026-12-09", LocalTime.of(15, 30)));
        assertTrue(StockTrackerService.exitDue("2026-12-09", "2026-12-10", LocalTime.of(9, 0)));
        assertFalse(StockTrackerService.exitDue("2026-12-10", "2026-12-09", LocalTime.of(16, 0)));
    }

    @Test
    void returnIsExitOrCmpAgainstThe0930Entry() {
        assertEquals(-0.32, StockTrackerService.yesterdayReturnPct(1353.4, 1349.1));
        assertNull(StockTrackerService.yesterdayReturnPct(0, 1349.1), "no entry, no return");
    }
}
