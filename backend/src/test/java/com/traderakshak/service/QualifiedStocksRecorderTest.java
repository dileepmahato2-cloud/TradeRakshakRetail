package com.traderakshak.service;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class QualifiedStocksRecorderTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 14);

    private static Map<String, Object> live(int scanned, int quotes) {
        return new HashMap<>(Map.of("qualification_date", DAY.toString(), "scanned", scanned, "live_session", true, "live_quotes", quotes));
    }

    @Test
    void runsFromThreeFifteenAndKeepsTryingIntoTheEvening() {
        assertFalse(QualifiedStocksRecorder.due(LocalTime.of(15, 14, 59)));
        assertTrue(QualifiedStocksRecorder.due(LocalTime.of(15, 15, 25)));
        assertTrue(QualifiedStocksRecorder.due(LocalTime.of(15, 44, 25)));
        assertTrue(QualifiedStocksRecorder.due(LocalTime.of(15, 45, 25)));
        assertFalse(QualifiedStocksRecorder.due(LocalTime.of(15, 46, 25)));
        assertFalse(QualifiedStocksRecorder.due(LocalTime.of(20, 0)));
    }

    @Test
    void aBrokenPriceFeedIsAFailedScanNotAnEmptyDay() {
        LocalDateTime now = DAY.atTime(15, 15, 25), fresh = DAY.atTime(15, 15);
        assertNull(QualifiedStocksRecorder.unusable(live(1300, 1280), DAY, fresh, now));
        assertNotNull(QualifiedStocksRecorder.unusable(live(1300, 0), DAY, fresh, now));
        assertNotNull(QualifiedStocksRecorder.unusable(live(1300, 400), DAY, fresh, now));
        assertNotNull(QualifiedStocksRecorder.unusable(live(1300, 1280), DAY, DAY.atTime(10, 2), now), "the feed stopped at 10:02");
        assertNotNull(QualifiedStocksRecorder.unusable(live(1300, 1280), DAY, null, now));
        assertNotNull(QualifiedStocksRecorder.unusable(live(0, 0), DAY, fresh, now));
        Map<String, Object> gap = new java.util.HashMap<>(live(1300, 1280));
        gap.put("missing_day", "2026-12-11");
        assertTrue(QualifiedStocksRecorder.unusable(gap, DAY, fresh, now).contains("2026-12-11"), "the day before is not stored");
        Map<String, Object> yesterday = live(1300, 1280);
        yesterday.put("qualification_date", DAY.minusDays(3).toString());
        assertNotNull(QualifiedStocksRecorder.unusable(yesterday, DAY, fresh, now));
        // Between the 15:30 close and the stored daily candle, the last quotes are the closing prices.
        assertNull(QualifiedStocksRecorder.unusable(live(1300, 1280), DAY, DAY.atTime(15, 29), DAY.atTime(15, 41)));
        Map<String, Object> closed = new HashMap<>(Map.of("qualification_date", DAY.toString(), "scanned", 1300, "live_session", false));
        assertNull(QualifiedStocksRecorder.unusable(closed, DAY, null, DAY.atTime(16, 5)));
    }

    @Test
    void lateMeansJudgedAfterTheClose() {
        assertFalse(QualifiedStocksRecorder.isLate(DAY.atTime(15, 15, 40), DAY));
        assertTrue(QualifiedStocksRecorder.isLate(DAY.atTime(16, 0), DAY));
        assertTrue(QualifiedStocksRecorder.isLate(DAY.plusDays(1).atTime(9, 5), DAY));
        assertEquals(2.5, QualifiedStocksRecorder.change(102.5, 100.0));
        assertNull(QualifiedStocksRecorder.change(102.5, null));
    }
}
