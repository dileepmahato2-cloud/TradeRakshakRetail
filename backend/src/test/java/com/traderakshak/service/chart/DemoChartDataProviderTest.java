package com.traderakshak.service.chart;

import com.traderakshak.service.chart.ChartDataProvider.ChartBar;
import com.traderakshak.service.chart.ChartDataProvider.Page;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** The demo data provider: every timeframe agrees with the 1-minute bars, paging fits, the cut-off holds. */
class DemoChartDataProviderTest {

    final DemoChartDataProvider p = new DemoChartDataProvider();
    // Thursday 17 Dec 2026, 11:07 IST: a session in progress.
    final LocalDateTime now = LocalDateTime.of(2026, 12, 17, 11, 7);
    final LocalDateTime latest = now.plusDays(1);

    Page bars(String s, ChartTimeframe tf, LocalDateTime before, LocalDateTime until, int n) { return p.bars(s, tf, before, until, n); }

    @Test
    void twentySymbolsAndUnknownSymbol() {
        assertEquals(20, p.symbols().size());
        assertNull(bars("NOPE", ChartTimeframe.D1, latest, now, 10));
        assertTrue(p.demo());
        assertTrue(p.label().contains("Demo"));
    }

    @Test
    void moreThan5000DailyBarsAndValidPrices() {
        Page d = bars("RELIANCE", ChartTimeframe.D1, latest, now, 6000);
        assertTrue(d.bars().size() > 5000, "daily bars: " + d.bars().size());
        for (ChartBar b : d.bars()) {
            assertTrue(b.low() > 0);
            assertTrue(b.high() >= Math.max(b.open(), b.close()) - 1e-9, b.toString());
            assertTrue(b.low() <= Math.min(b.open(), b.close()) + 1e-9, b.toString());
            assertTrue(b.volume() >= 0);
            assertNotEquals(DayOfWeek.SATURDAY, b.start().getDayOfWeek());
            assertNotEquals(DayOfWeek.SUNDAY, b.start().getDayOfWeek());
        }
        for (int i = 1; i < d.bars().size(); i++) assertTrue(d.bars().get(i).start().isAfter(d.bars().get(i - 1).start()));
    }

    @Test
    void sameRequestSameAnswer() {
        Page a = bars("TCS", ChartTimeframe.M5, latest, now, 500);
        Page b = new DemoChartDataProvider().bars("TCS", ChartTimeframe.M5, latest, now, 500);
        assertEquals(a, b);
    }

    @Test
    void everyTimeframeAgreesWithTheMinutes() {
        LocalDate day = LocalDate.of(2026, 12, 15);
        LocalDateTime end = day.atTime(23, 0);
        List<ChartBar> m1 = bars("INFY", ChartTimeframe.M1, end, end, 375).bars();
        assertEquals(375, m1.size());
        assertEquals(day.atTime(9, 15), m1.get(0).start());
        assertEquals(day.atTime(15, 29), m1.get(374).start());
        ChartBar dayBar = bars("INFY", ChartTimeframe.D1, day.plusDays(1).atStartOfDay(), end, 1).bars().get(0);
        assertEquals(day.atStartOfDay(), dayBar.start());
        assertEquals(m1.get(0).open(), dayBar.open(), 1e-9);
        assertEquals(m1.get(374).close(), dayBar.close(), 1e-9);
        assertEquals(m1.stream().mapToDouble(ChartBar::high).max().orElseThrow(), dayBar.high(), 1e-9);
        assertEquals(m1.stream().mapToDouble(ChartBar::low).min().orElseThrow(), dayBar.low(), 1e-9);
        assertEquals(m1.stream().mapToLong(ChartBar::volume).sum(), dayBar.volume());

        for (ChartTimeframe tf : List.of(ChartTimeframe.M5, ChartTimeframe.M15, ChartTimeframe.H1)) {
            List<ChartBar> agg = bars("INFY", tf, end, end, 400).bars().stream().filter(b -> b.start().toLocalDate().equals(day)).toList();
            assertEquals((375 + tf.minutes - 1) / tf.minutes, agg.size(), tf.code);
            for (ChartBar b : agg) {
                List<ChartBar> in = m1.stream().filter(x -> !x.start().isBefore(b.start()) && x.start().isBefore(b.start().plusMinutes(tf.minutes))).toList();
                assertEquals(in.get(0).open(), b.open(), 1e-9);
                assertEquals(in.get(in.size() - 1).close(), b.close(), 1e-9);
                assertEquals(in.stream().mapToDouble(ChartBar::high).max().orElseThrow(), b.high(), 1e-9);
                assertEquals(in.stream().mapToLong(ChartBar::volume).sum(), b.volume());
            }
        }
        // 1H follows NSE: 09:15, 10:15 ... 14:15 and a last 15-minute bar at 15:15.
        List<ChartBar> h1 = bars("INFY", ChartTimeframe.H1, end, end, 7).bars();
        assertEquals(day.atTime(15, 15), h1.get(6).start());

        // A week is its days; a month is its days.
        LocalDate mon = LocalDate.of(2026, 12, 7);
        List<ChartBar> week = bars("INFY", ChartTimeframe.D1, mon.plusDays(7).atStartOfDay(), end, 5).bars();
        ChartBar w = bars("INFY", ChartTimeframe.W1, mon.plusDays(1).atStartOfDay(), end, 1).bars().get(0);
        assertEquals(mon.atStartOfDay(), w.start());
        assertEquals(week.get(0).open(), w.open(), 1e-9);
        assertEquals(week.get(4).close(), w.close(), 1e-9);
        assertEquals(week.stream().mapToDouble(ChartBar::high).max().orElseThrow(), w.high(), 1e-9);
        assertEquals(week.stream().mapToLong(ChartBar::volume).sum(), w.volume());
        ChartBar nov = bars("INFY", ChartTimeframe.MN1, LocalDate.of(2026, 11, 3).atStartOfDay(), end, 1).bars().get(0);
        assertEquals(LocalDate.of(2026, 11, 2).atStartOfDay(), nov.start());   // 1 Nov 2026 is a Sunday
    }

