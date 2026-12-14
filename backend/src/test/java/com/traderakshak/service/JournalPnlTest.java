package com.traderakshak.service;

import com.traderakshak.service.JournalPnl.CurveTrade;
import com.traderakshak.service.JournalPnl.Side;
import com.traderakshak.service.JournalPnl.Snapshot;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** The one P&L formula: equity, futures, options, short trades, expiry, and the curve's filters. */
class JournalPnlTest {

    private static final LocalDate D1 = LocalDate.of(2026, 12, 1);
    private static final LocalDate D2 = LocalDate.of(2026, 12, 2);
    private static final LocalDate D3 = LocalDate.of(2026, 12, 3);

    // ── P&L ─────────────────────────────────────────────────────────────────

    @Test
    void equityLong() {
        // (110 - 100) x 10 - 5
        assertEquals(95.0, JournalPnl.pnl(Side.LONG, 100, 110, 10, 5));
        assertEquals(-105.0, JournalPnl.pnl(Side.LONG, 100, 90, 10, 5));
    }

    @Test
    void futuresUseLotsTimesLotSize() {
        int qty = JournalPnl.quantity(2, 75);
        assertEquals(150, qty);
        // (24100 - 24000) x 150 - 120
        assertEquals(14880.0, JournalPnl.pnl(Side.LONG, 24000, 24100, qty, 120));
    }

    @Test
    void optionsArePremiumTimesQuantity() {
        int qty = JournalPnl.quantity(1, 75);
        // Bought at 120 premium, sold at 150: (150 - 120) x 75 - 40
        assertEquals(2210.0, JournalPnl.pnl(Side.LONG, 120, 150, qty, 40));
    }

    @Test
    void shortTradesGainWhenThePriceFalls() {
        assertEquals(990.0, JournalPnl.pnl(Side.SHORT, 200, 180, 50, 10));     // equity short
        assertEquals(-7550.0, JournalPnl.pnl(Side.SHORT, 24000, 24100, 75, 50)); // futures short, market rose
        // Option sold at 150, bought back at 30, one lot of 75.
        assertEquals(8980.0, JournalPnl.pnl(Side.SHORT, 150, 30, 75, 20));
        assertEquals(1000.0, JournalPnl.gross(Side.SHORT, 200, 180, 50));
    }

    @Test
    void sideParsing() {
        assertEquals(Side.SHORT, Side.of("SHORT"));
        assertEquals(Side.SHORT, Side.of("sell"));
        assertEquals(Side.LONG, Side.of("BUY"));
        assertEquals(Side.LONG, Side.of(null));
    }

    // ── Expiry ──────────────────────────────────────────────────────────────

    @Test
    void expiresAfterTheCloseOnExpiryDay() {
        LocalDate exp = D2;
        assertFalse(JournalPnl.expired(exp, D2, LocalTime.of(15, 29)));
        assertTrue(JournalPnl.expired(exp, D2, LocalTime.of(15, 30)));
        assertTrue(JournalPnl.expired(exp, D3, LocalTime.of(9, 0)));
        assertFalse(JournalPnl.expired(exp, D1, LocalTime.of(16, 0)));
        assertFalse(JournalPnl.expired(null, D3, LocalTime.NOON));   // equity never expires
    }

    @Test
    void optionsSettleAtIntrinsicValueAndOutOfTheMoneyAtZero() {
        assertEquals(150.0, JournalPnl.settlement("CE", 24000.0, 24150.0, null));
        assertEquals(0.0, JournalPnl.settlement("CE", 24000.0, 23900.0, null));
        assertEquals(100.0, JournalPnl.settlement("PE", 24000.0, 23900.0, null));
        assertEquals(0.0, JournalPnl.settlement("PE", 24000.0, 24150.0, null));
        assertNull(JournalPnl.settlement("CE", 24000.0, null, null));        // no close: unsettled, not guessed
    }

    @Test
    void futuresSettleAtTheirOwnCloseElseTheUnderlyings() {
        assertEquals(24110.0, JournalPnl.settlement("FUT", null, 24100.0, 24110.0));
        assertEquals(24100.0, JournalPnl.settlement("FUT", null, 24100.0, null));
        assertNull(JournalPnl.settlement("FUT", null, null, null));
    }

    @Test
    void expiredOptionPnlIsTheWholePremiumWhenOutOfTheMoney() {
        double settle = JournalPnl.settlement("CE", 24000.0, 23900.0, null);
        assertEquals(-9040.0, JournalPnl.pnl(Side.LONG, 120, settle, 75, 40));    // bought: premium lost
        assertEquals(8960.0, JournalPnl.pnl(Side.SHORT, 120, settle, 75, 40));    // sold: premium kept
    }

