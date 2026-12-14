package com.traderakshak.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.broker.BrokerModels.OptionLeg;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** The F&O Volume Sell rules: the three conditions, the expiry switch and the first OTM put. */
class FnoVolumeSellRulesTest {

    /** 20 previous sessions, newest first: yesterday's close/volume, then 19 days of 1,000,000. */
    private static List<double[]> past(double yClose, double yVol) {
        List<double[]> p = new ArrayList<>();
        p.add(new double[]{yClose, yVol});
        for (int i = 1; i < 20; i++) p.add(new double[]{100, 1_000_000});
        return p;
    }

    @Test
    void allThreeConditionsQualify() {
        // avg20 = (1.2M + 19 x 1M) / 20 = 1.01M; 15:15 volume 1.5M > avg and > 1.2M; price 98 < 100.
        var c = FnoVolumeSellService.evaluate("ABC", "Banks", 98, 1_500_000, past(100, 1_200_000), "2026-12-09 15:15:00");
        assertNotNull(c);
        assertEquals(1_010_000, c.avgVolume20(), 0.5);
        assertEquals(1.49, c.relativeVolume(), 0.001);
        assertEquals(-2.0, c.changePct(), 0.001);
        assertEquals(1_200_000, c.prevVolume());
        assertEquals(100, c.prevClose());
    }

    @Test
    void eachConditionIsRequired() {
        // Relative volume not above 1 (volume below the 20-day average).
        assertNull(FnoVolumeSellService.evaluate("A", null, 98, 900_000, past(100, 800_000), null));
        // Not above yesterday's volume.
        assertNull(FnoVolumeSellService.evaluate("A", null, 98, 1_500_000, past(100, 1_600_000), null));
        // Price not below yesterday's close (equal is not lower).
        assertNull(FnoVolumeSellService.evaluate("A", null, 100, 1_500_000, past(100, 1_200_000), null));
    }

    @Test
    void needsTwentySessions() {
        List<double[]> p = past(100, 1_200_000).subList(0, 19);
        assertNull(FnoVolumeSellService.evaluate("A", null, 98, 1_500_000, p, null));
    }

    @Test
    void currentMonthExpiryUnlessFewerThanFiveTradingDaysLeft() {
        LocalDate today = LocalDate.of(2026, 12, 21);
        List<LocalDate> exp = List.of(LocalDate.of(2027, 1, 25), LocalDate.of(2026, 12, 29), LocalDate.of(2026, 11, 24));
        // 5 trading days left -> current month.
        assertEquals(LocalDate.of(2026, 12, 29), FnoVolumeSellService.chooseExpiry(exp, today, d -> d.getMonthValue() == 12 ? 5 : 25));
        // 4 left -> next month.
        assertEquals(LocalDate.of(2027, 1, 25), FnoVolumeSellService.chooseExpiry(exp, today, d -> d.getMonthValue() == 12 ? 4 : 24));
        // Expiry day itself has 0 left -> next month.
        assertEquals(LocalDate.of(2027, 1, 25),
            FnoVolumeSellService.chooseExpiry(exp, LocalDate.of(2026, 12, 29), d -> d.getMonthValue() == 12 ? 0 : 19));
        // Nothing after the current one -> none rather than a guess.
        assertNull(FnoVolumeSellService.chooseExpiry(List.of(LocalDate.of(2026, 12, 29)), today, d -> 2));
    }

    @Test
    void firstOtmPutIsHighestListedStrikeBelowSpot() {
        assertEquals(1340.0, FnoVolumeSellService.firstStrikeBelow(Set.of(1300.0, 1320.0, 1340.0, 1360.0), 1341.6));
        // Spot exactly on a strike: that strike is ATM, the OTM put is the one below.
        assertEquals(1320.0, FnoVolumeSellService.firstStrikeBelow(Set.of(1300.0, 1320.0, 1340.0), 1340.0));
        assertNull(FnoVolumeSellService.firstStrikeBelow(Set.of(1400.0), 1341.6));

        List<OptionLeg> legs = List.of(
            new OptionLeg(1340, "CE", "1", 20.0, 100.0, 5.0),
            new OptionLeg(1340, "PE", "2", 12.5, 900.0, 7.0),
            new OptionLeg(1320, "PE", "3", 6.0, 500.0, 3.0),
            new OptionLeg(1360, "PE", "4", 25.0, 800.0, 2.0));
        OptionLeg put = FnoVolumeSellService.firstOtmPut(legs, 1341.6);
        assertEquals(1340, put.strike());
        assertEquals("2", put.securityId());
        assertEquals(12.5, put.ltp());
        assertEquals(900.0, put.openInterest());
    }

