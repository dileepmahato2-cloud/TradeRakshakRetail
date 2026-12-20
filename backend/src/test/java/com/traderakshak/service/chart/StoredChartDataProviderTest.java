package com.traderakshak.service.chart;

import com.traderakshak.service.chart.ChartDataProvider.ChartBar;
import com.traderakshak.service.chart.ChartDataProvider.ChartSymbol;
import com.traderakshak.service.chart.StoredChartDataProvider.Bar;
import com.traderakshak.service.chart.StoredChartDataProvider.Day;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** The pure parts of the stored-price chart source, the search order and the watchlist quote. */
class StoredChartDataProviderTest {

    static Day day(String d, double o, double h, double l, double c, long v) {
        return new Day(LocalDate.parse(d), o, h, l, c, v, true);
    }

    @Test
    void weeksGroupFromMondayAndTheOpenWeekIsInProgress() {
        List<Day> days = List.of(
            day("2026-12-07", 100, 110, 95, 105, 10), day("2026-12-08", 105, 120, 100, 118, 20),
            day("2026-12-14", 118, 119, 90, 92, 30), day("2026-12-15", 92, 99, 91, 97, 40));
        List<ChartBar> all = new ArrayList<>();
        List<Boolean> partial = new ArrayList<>();
        StoredChartDataProvider.group(ChartTimeframe.W1, days, LocalDateTime.parse("2026-12-16T10:00"), all, partial);
        assertEquals(2, all.size());
        assertEquals(new ChartBar(LocalDate.parse("2026-12-07").atStartOfDay(), 100, 120, 95, 118, 30), all.get(0));
        assertEquals(new ChartBar(LocalDate.parse("2026-12-14").atStartOfDay(), 118, 119, 90, 97, 70), all.get(1));
        assertEquals(List.of(false, true), partial);
    }

    @Test
    void minutesGroupFrom0915AndTheBarStillRunningIsInProgress() {
        LocalDate d = LocalDate.parse("2026-12-15");
        List<Bar> mins = new ArrayList<>();
        for (int i = 0; i < 7; i++) mins.add(new Bar(d.atTime(9, 15).plusMinutes(i), 100 + i, 101 + i, 99 + i, 100.5 + i, 10));
        List<ChartBar> all = new ArrayList<>();
        List<Boolean> partial = new ArrayList<>();
        StoredChartDataProvider.intraday(mins, 5, d.atTime(9, 22), all, partial);
        assertEquals(2, all.size());
        assertEquals(new ChartBar(d.atTime(9, 15), 100, 105, 99, 104.5, 50), all.get(0));
        assertEquals(d.atTime(9, 20), all.get(1).start());
        assertEquals(List.of(false, true), partial);
    }

    @Test
    void pagesAreTheLastBarsBeforeTheGivenTime() {
        List<ChartBar> all = new ArrayList<>();
        List<Boolean> partial = new ArrayList<>();
        for (int i = 1; i <= 5; i++) { all.add(new ChartBar(LocalDate.of(2026, 12, i).atStartOfDay(), 1, 1, 1, i, 1)); partial.add(i == 5); }
        ChartDataProvider.Page p = StoredChartDataProvider.page(all, partial, LocalDate.of(2026, 12, 4).atStartOfDay(), 2);
        assertEquals(List.of(2.0, 3.0), p.bars().stream().map(ChartBar::close).toList());
        assertTrue(p.hasMore());
        assertFalse(p.lastPartial());
        assertTrue(StoredChartDataProvider.page(all, partial, LocalDate.of(2026, 12, 9).atStartOfDay(), 10).lastPartial());
    }

    @Test
    void searchPutsTheExactSymbolFirstThenPrefixThenNameWords() {
        List<ChartSymbol> all = List.of(
            new ChartSymbol("ATATA", "A Tata Holding", "NSE"), new ChartSymbol("TATAMOTORS", "Tata Motors", "NSE"),
            new ChartSymbol("TATA", "Tata Ltd", "NSE"), new ChartSymbol("EICHERMOT", "Eicher Motors", "NSE"),
            new ChartSymbol("PIDILITIND", "Pidilite Industries", "NSE"));
        assertEquals(List.of("TATA", "TATAMOTORS", "ATATA"), ChartService.rank(all, "tata", 10).stream().map(ChartSymbol::symbol).toList());
        assertEquals(List.of("TATAMOTORS", "EICHERMOT"), ChartService.rank(all, "Motors", 10).stream().map(ChartSymbol::symbol).toList());
        assertEquals(List.of("TATAMOTORS"), ChartService.rank(all, "tata mo", 10).stream().map(ChartSymbol::symbol).toList());
        assertEquals(List.of("PIDILITIND"), ChartService.rank(all, "pidilite", 10).stream().map(ChartSymbol::symbol).toList());
        assertEquals(2, ChartService.rank(all, "", 2).size());
    }

    @Test
    void quoteComparesWithThePreviousCloseAndInventsNothing() {
        LocalDateTime until = LocalDateTime.parse("2026-12-16T11:00");
        ChartBar prev = new ChartBar(LocalDate.parse("2026-12-15").atStartOfDay(), 1, 1, 1, 200, 5);
        ChartBar last = new ChartBar(LocalDate.parse("2026-12-16").atStartOfDay(), 1, 1, 1, 190, 7);
        Map<String, Object> q = ChartService.quote(List.of(prev, last), until);
        assertEquals(190.0, q.get("last"));
        assertEquals(-10.0, q.get("change"));
        assertEquals(-5.0, q.get("change_pct"));
        assertEquals(7L, q.get("volume"));
        assertEquals(true, q.get("in_progress"));
        assertEquals("OK", q.get("quote_status"));

        Map<String, Object> one = ChartService.quote(List.of(prev), until);
        assertNull(one.get("change"));
        assertEquals("NO_PREVIOUS", one.get("quote_status"));
        assertEquals(false, one.get("in_progress"));

        Map<String, Object> none = ChartService.quote(List.of(), until);
        assertNull(none.get("last"));
        assertEquals("NO_DATA", none.get("quote_status"));
    }
}
