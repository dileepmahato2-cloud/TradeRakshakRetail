package com.traderakshak.service.strategybuilder;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SbMarketDataTest {

    private static final LocalDate DAY = LocalDate.of(2026, 11, 23);

    /** Closes and opens alike, one bar a day. */
    private static SbMarketData.Series series(double... prices) {
        var s = new SbMarketData.Series();
        for (int i = 0; i < prices.length; i++) { s.date.add(DAY.plusDays(i)); s.bar.add(new double[]{prices[i], prices[i], prices[i], prices[i], 1000}); }
        return s;
    }
    private static SbMarketData.Action action(int day, double factor) { return new SbMarketData.Action(DAY.plusDays(day), factor); }

    @Test
    void ratiosAreReadTheWayExchangesWriteThem() {
        assertEquals(5, SbMarketData.factor("Stock Split", "10:2"));
        assertEquals(5, SbMarketData.factor("SPLIT", "1:5"));
        assertEquals(2, SbMarketData.factor("Split", "2 for 1"));
        assertEquals(1.5, SbMarketData.factor("Bonus", "1:2"));
        assertEquals(2, SbMarketData.factor("BONUS", "1:1"));
        assertEquals(1, SbMarketData.factor("Dividend", "1:5"));
        assertEquals(1, SbMarketData.factor("Split", null));
        assertEquals(1, SbMarketData.factor("Split", "0:5"));
    }

    @Test
    void aRecordedSplitIsTakenOutOfTheEarlierPrices() {
        var s = series(1800, 1802, 901, 905);
        SbMarketData.adjust(s, List.of(action(2, 2)), true);
        assertNull(s.jump);
        assertEquals(900, s.bar.get(0)[3]);
        assertEquals(2000, s.bar.get(0)[4], "twice the shares at half the price");
        assertEquals(901, s.bar.get(2)[3]);
    }

    @Test
    void pricesTheBrokerAlreadyAdjustedAreNotDividedAgain() {
        var s = series(900, 901, 901, 905);
        SbMarketData.adjust(s, List.of(action(2, 2)), true);
        assertEquals(900, s.bar.get(0)[3]);
        assertNull(s.jump);
    }

    @Test
    void anExDateOnAHolidayCountsOnTheNextSession() {
        var s = series(1000, 1000, 200, 200);
        s.date.set(2, DAY.plusDays(4));
        s.date.set(3, DAY.plusDays(5));
        SbMarketData.adjust(s, List.of(action(3, 5)), true);
        assertEquals(200, s.bar.get(0)[3]);
    }

    @Test
    void aJumpWithNoReasonOnRecordIsMarkedNotGuessedAt() {
        var s = series(1800, 1802, 901, 905);
        SbMarketData.adjust(s, List.of(), true);
        assertEquals(DAY.plusDays(2), s.jump);
        assertEquals(1800, s.bar.get(0)[3]);
        var ordinary = series(100, 118, 97, 120);                       // large, but within what trading does
        SbMarketData.adjust(ordinary, List.of(), true);
        assertNull(ordinary.jump);
    }

    @Test
    void asTradedLeavesPricesAlone() {
        var s = series(1800, 1802, 901, 905);
        SbMarketData.adjust(s, List.of(action(2, 2)), false);
        assertEquals(1800, s.bar.get(0)[3]);
        assertNull(s.jump, "explained, so nothing to warn about");
    }

    @Test
    void rangesMatchThePage() {
        // Same answers as resolveRange in src/core/universe.ts.
        assertArrayEquals(new LocalDate[]{LocalDate.of(2025, 12, 5), LocalDate.of(2026, 12, 4)}, SbMarketData.range("1Y", "", "", LocalDate.of(2026, 12, 4)));
        assertArrayEquals(new LocalDate[]{LocalDate.of(2026, 3, 4), LocalDate.of(2026, 3, 31)}, SbMarketData.range("1M", "", "", LocalDate.of(2026, 3, 31)));
        assertArrayEquals(new LocalDate[]{LocalDate.of(2026, 1, 1), LocalDate.of(2026, 2, 1)}, SbMarketData.range("CUSTOM", "2026-01-01", "2026-02-01", LocalDate.of(2026, 3, 31)));
        assertThrows(SbException.class, () -> SbMarketData.range("CUSTOM", "", "", LocalDate.of(2026, 3, 31)));
    }

    @Test
    void theSnapshotNameFollowsThePrices() {
        var one = new java.util.TreeMap<>(java.util.Map.of("A", series(1, 2, 3)));
        String name = SbMarketData.snapshot("1D", DAY, DAY.plusDays(2), true, one);
        assertEquals(name, SbMarketData.snapshot("1D", DAY, DAY.plusDays(2), true, new java.util.TreeMap<>(java.util.Map.of("A", series(1, 2, 3)))));
        assertNotEquals(name, SbMarketData.snapshot("1D", DAY, DAY.plusDays(2), true, new java.util.TreeMap<>(java.util.Map.of("A", series(1, 2, 3.01)))));
    }
}
