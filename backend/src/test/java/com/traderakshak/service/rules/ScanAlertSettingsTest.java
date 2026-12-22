package com.traderakshak.service.rules;

import com.traderakshak.util.DateUtil;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The alert settings the simplified Strategy Builder added: active until and market hours only. */
class ScanAlertSettingsTest {

    private static ScanAlertService.Alert alert(String tf, String schedule, LocalTime runAt, LocalDateTime lastRun, LocalDate until, boolean marketHours) {
        return new ScanAlertService.Alert(1, 2, 3, tf, false, true, true, "NIFTY50", List.of(), schedule, runAt, 20,
            lastRun == null ? null : lastRun.atZone(DateUtil.IST).toInstant(), null, null, "NEW", until, false, marketHours);
    }

    private static LocalDateTime fri(int h, int m) { return LocalDateTime.of(2026, 12, 18, h, m); }

    @Test
    void activeUntilRunsThroughThatDayAndStopsAfter() {
        LocalDate until = LocalDate.of(2026, 12, 18);
        assertThat(ScanAlertService.due(alert("1h", "CANDLE", null, null, until, false), fri(10, 16))).isTrue();
        assertThat(ScanAlertService.due(alert("1h", "CANDLE", null, null, until, false), LocalDateTime.of(2026, 12, 21, 10, 16))).isFalse();
        assertThat(ScanAlertService.expired(alert("1h", "CANDLE", null, null, until, false), until)).isFalse();
        assertThat(ScanAlertService.expired(alert("1h", "CANDLE", null, null, until, false), until.plusDays(1))).isTrue();
        assertThat(ScanAlertService.expired(alert("1h", "CANDLE", null, null, null, false), until.plusYears(5))).isFalse();
    }

    @Test
    void marketHoursOnlyKeepsADailyCheckInsideTheSession() {
        // A once-a-day check at 12:00: runs at 12:00 with or without the switch.
        assertThat(ScanAlertService.due(alert("1D", "DAILY", LocalTime.NOON, null, null, true), fri(12, 0))).isTrue();
        // The same alert asked at 16:00 (it missed noon): without the switch it catches up, with it it waits.
        assertThat(ScanAlertService.due(alert("1D", "DAILY", LocalTime.NOON, null, null, false), fri(16, 0))).isTrue();
        assertThat(ScanAlertService.due(alert("1D", "DAILY", LocalTime.NOON, null, null, true), fri(16, 0))).isFalse();
    }

    @Test
    void marketHoursOnlyStillAllowsTheCheckOfThe1530Close() {
        assertThat(ScanAlertService.due(alert("1h", "CANDLE", null, fri(15, 15), null, true), LocalDateTime.of(2026, 12, 18, 15, 30, 20))).isTrue();
    }

    @Test
    void anAlertThatCouldNeverRunInMarketHoursIsRefused() {
        assertThat(ScanAlertService.neverRunsInMarketHours(false, "CANDLE", null, "1D")).isNull();
        assertThat(ScanAlertService.neverRunsInMarketHours(true, "CANDLE", null, "1D")).contains("daily candles");
        assertThat(ScanAlertService.neverRunsInMarketHours(true, "CANDLE", null, "15m")).isNull();
        assertThat(ScanAlertService.neverRunsInMarketHours(true, "DAILY", LocalTime.of(16, 0), "1D")).contains("between 09:15 and 15:30");
        assertThat(ScanAlertService.neverRunsInMarketHours(true, "DAILY", LocalTime.of(11, 0), "1D")).isNull();
    }
}
