package com.traderakshak.service;

import com.traderakshak.service.JournalLegs.Leg;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Buy and sell orders paired into positions, first in first out. */
class JournalLegsTest {

    static final LocalDate D1 = LocalDate.of(2026, 12, 1), D2 = D1.plusDays(1), D3 = D1.plusDays(2), TODAY = LocalDate.of(2026, 12, 11);

    private static Leg eq(long id, boolean buy, LocalDate day, double price, int qty, String product) {
        return new Leg(id, "EQUITY", buy, day, price, qty, 10, "ABC", null, product);
    }
    private static Leg fut(long id, boolean buy, LocalDate day, double price, int qty) {
        return new Leg(id, "FUTURES", buy, day, price, qty, 50, "FNO:ABC|2026-12-29|FUT|", LocalDate.of(2026, 12, 29), "DELIVERY");
    }

    @Test
    void aBuyAndItsSaleAreOnePositionAndEveryRupeeOfChargesCountsOnce() {
        var b = JournalLegs.match(List.of(eq(1, true, D1, 100, 10, "DELIVERY"), eq(2, false, D3, 110, 10, "DELIVERY")), TODAY);
        assertEquals(1, b.pieces().size());
        var p = b.pieces().get(0);
        assertEquals(1, p.entryId());
        assertEquals(2, p.exitId());
        assertEquals(100.0 - 20.0, JournalPnl.closedPnl(p.trade()));
        assertEquals(D1, p.trade().entryDate());
        assertEquals(D3, p.trade().exitDate());
    }

    @Test
    void aPartSaleLeavesTheRestOpen() {
        var b = JournalLegs.match(List.of(eq(1, true, D1, 100, 10, "DELIVERY"), eq(2, true, D2, 104, 10, "DELIVERY"),
            eq(3, false, D3, 110, 15, "DELIVERY")), TODAY);
        assertEquals(3, b.pieces().size());
        double realised = b.pieces().stream().filter(p -> p.exitId() != null).mapToDouble(p -> JournalPnl.closedPnl(p.trade())).sum();
        assertEquals(10 * 10 + 5 * 6 - 10 - 5 - 10, realised, 0.01);
        var open = b.pieces().stream().filter(p -> p.exitId() == null).toList();
        assertEquals(1, open.size());
        assertEquals(5, open.get(0).trade().quantity());
        assertEquals(5.0, open.get(0).trade().charges(), 0.001);
    }

    @Test
    void aContractMayBeSoldFirstAndUsesItsFullQuantity() {
        // Two lots of 500 sold at 1380, bought back at 1350.
        var b = JournalLegs.match(List.of(fut(1, false, D1, 1380, 1000), fut(2, true, D2, 1350, 1000)), TODAY);
        assertEquals(1, b.pieces().size());
        assertEquals(JournalPnl.Side.SHORT, b.pieces().get(0).trade().side());
        assertEquals(30_000.0 - 100, JournalPnl.closedPnl(b.pieces().get(0).trade()));
    }

    @Test
    void sharesSoldFromElsewhereHaveNoKnownResult() {
        var b = JournalLegs.match(List.of(eq(1, true, D1, 100, 4, "DELIVERY"), eq(2, false, D2, 110, 10, "DELIVERY")), TODAY);
        assertEquals(1, b.pieces().size());
        assertEquals(Map.of(2L, 6), b.unmatched());
    }

    @Test
    void intradayAndDeliveryCloseTheirOwnKind() {
        var b = JournalLegs.match(List.of(eq(1, true, D1, 100, 10, "DELIVERY"),
            eq(2, false, D2, 120, 10, "INTRADAY"), eq(3, true, D2, 118, 10, "INTRADAY")), TODAY);
        var closed = b.pieces().stream().filter(p -> p.exitId() != null).toList();
        assertEquals(1, closed.size());
        assertEquals(2, closed.get(0).entryId(), "the intraday sale was bought back by the intraday buy");
        assertEquals(20.0 - 20.0, JournalPnl.closedPnl(closed.get(0).trade()));
        assertTrue(b.unmatched().isEmpty());
        // Never bought back: the broker squared it off at a price nobody recorded.
        var lost = JournalLegs.match(List.of(eq(1, false, D1, 100, 10, "INTRADAY"), eq(2, true, D2, 90, 10, "INTRADAY")), TODAY);
        assertEquals(Map.of(1L, 10), lost.unmatched());
        assertEquals(1, lost.pieces().size());
        assertNull(lost.pieces().get(0).exitId());
    }
}