    @Test
    void labels() {
        assertEquals("NIFTY 26DEC 24000 CE", JournalPnl.label("nifty", "CE", LocalDate.of(2026, 12, 26), 24000.0));
        assertEquals("BANKNIFTY 26DEC FUT", JournalPnl.label("BANKNIFTY", "FUT", LocalDate.of(2026, 12, 26), null));
        assertEquals("RELIANCE", JournalPnl.label("RELIANCE", "EQ", null, null));
        assertEquals("NIFTY 02JAN 24050.5 PE", JournalPnl.label("NIFTY", "PE", LocalDate.of(2027, 1, 2), 24050.5));
    }

    // ── A day's value: the history and the live point use this one function ──

    private static CurveTrade trade(long id, String type, String seg, Side side, LocalDate in, LocalDate out,
                                    double entry, Double exit, int qty, double charges, String key, LocalDate expiry) {
        return new CurveTrade(id, type, seg, side, in, out, entry, exit, qty, charges, true, key, expiry, "DELIVERY");
    }

    @Test
    void dayValueSplitsRealisedAndOpenByAccountAndSegment() {
        List<CurveTrade> trades = List.of(
            trade(1, "MANUAL", "EQUITY", Side.LONG, D1, D2, 100, 110.0, 10, 5, "ABC", null),        // +95 on D2
            trade(2, "MANUAL", "FUTURES", Side.SHORT, D1, null, 24000, null, 75, 50, "FNO:F", D3),  // open
            trade(3, "PAPER", "EQUITY", Side.LONG, D2, null, 50, null, 20, 0, "XYZ", null));        // open from D2
        Map<String, Map<LocalDate, Double>> px = Map.of(
            "ABC", Map.of(D1, 105.0),
            "FNO:F", Map.of(D1, 23950.0, D2, 23900.0),
            "XYZ", Map.of(D2, 55.0));
        JournalPnl.PriceLookup prices = (k, d) -> px.getOrDefault(k, Map.of()).get(d);

        var d1 = JournalPnl.dayValue(trades, D1, prices, null);
        assertEquals(45.0, d1.get("MANUAL|EQUITY").openPl());               // (105-100) x 10 - 5
        assertEquals(0.0, d1.get("MANUAL|EQUITY").realised());
        assertEquals(3700.0, d1.get("MANUAL|FUTURES").openPl());            // (24000-23950) x 75 - 50
        assertNull(d1.get("PAPER|EQUITY"));                                 // not entered yet

        var d2 = JournalPnl.dayValue(trades, D2, prices, null);
        assertEquals(95.0, d2.get("MANUAL|EQUITY").realised());             // realised once, on exit day
        assertEquals(0.0, d2.get("MANUAL|EQUITY").openPl());
        assertEquals(95.0, d2.get("MANUAL|EQUITY").total());
        assertEquals(7450.0, d2.get("MANUAL|FUTURES").openPl());
        assertEquals(100.0, d2.get("PAPER|EQUITY").openPl());
        assertEquals(1, d2.get("PAPER|EQUITY").openTrades());

        // D3: the future has no price - a gap, never a guess.
        var d3 = JournalPnl.dayValue(trades, D3, prices, null);
        assertNull(d3.get("MANUAL|FUTURES").openPl());
        assertNull(d3.get("MANUAL|FUTURES").total());
        assertEquals(1, d3.get("MANUAL|FUTURES").unpriced());
        assertEquals(95.0, d3.get("MANUAL|EQUITY").total());                 // realised P&L stays counted, not doubled
    }

    @Test
    void anExpiredUnsettledContractIsCountedAsUnpricedNotValued() {
        var t = trade(9, "MANUAL", "OPTIONS", Side.LONG, D1, null, 100, null, 75, 0, "FNO:O", D1);
        var v = JournalPnl.dayValue(List.of(t), D2, (k, d) -> 999.0, null);
        assertEquals(0, v.get("MANUAL|OPTIONS").openTrades());
        assertEquals(1, v.get("MANUAL|OPTIONS").unpriced());
        assertEquals(0.0, v.get("MANUAL|OPTIONS").openPl());
    }

    @Test
    void openPnlSubtractsTheEstimatedExitChargeUnlessChargesWereTyped() {
        var calc = new CurveTrade(1, "MANUAL", "EQUITY", Side.LONG, D1, null, 100, null, 10, 5, false, "A", null, "DELIVERY");
        var typed = new CurveTrade(2, "MANUAL", "EQUITY", Side.LONG, D1, null, 100, null, 10, 5, true, "A", null, "DELIVERY");
        JournalPnl.ExitCharge exit = (t, p) -> 3;
        assertEquals(92.0, JournalPnl.openPnl(calc, 110, exit));
        assertEquals(95.0, JournalPnl.openPnl(typed, 110, exit));
    }

    // ── getEquityCurve's filters ────────────────────────────────────────────

