package com.traderakshak.service;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** Task 5 (R7, BF-8): the default fetch dates are the last completed trading day in IST. */
class LastCompletedTradingDayTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private static MarketCalendarService calendar(LocalDate... holidays) {
        MarketDataCache cache = mock(MarketDataCache.class);
        when(cache.get(anyString())).thenReturn(Set.of(holidays));
        return new MarketCalendarService(mock(AppConfigService.class), cache, null);
    }

    @Test
    void duringMarketHoursOn22DecItIs21Dec() {
        // The spec's acceptance case: 22 Dec 2026 (Tuesday) at 14:22 IST.
        assertEquals(LocalDate.of(2026, 12, 21), calendar().lastCompletedTradingDay(ZonedDateTime.of(2026, 12, 22, 14, 22, 0, 0, IST)));
    }

    @Test
    void readsTheTimeInIstNotUtc() {
        // 21 Dec 20:00 UTC is 22 Dec 01:30 IST: the day before 22 Dec is still 21 Dec, not 18 Dec.
        assertEquals(LocalDate.of(2026, 12, 21),
            calendar().lastCompletedTradingDay(ZonedDateTime.of(2026, 12, 21, 20, 0, 0, 0, ZoneId.of("UTC"))));
    }

    @Test
    void skipsTheWeekend() {
        // Monday 21 Dec morning: the last completed session is Friday 18 Dec.
        assertEquals(LocalDate.of(2026, 12, 18), calendar().lastCompletedTradingDay(ZonedDateTime.of(2026, 12, 21, 10, 0, 0, 0, IST)));
    }

    @Test
    void skipsAnNseHoliday() {
        // Friday 25 Dec 2026 is a holiday: on Monday 28 Dec the last session is Thursday 24 Dec.
        assertEquals(LocalDate.of(2026, 12, 24),
            calendar(LocalDate.of(2026, 12, 25)).lastCompletedTradingDay(ZonedDateTime.of(2026, 12, 28, 11, 0, 0, 0, IST)));
    }
}
