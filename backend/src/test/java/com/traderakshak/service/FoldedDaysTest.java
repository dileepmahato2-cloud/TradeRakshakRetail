package com.traderakshak.service;

import com.traderakshak.service.StockTrackerService.DayBar;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** A day rebuilt from hourly candles fills a hole in a stock's daily bars; it never stands beside the official bar. */
class FoldedDaysTest {

    private static DayBar bar(String date, double close) { return new DayBar(date, close, close, close, 100); }

    private static String closes(List<DayBar> bars) { return bars.stream().map(b -> b.date().substring(8) + "=" + (int) b.close()).toList().toString(); }

    @Test
    void theOfficialBarWinsAndOnlyHolesAreFilled() {
        List<DayBar> daily = List.of(bar("2026-12-08", 80), bar("2026-12-04", 40));
        List<DayBar> folded = List.of(bar("2026-12-08", 81), bar("2026-12-07", 71), bar("2026-12-09", 91), bar("2026-11-01", 1));
        assertEquals("[08=80, 07=71, 04=40]", closes(StockTrackerService.withFoldedDays(daily, folded, "2026-12-01", "2026-12-08")));
        assertEquals("[08=81, 07=71]", closes(StockTrackerService.withFoldedDays(null, folded, "2026-12-01", "2026-12-08")));
        assertEquals("[]", closes(StockTrackerService.withFoldedDays(null, folded, "2026-12-10", "2026-12-11")));
    }
}
