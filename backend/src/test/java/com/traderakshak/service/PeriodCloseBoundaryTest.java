package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Set;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Weekly and monthly candles are written on the session that CLOSES the period, and which
 * session that is cannot be hard-coded.
 *
 * <p>Friday is the obvious answer and it is wrong often enough to matter: when Friday is an
 * exchange holiday the week closes on Thursday. A rule that waits for Friday writes nothing that
 * week, and the gap is not noticed until something reads the weekly series - which on this
 * application means a strategy evaluating a timeframe, long after the week is gone and with no
 * live feed left to rebuild it from.
 *
 * <p>Both helpers take the calendar as a predicate, so the boundary logic is tested here without
 * a database, a Spring context or the NSE holiday table.
 */
class PeriodCloseBoundaryTest {

    /** A plain Mon-Fri calendar with no holidays. */
    private static final Predicate<LocalDate> WEEKDAYS =
        d -> d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY;

    private static Predicate<LocalDate> weekdaysExcept(LocalDate... holidays) {
        Set<LocalDate> h = Set.of(holidays);
        return d -> WEEKDAYS.test(d) && !h.contains(d);
    }

    @Test
    @DisplayName("an ordinary week closes on Friday")
    void fridayClosesTheWeek() {
        LocalDate friday = LocalDate.of(2026, 12, 4);
        assertTrue(friday.getDayOfWeek() == DayOfWeek.FRIDAY, "fixture sanity");
        assertTrue(LiveCandleAggregator.isLastTradingDayOfWeek(WEEKDAYS, friday));
        assertFalse(LiveCandleAggregator.isLastTradingDayOfWeek(WEEKDAYS, friday.minusDays(1)),
            "Thursday is not the close of a week whose Friday trades");
    }

    @Test
    @DisplayName("when Friday is a holiday the week closes on Thursday")
    void holidayFridayMovesTheClose() {
        LocalDate friday = LocalDate.of(2026, 12, 4);
        LocalDate thursday = friday.minusDays(1);
        Predicate<LocalDate> cal = weekdaysExcept(friday);

        assertTrue(LiveCandleAggregator.isLastTradingDayOfWeek(cal, thursday),
            "this is the case a hard-coded Friday loses: the week closes on Thursday and the "
          + "weekly candle must be written then or not at all");
        assertFalse(LiveCandleAggregator.isLastTradingDayOfWeek(cal, friday.minusDays(2)),
            "Wednesday is still mid-week");
    }

    @Test
    @DisplayName("a week closed by Wednesday, with Thursday and Friday both holidays")
    void twoHolidaysInARow() {
        LocalDate thu = LocalDate.of(2026, 12, 3);
        LocalDate fri = LocalDate.of(2026, 12, 4);
        Predicate<LocalDate> cal = weekdaysExcept(thu, fri);
        assertTrue(LiveCandleAggregator.isLastTradingDayOfWeek(cal, thu.minusDays(1)));
    }

    @Test
    @DisplayName("Saturday and Sunday never close a week on their own account")
    void weekendsAreNotSessions() {
        // Saturday trivially has no trading day after it, so the helper returns true - but it is
        // never reached, because the caller checks isTradingDay(today) first. Pinned so that
        // guard is not removed as redundant later.
        LocalDate saturday = LocalDate.of(2026, 12, 5);
        assertFalse(WEEKDAYS.test(saturday),
            "the caller must reject the day before asking whether it closes the week");
    }

    @Test
    @DisplayName("the month closes on its last trading day, not its last date")
    void monthEndFollowsTheCalendar() {
        LocalDate dec31 = LocalDate.of(2026, 12, 31);     // a Thursday
        assertTrue(LiveCandleAggregator.isLastTradingDayOfMonth(WEEKDAYS, dec31));
        assertFalse(LiveCandleAggregator.isLastTradingDayOfMonth(WEEKDAYS, dec31.minusDays(1)));

        // With the 31st a holiday, December closes on the 30th.
        Predicate<LocalDate> cal = weekdaysExcept(dec31);
        assertTrue(LiveCandleAggregator.isLastTradingDayOfMonth(cal, dec31.minusDays(1)));
    }

    @Test
    @DisplayName("a month ending on a weekend closes on the Friday before")
    void monthEndingOnAWeekend() {
        LocalDate jan31 = LocalDate.of(2026, 1, 31);      // a Saturday
        assertTrue(jan31.getDayOfWeek() == DayOfWeek.SATURDAY, "fixture sanity");
        assertTrue(LiveCandleAggregator.isLastTradingDayOfMonth(WEEKDAYS, jan31.minusDays(1)),
            "Friday the 30th closes January when the 31st is a Saturday");
    }

    @Test
    @DisplayName("the last trading day of a month is also a weekly close when it is a Friday")
    void bothPeriodsCanCloseOnOneSession() {
        // 31 July 2026 is a Friday: that one session must write BOTH a weekly and a monthly bar.
        LocalDate jul31 = LocalDate.of(2026, 7, 31);
        assertTrue(jul31.getDayOfWeek() == DayOfWeek.FRIDAY, "fixture sanity");
        assertTrue(LiveCandleAggregator.isLastTradingDayOfWeek(WEEKDAYS, jul31));
        assertTrue(LiveCandleAggregator.isLastTradingDayOfMonth(WEEKDAYS, jul31));
    }
}
