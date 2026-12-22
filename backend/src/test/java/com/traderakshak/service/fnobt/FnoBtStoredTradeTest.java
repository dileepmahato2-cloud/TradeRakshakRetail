package com.traderakshak.service.fnobt;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A study's grid can produce hundreds of thousands of trades, so they are written as they are
 * produced and read back one combination at a time. These tests pin the one place that could
 * silently differ from holding them in memory: turning a stored date or time back into a value.
 */
class FnoBtStoredTradeTest {

    @Test
    @DisplayName("a DATE column comes back as the same day")
    void aStoredDateReadsBackUnchanged() {
        // The driver hands back java.sql.Date for a DATE column; its text form is ISO.
        assertEquals(LocalDate.of(2025, 5, 11), FnoBtRunService.date(java.sql.Date.valueOf("2025-05-11")));
        assertEquals(LocalDate.of(2026, 12, 8), FnoBtRunService.date("2026-12-08"));
        assertEquals(LocalDate.of(2026, 12, 8), FnoBtRunService.date("2026-12-08 00:00:00"));
        assertNull(FnoBtRunService.date(null), "a position still open has no closing day");
        assertNull(FnoBtRunService.date("2026"), "a value too short to be a day is not guessed at");
    }

    @Test
    @DisplayName("a TIME column comes back as the same minute, with or without seconds")
    void aStoredTimeReadsBackUnchanged() {
        // A daily study stores no time; an hourly one stores the bar's own.
        assertEquals(LocalTime.of(9, 15),  FnoBtRunService.time(java.sql.Time.valueOf("09:15:00")));
        assertEquals(LocalTime.of(15, 15), FnoBtRunService.time("15:15:00"));
        assertEquals(LocalTime.of(9, 15),  FnoBtRunService.time("09:15"),
            "LocalTime prints a whole minute without seconds, and that must read back");
        assertNull(FnoBtRunService.time(null), "a daily trade carries no time");
    }

    @Test
    @DisplayName("a null count or amount reads as zero, not as a crash")
    void aNullNumberReadsAsZero() {
        assertEquals(0, FnoBtRunService.num(null).intValue());
        assertEquals(0.0, FnoBtRunService.num(null).doubleValue(), 0.0001);
        assertEquals(7, FnoBtRunService.num(7).intValue());
        assertEquals(-12.5, FnoBtRunService.num(-12.5).doubleValue(), 0.0001);
    }

    @Test
    @DisplayName("figures from stored trades equal figures from the trades in hand")
    void readingTradesBackGivesTheSameFigures() {
        LocalDate from = LocalDate.of(2025, 6, 2), to = LocalDate.of(2025, 10, 31);

        // A spread of outcomes: gains, losses, one still open at the end, one with no time.
        List<FnoBtEngine.Trade> held = new ArrayList<>();
        held.add(trade("ABB",       "2025-06-10", "09:15", "2025-06-11", "10:15",  1, 1,  4200.0, 284.40));
        held.add(trade("ABCAPITAL", "2025-07-01", "10:15", "2025-07-01", "14:15",  4, 0, -1850.0, 284.40));
        held.add(trade("ADANIENT",  "2025-08-04", null,    "2025-08-12", null,     8, 8,  9100.0, 328.80));
        held.add(trade("ADANIPOWER","2025-09-15", "11:15", "2025-09-16", "09:15",  2, 1, -3300.0, 284.40));
        held.add(trade("ADANIPORTS","2025-10-20", "09:15", "2025-10-31", "15:15", 50, 11,   660.0, 284.40));

        // The same trades as they come back from storage: dates and times as the driver gives them,
        // and only the columns the figures are computed from.
        List<FnoBtMetrics.Leg> restored = new ArrayList<>();
        for (FnoBtEngine.Trade t : held)
            restored.add(leg(
                java.sql.Date.valueOf(t.openDate().toString()),
                t.closeDate() == null ? null : java.sql.Date.valueOf(t.closeDate().toString()),
                t.closeTime() == null ? null : java.sql.Time.valueOf(
                    t.closeTime().getSecond() == 0 ? t.closeTime() + ":00" : t.closeTime().toString()),
                t.holdingBars(), t.holdingDays(), t.netPnl(), t.charges()));

        FnoBtMetrics.Summary a = FnoBtMetrics.of(held, from, to);
        FnoBtMetrics.Summary b = FnoBtMetrics.of(restored, from, to);

        assertEquals(a.totalTrades(),     b.totalTrades());
        assertEquals(a.winningTrades(),   b.winningTrades());
        assertEquals(a.losingTrades(),    b.losingTrades());
        assertEquals(a.winRatePct(),      b.winRatePct());
        assertEquals(a.netProfit(),       b.netProfit(),   0.0001);
        assertEquals(a.grossProfit(),     b.grossProfit(), 0.0001);
        assertEquals(a.grossLoss(),       b.grossLoss(),   0.0001);
        assertEquals(a.profitFactor(),    b.profitFactor());
        assertEquals(a.maxDrawdown(),     b.maxDrawdown(), 0.0001, "drawdown is built on closing order");
        assertEquals(a.avgHoldingBars(),  b.avgHoldingBars());
        assertEquals(a.avgHoldingDays(),  b.avgHoldingDays());
        assertEquals(a.maxConsecWins(),   b.maxConsecWins());
        assertEquals(a.maxConsecLosses(), b.maxConsecLosses());
        assertEquals(a.totalCharges(),    b.totalCharges(), 0.0001);
        assertEquals(a.inSampleNet(),     b.inSampleNet());
        assertEquals(a.inSampleTrades(),  b.inSampleTrades());
        assertEquals(a.outSampleNet(),    b.outSampleNet());
        assertEquals(a.outSampleTrades(), b.outSampleTrades());
    }

    @Test
    @DisplayName("a combination that produced nothing still summarises, as a zero row")
    void anEmptyCombinationStillHasFigures() {
        FnoBtMetrics.Summary m = FnoBtMetrics.of(List.of(),
            LocalDate.of(2025, 6, 2), LocalDate.of(2025, 10, 31));
        assertEquals(0, m.totalTrades());
        assertEquals(0.0, m.netProfit(), 0.0001);
        assertNull(m.winRatePct(), "no trades means no win rate, not nought per cent");
        assertNull(m.profitFactor());
    }

    // ───────────────────────────────────────────────────────────────── helpers

    private static FnoBtEngine.Trade trade(String sym, String od, String ot, String cd, String ct,
                                           int bars, int days, double net, double charges) {
        return new FnoBtEngine.Trade(sym, LocalDate.parse(od),
            LocalDate.parse(od), ot == null ? null : LocalTime.parse(ot), 100.0, 75.0, 72.0,
            cd == null ? null : LocalDate.parse(cd), ct == null ? null : LocalTime.parse(ct),
            98.0, 25.0, 28.0, "INDICATOR", bars, days, 500,
            net + charges, charges, net, net >= 0 ? "WIN" : "LOSS");
    }

    private static FnoBtMetrics.Leg leg(Object od, Object cd, Object ct,
                                        int bars, int days, double net, double charges) {
        LocalDate openDate = FnoBtRunService.date(od), closeDate = FnoBtRunService.date(cd);
        LocalTime closeTime = FnoBtRunService.time(ct);
        return new FnoBtMetrics.Leg() {
            public LocalDate openDate()  { return openDate; }
            public LocalDate closeDate() { return closeDate; }
            public LocalTime closeTime() { return closeTime; }
            public int holdingBars()     { return bars; }
            public int holdingDays()     { return days; }
            public double netPnl()       { return net; }
            public double charges()      { return charges; }
        };
    }
}