    private static List<Snapshot> book() {
        List<Snapshot> s = new ArrayList<>();
        LocalDate a = LocalDate.of(2026, 9, 1), b = LocalDate.of(2026, 11, 20), c = LocalDate.of(2026, 12, 1);
        for (LocalDate d : List.of(a, b, c)) {
            int k = d.equals(a) ? 1 : d.equals(b) ? 2 : 3;
            s.add(new Snapshot(d, "MANUAL", "EQUITY", 100 * k, 10.0 * k, 110.0 * k, 1, 0, "REBUILT"));
            s.add(new Snapshot(d, "MANUAL", "FUTURES", 1000 * k, -50.0, 1000 * k - 50.0, 1, 0, "REBUILT"));
            s.add(new Snapshot(d, "PAPER", "EQUITY", 7, 3.0, 10.0, 2, 0, "REBUILT"));
        }
        return s;
    }

    @Test
    void curveFiltersByType() {
        var manual = JournalPnl.curve(book(), Set.of("MANUAL"), JournalPnl.SEGMENTS, "TOTAL", "ALL");
        assertEquals(3, manual.size());
        assertEquals(110.0 * 3 + 2950.0, manual.get(2).value());
        var paper = JournalPnl.curve(book(), Set.of("PAPER"), JournalPnl.SEGMENTS, "TOTAL", "ALL");
        assertEquals(10.0, paper.get(2).value());
        var both = JournalPnl.curve(book(), Set.of("MANUAL", "PAPER"), JournalPnl.SEGMENTS, "TOTAL", "ALL");
        assertEquals(330.0 + 2950.0 + 10.0, both.get(2).value());
    }

    @Test
    void curveFiltersBySegmentAndSplitsPerSegment() {
        var eq = JournalPnl.curve(book(), Set.of("MANUAL", "PAPER"), List.of("EQUITY"), "TOTAL", "ALL");
        assertEquals(340.0, eq.get(2).value());
        assertEquals(Set.of("EQUITY", "PAPER"), eq.get(2).bySegment().keySet());
        var all = JournalPnl.curve(book(), Set.of("MANUAL", "PAPER"), JournalPnl.SEGMENTS, "TOTAL", "ALL");
        assertEquals(330.0, all.get(2).bySegment().get("EQUITY"), "real money only; paper is its own category");
        assertEquals(10.0, all.get(2).bySegment().get("PAPER"));
        assertEquals(2950.0, all.get(2).bySegment().get("FUTURES"));
        assertNull(JournalPnl.curve(book(), Set.of("MANUAL"), List.of("OPTIONS"), "TOTAL", "ALL").stream().findFirst().orElse(null));
    }

    @Test
    void curveMetrics() {
        var open = JournalPnl.curve(book(), Set.of("MANUAL"), JournalPnl.SEGMENTS, "OPEN", "ALL");
        assertEquals(30.0 - 50.0, open.get(2).value());
        var realised = JournalPnl.curve(book(), Set.of("MANUAL"), JournalPnl.SEGMENTS, "REALISED", "ALL");
        assertEquals(300.0 + 3000.0, realised.get(2).value());
        assertEquals(2, open.get(2).openTrades());
    }

    @Test
    void curveRangeCountsBackFromTheLatestDay() {
        assertEquals(2, JournalPnl.curve(book(), Set.of("MANUAL"), JournalPnl.SEGMENTS, "TOTAL", "1M").size());
        assertEquals(3, JournalPnl.curve(book(), Set.of("MANUAL"), JournalPnl.SEGMENTS, "TOTAL", "6M").size());
        assertEquals(LocalDate.of(2026, 9, 1), JournalPnl.rangeStart(LocalDate.of(2026, 12, 1), "3M"));
        assertNull(JournalPnl.rangeStart(LocalDate.of(2026, 12, 1), "ALL"));
    }

    @Test
    void aGapInOneSelectedSegmentIsAGapInTheSum() {
        List<Snapshot> s = new ArrayList<>(book());
        LocalDate d = LocalDate.of(2026, 12, 2);
        s.add(new Snapshot(d, "MANUAL", "EQUITY", 300, 30.0, 330.0, 1, 0, "LIVE"));
        s.add(new Snapshot(d, "MANUAL", "FUTURES", 3000, null, null, 1, 1, "LIVE"));
        var all = JournalPnl.curve(s, Set.of("MANUAL"), JournalPnl.SEGMENTS, "TOTAL", "ALL");
        assertNull(all.get(3).value());
        assertNull(all.get(3).bySegment().get("FUTURES"));
        var eqOnly = JournalPnl.curve(s, Set.of("MANUAL"), List.of("EQUITY"), "TOTAL", "ALL");
        assertEquals(330.0, eqOnly.get(3).value());
        // Realised is still known on a gap day.
        var realised = JournalPnl.curve(s, Set.of("MANUAL"), JournalPnl.SEGMENTS, "REALISED", "ALL");
        assertEquals(3300.0, realised.get(3).value());
    }
}