    @Test
    void parsesDhanOptionChain() throws Exception {
        String json = "{\"status\":\"success\",\"data\":{\"last_price\":1341.6,\"oc\":{"
            + "\"1340.000000\":{\"ce\":{\"last_price\":20.1,\"oi\":1500,\"volume\":10,\"security_id\":111},"
            + "\"pe\":{\"last_price\":12.4,\"oi\":2400,\"volume\":30,\"security_id\":112}},"
            + "\"1320.000000\":{\"pe\":{\"last_price\":6.2,\"oi\":800,\"volume\":5,\"security_id\":113}}}}}";
        var chain = com.traderakshak.broker.DhanBrokerAdapterAccess.parse(new ObjectMapper().readTree(json));
        assertEquals(1341.6, chain.underlyingLtp());
        assertEquals(3, chain.legs().size());
        OptionLeg put = FnoVolumeSellService.firstOtmPut(chain.legs(), 1341.6);
        assertEquals(1340, put.strike());
        assertEquals(12.4, put.ltp());
        assertEquals(2400.0, put.openInterest());
        assertEquals("112", put.securityId());
    }

    @Test
    void quoteMustBeFromToday() {
        LocalDate today = LocalDate.of(2026, 12, 9);
        assertTrue(FnoVolumeSellService.isToday("2026-12-09 15:14:58", today));
        assertFalse(FnoVolumeSellService.isToday("2026-12-08 15:29:59", today));
        assertFalse(FnoVolumeSellService.isToday("", today));
    }

    private static Object[] listed(String symbol, String instrument, String at) { return new Object[]{symbol, instrument, at}; }

    @Test
    void onlyStocksWithLiveFuturesAndOptionsAreFnoStocks() {
        List<Object[]> rows = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            rows.add(listed("STK" + i, "FUTSTK", "2026-12-10 08:30:00"));
            rows.add(listed("STK" + i, "OPTSTK", "2026-12-10 08:31:00"));
        }
        rows.add(listed("011NSETEST", "FUTSTK", "2026-12-10 08:30:00"));   // NSE's test symbol: a 2036 future, no options
        rows.add(listed("OPTONLY", "OPTSTK", "2026-12-10 08:31:00"));
        rows.add(listed("DROPPED", "FUTSTK", "2026-11-01 19:44:28"));      // in an old list, not in the latest one
        rows.add(listed("DROPPED", "OPTSTK", "2026-11-01 19:44:33"));
        List<String> ok = FnoVolumeSellService.eligible(rows);
        assertEquals(20, ok.size());
        assertFalse(ok.contains("011NSETEST"));
        assertFalse(ok.contains("OPTONLY"));
        assertFalse(ok.contains("DROPPED"));
        assertTrue(FnoVolumeSellService.eligible(List.of()).isEmpty());
    }

    @Test
    void aRefreshCutShortDoesNotShrinkTheScan() {
        List<Object[]> rows = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            String at = i < 5 ? "2026-12-10 08:30:00" : "2026-12-01 08:30:00";   // only five stocks were reached
            rows.add(listed("STK" + i, "FUTSTK", at));
            rows.add(listed("STK" + i, "OPTSTK", at));
        }
        assertEquals(20, FnoVolumeSellService.eligible(rows).size());
    }

    @Test
    void aFailedPreviousOiReadIsTriedAgainTheSameDay() {
        var layer = new FnoSellEnrichmentService(null, null, null, null, null);
        List<String> syms = List.of("INFY", "TCS", "SBIN");
        long now = System.currentTimeMillis();
        assertEquals(syms, layer.oiDue(syms, now));
        layer.notePreviousOi("INFY", 1_250_000.0, null);
        layer.notePreviousOi("TCS", null, "login expired");
        layer.notePreviousOi("SBIN", 0.0, "no OI yet");
        assertEquals(List.of(), layer.oiDue(syms, now + 1000), "read once, and no hammering after a failure");
        assertEquals(List.of("TCS", "SBIN"), layer.oiDue(syms, now + FnoSellEnrichmentService.OI_RETRY_MS + 1000));
        layer.notePreviousOi("TCS", 900_000.0, null);
        assertEquals(List.of("SBIN"), layer.oiDue(syms, now + FnoSellEnrichmentService.OI_RETRY_MS + 1000));
    }
}
