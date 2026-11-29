package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.Set;
import java.util.function.Predicate;

import static com.traderakshak.service.StockTrackerService.tradingSessionsBetween;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * How stale the data actually is, measured in trading sessions rather than calendar days.
 *
 * <p>The case this exists for: the 2026-11-27 session read on 2026-11-29. Friday to Sunday is
 * two calendar days and ZERO trading sessions - nothing is missing. The screen said "2 days
 * behind today", which sends somebody to backfill sessions that never existed and makes a
 * perfectly current dataset look broken. Every assertion below is about not repeating that.
 */
class TradingSessionsBehindTest {

    private static final Predicate<LocalDate> NO_HOLIDAYS = d -> false;

    @Test
    @DisplayName("Friday's session read on Sunday is ZERO sessions behind, not two days")
    void fridayReadOnSundayIsCurrent() {
        // The exact dates from the screenshot.
        LocalDate friday = LocalDate.of(2026, 11, 27);
        LocalDate sunday = LocalDate.of(2026, 11, 29);
        assertEquals(java.time.DayOfWeek.FRIDAY, friday.getDayOfWeek(), "27 Nov 2026 is a Friday");
        assertEquals(java.time.DayOfWeek.SUNDAY, sunday.getDayOfWeek(), "29 Nov 2026 is a Sunday");
        assertEquals(0, tradingSessionsBetween(friday, sunday, NO_HOLIDAYS),
            "nothing has traded since Friday, so nothing is missing");
    }

    @Test
    @DisplayName("Friday read on Saturday is also zero")
    void fridayReadOnSaturday() {
        assertEquals(0, tradingSessionsBetween(
            LocalDate.of(2026, 11, 27), LocalDate.of(2026, 11, 28), NO_HOLIDAYS));
    }

    @Test
    @DisplayName("Friday read on Monday is still zero - Monday has not closed yet")
    void todayDoesNotCount() {
        // Monday is in progress. Data for a session that has not finished is not missing.
        assertEquals(0, tradingSessionsBetween(
            LocalDate.of(2026, 11, 27), LocalDate.of(2026, 11, 30), NO_HOLIDAYS));
    }

    @Test
    @DisplayName("Friday read on Tuesday is one session behind - Monday closed and is absent")
    void genuinelyBehindIsReported() {
        assertEquals(1, tradingSessionsBetween(
            LocalDate.of(2026, 11, 27), LocalDate.of(2026, 12, 1), NO_HOLIDAYS),
            "Monday 30 Nov closed without being stored - that IS a gap");
    }

    @Test
    @DisplayName("a week of absence counts only the five weekdays")
    void weekendsNeverCount() {
        // Fri 20 Nov -> Fri 27 Nov: Mon 23, Tue 24, Wed 25, Thu 26 closed. Fri 27 is today.
        assertEquals(4, tradingSessionsBetween(
            LocalDate.of(2026, 11, 20), LocalDate.of(2026, 11, 27), NO_HOLIDAYS));
    }

    @Test
    @DisplayName("an exchange holiday is not a missing session")
    void holidaysAreNotGaps() {
        Predicate<LocalDate> holidays = Set.of(
            LocalDate.of(2026, 11, 24), LocalDate.of(2026, 11, 25))::contains;
        // Fri 20 -> Fri 27 with Tue and Wed closed for a holiday leaves Mon 23 and Thu 26.
        assertEquals(2, tradingSessionsBetween(
            LocalDate.of(2026, 11, 20), LocalDate.of(2026, 11, 27), holidays));
    }

    @Test
    @DisplayName("the same day, or a future stored session, is never negative")
    void degenerateInputs() {
        LocalDate d = LocalDate.of(2026, 11, 27);
        assertEquals(0, tradingSessionsBetween(d, d, NO_HOLIDAYS));
        assertEquals(0, tradingSessionsBetween(d, d.minusDays(5), NO_HOLIDAYS),
            "a stored session ahead of today is a clock problem, not a negative gap");
        assertEquals(0, tradingSessionsBetween(null, d, NO_HOLIDAYS));
        assertEquals(0, tradingSessionsBetween(d, null, NO_HOLIDAYS));
    }

    @Test
    @DisplayName("a null holiday predicate still gets weekends right")
    void nullPredicateIsSafe() {
        assertEquals(0, tradingSessionsBetween(
            LocalDate.of(2026, 11, 27), LocalDate.of(2026, 11, 29), null));
        assertEquals(1, tradingSessionsBetween(
            LocalDate.of(2026, 11, 27), LocalDate.of(2026, 12, 1), null));
    }

    @Test
    @DisplayName("the four sessions lost in November are counted as four, not as calendar days")
    void theNovemberGap() {
        // 23 Nov stored, read on 30 Nov: 24, 25, 26, 27 closed and were absent - the real
        // incident this platform already suffered. Calendar subtraction would say 7.
        assertEquals(4, tradingSessionsBetween(
            LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 30), NO_HOLIDAYS));
    }
}
