package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * A user who has waited for the close may ask for today's session.
 *
 * <p>lastCompletedTradingDay() refuses today unless sync.eod.same_day_available is set, and that
 * guard exists for the AUTOMATIC paths: the gap scan treats a session it cannot see as missing,
 * so counting today made every startup queue a backfill that 400'd on ~1,200 symbols. Right for a
 * scan; wrong for someone pressing Fetch after 15:30.
 *
 * <p>On 2026-11-30 that produced the failure this rule exists to stop: a request for the 30th ran
 * to the 27th, stored nothing for the day asked for, and reported success.
 */
class SettledTradingDayTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private static MarketCalendarService calendarWithNoHolidays() {
        AppConfigService cfg = mock(AppConfigService.class);
        when(cfg.getString(eq("market.session.close"), anyString())).thenReturn("15:30");
        when(cfg.getString(eq("market.session.open"), anyString())).thenReturn("09:15");
        when(cfg.getBoolean(anyString(), anyBoolean())).thenReturn(false);
        return new MarketCalendarService(cfg, mock(MarketDataCache.class),
                                         mock(HolidayCalendarVersion.class));
    }

    private static ZonedDateTime at(String date, int h, int m) {
        return LocalDate.parse(date).atTime(h, m).atZone(IST);
    }

    @Test
    @DisplayName("after the close, today is fetchable")
    void todayCountsAfterClose() {
        // Tuesday 2026-12-01 at 16:00 - the session has settled.
        assertEquals(LocalDate.parse("2026-12-01"),
            calendarWithNoHolidays().lastSettledTradingDay(at("2026-12-01", 16, 0)),
            "a fetch run after 15:30 must be allowed to ask for today");
    }

    @Test
    @DisplayName("exactly at the close counts")
    void closeInstantCounts() {
        assertEquals(LocalDate.parse("2026-12-01"),
            calendarWithNoHolidays().lastSettledTradingDay(at("2026-12-01", 15, 30)));
    }

    @Test
    @DisplayName("before the close it falls back, because the candle does not exist yet")
    void beforeCloseFallsBack() {
        assertEquals(LocalDate.parse("2026-11-30"),
            calendarWithNoHolidays().lastSettledTradingDay(at("2026-12-01", 11, 0)));
    }

    @Test
    @DisplayName("a weekend falls back to Friday, not to Saturday")
    void weekendWalksBack() {
        // Sunday 2026-11-29 at 20:00 - not a trading day however late it is.
        assertEquals(LocalDate.parse("2026-11-27"),
            calendarWithNoHolidays().lastSettledTradingDay(at("2026-11-29", 20, 0)));
    }

    @Test
    @DisplayName("the 2026-11-30 case: after the close, the 30th itself")
    void theDayThatWasLost() {
        // Monday 2026-11-30 at 23:33, when the backfill ran and silently used 2026-11-27.
        assertEquals(LocalDate.parse("2026-11-30"),
            calendarWithNoHolidays().lastSettledTradingDay(at("2026-11-30", 23, 33)));
    }
}
