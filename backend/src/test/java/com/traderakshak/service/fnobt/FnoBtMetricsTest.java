package com.traderakshak.service.fnobt;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The figures a reader ranks by, including the two that are deliberately absent rather than large. */
class FnoBtMetricsTest {

    private static FnoBtEngine.Trade trade(String openDate, String closeDate, double net) {
        return new FnoBtEngine.Trade("TEST", LocalDate.parse(openDate),
            LocalDate.parse(openDate), null, 100, 70, 70,
            LocalDate.parse(closeDate), null, 100, 30, 30,
            "INDICATOR", 1, 1, 100, net, 0, net,
            net > 0 ? "WIN" : net < 0 ? "LOSS" : "FLAT");
    }

    @Test
    void profitFactorIsAbsentNotInfiniteWhenNothingLost() {
        var m = FnoBtMetrics.of(List.of(trade("2026-01-01", "2026-01-02", 500)),
            LocalDate.parse("2026-01-01"), LocalDate.parse("2026-01-31"));
        assertNull(m.profitFactor(),
            "no losing trade means the ratio has no value; a huge number would invite ranking by it");
        assertEquals(100.0, m.winRatePct(), 0.001);
    }

    @Test
    void drawdownFollowsClosingOrderNotInputOrder() {
        // Given out of order on purpose: the 300 gain closed FIRST, so the peak is 300 and the
        // trough after the 500 loss is -200 - a drawdown of 500.
        var m = FnoBtMetrics.of(List.of(
            trade("2026-01-05", "2026-01-20", -500),
            trade("2026-01-01", "2026-01-02", 300)),
            LocalDate.parse("2026-01-01"), LocalDate.parse("2026-01-31"));
        assertEquals(500.0, m.maxDrawdown(), 0.001);
        assertEquals(-200.0, m.netProfit(), 0.001);
    }

    @Test
    void streaksAreTheLongestRunsNotTheTotals() {
        var m = FnoBtMetrics.of(List.of(
            trade("2026-01-01", "2026-01-01", 10), trade("2026-01-02", "2026-01-02", 10),
            trade("2026-01-03", "2026-01-03", -5), trade("2026-01-04", "2026-01-04", 10),
            trade("2026-01-05", "2026-01-05", -5), trade("2026-01-06", "2026-01-06", -5),
            trade("2026-01-07", "2026-01-07", -5)),
            LocalDate.parse("2026-01-01"), LocalDate.parse("2026-01-31"));
        assertEquals(3, m.winningTrades());
        assertEquals(4, m.losingTrades());
        assertEquals(2, m.maxConsecWins());
        assertEquals(3, m.maxConsecLosses());
    }

    @Test
    void theRangeIsSplitByCalendarSoClusteredTradesDoNotMoveIt() {
        var m = FnoBtMetrics.of(List.of(
            trade("2026-01-02", "2026-01-03", 100),
            trade("2026-01-03", "2026-01-04", 100),
            trade("2026-01-28", "2026-01-29", -50)),
            LocalDate.parse("2026-01-01"), LocalDate.parse("2026-01-31"));
        assertEquals(2, m.inSampleTrades(), "two trades fall in the first half of January");
        assertEquals(1, m.outSampleTrades());
        assertEquals(200.0, m.inSampleNet(), 0.001);
        assertEquals(-50.0, m.outSampleNet(), 0.001);
    }

    @Test
    void anEmptyResultIsZeroesAndNulls() {
        var m = FnoBtMetrics.of(List.of(), LocalDate.parse("2026-01-01"), LocalDate.parse("2026-01-31"));
        assertEquals(0, m.totalTrades());
        assertNull(m.winRatePct(), "a win rate over no trades is not 0%, it is nothing");
        assertNull(m.profitFactor());
    }
}
