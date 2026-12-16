package com.traderakshak.service;

import org.junit.jupiter.api.Test;

import static com.traderakshak.service.StockTrackerService.whyTodayWasNotJudged;
import static org.junit.jupiter.api.Assertions.*;

/** A list is called today's only when today's prices were judged. */
class TodayNotJudgedTest {

    static final String TODAY = "2026-12-14";

    @Test
    void aNormalDayIsJudged() {
        assertNull(whyTodayWasNotJudged("2026-12-11", "2026-12-11", TODAY, false));
    }

    @Test
    void theDayWhosePricesAreIncompleteIsNamed() {
        String why = whyTodayWasNotJudged("2026-12-04", "2026-12-11", TODAY, false);
        assertTrue(why.contains("2026-12-11") && !why.contains("2026-12-04"), why);
    }

    @Test
    void withoutLivePricesTheStoredDayIsNotCalledToday() {
        assertTrue(whyTodayWasNotJudged("2026-12-11", "2026-12-11", TODAY, true).startsWith("No live prices"));
    }

    @Test
    void aHalfStoredTodayIsNotAMissingDay() {
        assertTrue(whyTodayWasNotJudged("2026-12-11", TODAY, TODAY, false).contains("part of today's"));
    }
}
