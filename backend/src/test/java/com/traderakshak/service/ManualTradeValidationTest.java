package com.traderakshak.service;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** The record form's rules, checked server-side so a direct API call gets the same answers. */
class ManualTradeValidationTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 10);

    private static Map<String, Object> base() {
        Map<String, Object> m = new HashMap<>();
        m.put("tradeType", "MANUAL");
        m.put("symbol", "NIFTY");
        m.put("entryDate", "2026-12-01");
        m.put("entryPrice", 120);
        m.put("notes", "test");
        return m;
    }

    @Test
    void futuresQuantityIsLotsTimesLotSize() {
        Map<String, Object> r = base();
        r.put("segment", "FUTURES");
        r.put("side", "SELL");
        r.put("lots", "2");
        r.put("lotSize", "75");
        r.put("expiry", "2026-12-29");
        TradeJournalService.ManualTrade[] t = new TradeJournalService.ManualTrade[1];
        assertTrue(TradeJournalService.validate(r, TODAY, true, t).isEmpty());
        assertEquals(150, t[0].quantity());
        assertEquals("FUT", t[0].instrumentType());
        assertEquals(JournalPnl.Side.SHORT, t[0].side());
        assertEquals("REAL", t[0].tradingMode());
        assertEquals("NIFTY 29DEC FUT", t[0].label());
        assertEquals("FNO:NIFTY|2026-12-29|FUT|", t[0].priceKey());
    }

    @Test
    void optionsNeedStrikeAndCallOrPut() {
        Map<String, Object> r = base();
        r.put("segment", "OPTIONS");
        r.put("lots", 1);
        r.put("lotSize", 75);
        r.put("expiry", "2026-12-29");
        var err = TradeJournalService.validate(r, TODAY, true, new TradeJournalService.ManualTrade[1]);
        assertTrue(err.containsKey("strike"));
        assertTrue(err.containsKey("optionType"));
        r.put("strike", 24000);
        r.put("optionType", "PE");
        TradeJournalService.ManualTrade[] t = new TradeJournalService.ManualTrade[1];
        assertTrue(TradeJournalService.validate(r, TODAY, true, t).isEmpty());
        assertEquals("NIFTY 29DEC 24000 PE", t[0].label());
    }

    @Test
    void datesAreChecked() {
        Map<String, Object> r = base();
        r.put("segment", "FUTURES");
        r.put("lots", 1);
        r.put("lotSize", 75);
        r.put("expiry", "2026-11-27");                    // before entry
        r.put("exitPrice", 130);
        r.put("exitDate", "2026-11-30");                  // before entry
        var err = TradeJournalService.validate(r, TODAY, true, new TradeJournalService.ManualTrade[1]);
        assertEquals("Expiry cannot be before the entry date.", err.get("expiry"));
        assertEquals("Exit date cannot be before the entry date.", err.get("exitDate"));
    }

    @Test
    void lotsMustBeAPositiveWholeNumber() {
        Map<String, Object> r = base();
        r.put("segment", "FUTURES");
        r.put("lotSize", 75);
        r.put("expiry", "2026-12-29");
        for (Object bad : new Object[]{"1.5", "0", "-2", "abc", ""}) {
            r.put("lots", bad);
            var err = TradeJournalService.validate(r, TODAY, true, new TradeJournalService.ManualTrade[1]);
            assertTrue(err.containsKey("lots"), "lots=" + bad);
        }
    }

    @Test
    void equityKeepsTheOlderFormsFields() {
        Map<String, Object> r = new HashMap<>();
        r.put("symbol", "reliance");
        r.put("quantity", 10);
        r.put("buyPrice", 1200);
        r.put("sellPrice", 1250);
        r.put("exitDate", "2026-12-05");
        r.put("entryDate", "2026-12-01");
        r.put("entryRemark", "breakout");
        r.put("tradingMode", "PAPER");
        TradeJournalService.ManualTrade[] t = new TradeJournalService.ManualTrade[1];
        assertTrue(TradeJournalService.validate(r, TODAY, true, t).isEmpty());
        assertEquals("EQUITY", t[0].segment());
        assertEquals(10, t[0].quantity());
        assertEquals(1250.0, t[0].exitPrice());
        assertEquals("PAPER", t[0].tradingMode());
        assertEquals("breakout", t[0].notes());
        assertEquals("RELIANCE", t[0].priceKey());
    }

    @Test
    void anExitDateNeedsAnExitPrice() {
        Map<String, Object> r = base();
        r.put("quantity", 5);
        r.put("exitDate", "2026-12-05");
        var err = TradeJournalService.validate(r, TODAY, true, new TradeJournalService.ManualTrade[1]);
        assertTrue(err.containsKey("exitPrice"));
    }
    @Test
    void exitDateMayBePastTodayOrFuture() {
        for (String d : new String[]{"2026-12-05", "2026-12-10", "2026-12-24"})   // past, TODAY, future
            assertFalse(TradeJournalService.validate(withExit(d), TODAY, true, new TradeJournalService.ManualTrade[1]).containsKey("exitDate"), d);
        // Still refused: an exit before the entry date.
        assertEquals("Exit date cannot be before the entry date.",
            TradeJournalService.validate(withExit("2026-11-30"), TODAY, true, new TradeJournalService.ManualTrade[1]).get("exitDate"));
    }

    private static Map<String, Object> withExit(String day) {
        Map<String, Object> r = base();
        r.put("segment", "EQUITY");
        r.put("quantity", 10);
        r.put("exitPrice", 130);
        r.put("exitDate", day);
        return r;
    }
}