    @Test
    void pagesFitTogetherAndPastBarsNeverChange() {
        Page newest = bars("SBIN", ChartTimeframe.M15, latest, now, 300);
        Page older = bars("SBIN", ChartTimeframe.M15, newest.bars().get(0).start(), now, 300);
        assertTrue(older.hasMore());
        assertTrue(older.bars().get(older.bars().size() - 1).start().isBefore(newest.bars().get(0).start()));
        Page both = bars("SBIN", ChartTimeframe.M15, latest, now, 600);
        List<ChartBar> joined = new ArrayList<>(older.bars());
        joined.addAll(newest.bars());
        assertEquals(both.bars(), joined);
        // Later in the day, every bar already shown is the same; only new bars are added.
        Page later = bars("SBIN", ChartTimeframe.M15, latest, now.plusHours(3), 700);
        Map<LocalDateTime, ChartBar> byStart = new HashMap<>();
        later.bars().forEach(b -> byStart.put(b.start(), b));
        for (ChartBar b : both.bars().subList(0, both.bars().size() - 1)) assertEquals(b, byStart.get(b.start()));
    }

    @Test
    void nothingAfterTheCutOff() {
        LocalDateTime cut = LocalDate.of(2026, 11, 17).atTime(23, 59, 59);   // a 30-day lag on 17 Dec
        for (ChartTimeframe tf : ChartTimeframe.values()) {
            Page pg = bars("HDFCBANK", tf, latest, cut, 200);
            assertFalse(pg.bars().isEmpty(), tf.code);
            ChartBar last = pg.bars().get(pg.bars().size() - 1);
            assertFalse(last.start().toLocalDate().isAfter(LocalDate.of(2026, 11, 17)), tf.code + " " + last);
        }
    }

    @Test
    void barsInProgressAreFlagged() {
        // 11:07: the 11:00 5m bar has 2 closed minutes; today's daily bar is in progress.
        Page m5 = bars("ITC", ChartTimeframe.M5, latest, now, 10);
        ChartBar last = m5.bars().get(m5.bars().size() - 1);
        assertEquals(LocalDateTime.of(2026, 12, 17, 11, 5), last.start());
        assertTrue(m5.lastPartial());
        Page d = bars("ITC", ChartTimeframe.D1, latest, now, 3);
        assertEquals(LocalDate.of(2026, 12, 17).atStartOfDay(), d.bars().get(2).start());
        assertTrue(d.lastPartial());
        Page closed = bars("ITC", ChartTimeframe.D1, latest, LocalDateTime.of(2026, 12, 17, 15, 30), 3);
        assertFalse(closed.lastPartial());
        Page before = bars("ITC", ChartTimeframe.D1, latest, LocalDateTime.of(2026, 12, 17, 9, 10), 3);
        assertEquals(LocalDate.of(2026, 12, 16).atStartOfDay(), before.bars().get(2).start());
        assertFalse(before.lastPartial());
    }

    @Test
    void fast() {
        new DemoChartDataProvider().bars("WIPRO", ChartTimeframe.D1, latest, now, 10);   // warm the JIT a little
        long t0 = System.nanoTime();
        DemoChartDataProvider fresh = new DemoChartDataProvider();
        assertTrue(fresh.bars("MARUTI", ChartTimeframe.D1, latest, now, 6000).bars().size() > 5000);
        assertEquals(6000, fresh.bars("MARUTI", ChartTimeframe.M1, latest, now, 6000).bars().size());
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertTrue(ms < 3000, "took " + ms + " ms");
    }
}
