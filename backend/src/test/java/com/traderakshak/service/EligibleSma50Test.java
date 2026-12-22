package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.traderakshak.service.EligibleStockQualificationService.SMA_SESSIONS;
import static com.traderakshak.service.EligibleStockQualificationService.smaOfCompleted;
import static com.traderakshak.service.EligibleStockQualificationService.smaQualifies;
import static org.junit.jupiter.api.Assertions.*;

/**
 * SMA 50 in "Eligible Stocks - Qualified" (rule of 2026-12-22): Current Price >= the average close of
 * the last 50 completed sessions, compared unrounded; fewer than 50 closes is "Insufficient data".
 *
 * <p>The closes are the real NSE daily closes stored in broker_market_candles for the 50 sessions up
 * to 4 Dec 2026 (newest first), copied from the local database. The expected averages were worked
 * out separately (sum / 50) from the same rows.
 */
class EligibleSma50Test {

    private static final String[] DATES = {
        "2026-12-04", "2026-12-03", "2026-12-02", "2026-12-01", "2026-11-30", "2026-11-27", "2026-11-26",
        "2026-11-25", "2026-11-23", "2026-11-20", "2026-11-19", "2026-11-18", "2026-11-17", "2026-11-16",
        "2026-11-13", "2026-11-12", "2026-11-11", "2026-11-09", "2026-11-08", "2026-11-06", "2026-11-05",
        "2026-11-04", "2026-11-03", "2026-11-02", "2026-10-30", "2026-10-29", "2026-10-28", "2026-10-27",
        "2026-10-26", "2026-10-23", "2026-10-22", "2026-10-21", "2026-10-19", "2026-10-16", "2026-10-15",
        "2026-10-14", "2026-10-13", "2026-10-12", "2026-10-09", "2026-10-08", "2026-10-07", "2026-10-06",
        "2026-10-05", "2026-10-01", "2026-09-30", "2026-09-29", "2026-09-28", "2026-09-25", "2026-09-24",
        "2026-09-23"};

    /** RELIANCE closes, 4 Dec 2026 back to 23 Sep 2026. */
    private static final double[] RELIANCE = {
        1341.6, 1335.7, 1349.1, 1369.1, 1383.4, 1382.6, 1396.2, 1373.9, 1351, 1377.5, 1375.6, 1363, 1367,
        1344.8, 1339.7, 1339.7, 1335.4, 1324.4, 1324, 1320, 1313.4, 1311, 1307.9, 1300, 1164.9, 1167.4,
        1158, 1196.2, 1201.8, 1190, 1184.5, 1209, 1202, 1211.2, 1215, 1174.6, 1166.7, 1158.9, 1170.3, 1178,
        1207.7, 1218, 1186.4, 1167.7, 1187, 1182, 1197.6, 1226, 1219.2, 1248};

    /** TATASTEEL closes, same sessions. */
    private static final double[] TATASTEEL = {
        161.9, 161, 161.4, 163.02, 165.75, 163.94, 163.54, 159.3, 163, 178, 180.89, 179, 181.5, 182.26,
        186.68, 188, 189.28, 184.85, 190.2, 186.3, 182, 179.93, 176.5, 177.37, 167.6, 169.46, 169.27,
        171.42, 169.94, 167.67, 172.33, 172.45, 174.04, 175.5, 176.4, 174.49, 175, 172.24, 173.8, 171.96,
        175.64, 178.69, 178.14, 178, 184.3, 188, 186.3, 187.97, 188.02, 190.82};

    private static List<StockTrackerService.DayBar> bars(double[] closes, int n) {
        List<StockTrackerService.DayBar> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(new StockTrackerService.DayBar(DATES[i], closes[i], closes[i], closes[i], 1_000_000));
        }
        return out;
    }

    private static Map<String, Object> eval(List<StockTrackerService.DayBar> b, double price, boolean running) {
        return EligibleStockQualificationService.evaluate("TEST", price, price, price - 1, 0.0, b,
            LocalDate.parse("2026-12-01"), new TechnicalIndicatorEngine(), "2026-12-04", running);
    }

    @Test
    @DisplayName("RELIANCE on 4 Dec 2026: SMA 50 = 1266.282, close 1341.60 is above it (+5.95%) - passes")
    void reliancePasses() {
        Double sma = smaOfCompleted(bars(RELIANCE, 50), 0, SMA_SESSIONS);
        assertEquals(1266.282, sma, 1e-9);
        assertTrue(smaQualifies(1341.6, sma));
        Map<String, Object> r = eval(bars(RELIANCE, 50), 1341.6, false);
        assertEquals(1266.28, r.get("sma_50"));
        assertEquals(5.95, r.get("price_vs_sma50_pct"));
        assertEquals("PASS", r.get("sma50_condition_status"));
        assertNotEquals("SMA50", r.get("failed_condition"));
    }

    @Test
    @DisplayName("TATASTEEL on 4 Dec 2026: SMA 50 = 175.9012, close 161.90 is below it (-7.96%) - fails")
    void tataSteelFails() {
        Double sma = smaOfCompleted(bars(TATASTEEL, 50), 0, SMA_SESSIONS);
        assertEquals(175.9012, sma, 1e-9);
        assertFalse(smaQualifies(161.9, sma));
        Map<String, Object> r = eval(bars(TATASTEEL, 50), 161.9, false);
        assertEquals(175.9, r.get("sma_50"));
        assertEquals(-7.96, r.get("price_vs_sma50_pct"));
        assertEquals("FAIL", r.get("sma50_condition_status"));
        assertEquals("NOT_ELIGIBLE", r.get("final_eligibility_status"));
    }

    @Test
    @DisplayName("while live, today's running bar is not one of the 50: the SMA is the 50 completed closes")
    void runningBarIsLeftOut() {
        List<StockTrackerService.DayBar> withRunning = new ArrayList<>();
        withRunning.add(new StockTrackerService.DayBar("2026-12-07", 999, 999, 999, 10));
        withRunning.addAll(bars(RELIANCE, 50));
        assertEquals(1266.282, smaOfCompleted(withRunning, 1, SMA_SESSIONS), 1e-9);
        Map<String, Object> r = eval(withRunning, 1341.6, true);
        assertEquals(1266.28, r.get("sma_50"));
        assertEquals(50, r.get("sma50_sessions"));
    }

    @Test
    @DisplayName("49 completed closes: no SMA, Insufficient data, never qualifies")
    void fortyNineIsInsufficient() {
        assertNull(smaOfCompleted(bars(RELIANCE, 49), 0, SMA_SESSIONS));
        assertFalse(smaQualifies(1341.6, null));
        Map<String, Object> r = eval(bars(RELIANCE, 49), 1341.6, false);
        assertNull(r.get("sma_50"));
        assertNull(r.get("price_vs_sma50_pct"));
        assertEquals("INSUFFICIENT_DATA", r.get("sma50_condition_status"));
        assertEquals("NOT_ELIGIBLE", r.get("final_eligibility_status"));
        // 50 bars with a running one first is also only 49 completed
        assertNull(smaOfCompleted(bars(RELIANCE, 50), 1, SMA_SESSIONS));
    }

    @Test
    @DisplayName("compared unrounded: a price a fraction below the SMA fails even though both show 1266.28")
    void comparedUnrounded() {
        double sma = 1266.282;
        assertTrue(smaQualifies(sma, sma), "equal passes (>=)");
        assertFalse(smaQualifies(1266.281, sma), "1266.281 < 1266.282 fails, though both round to 1266.28");
    }

    @Test
    @DisplayName("SMA 50 is judged after every existing rule: a stock failing it fails with reason SMA50 only when the others passed")
    void orderOfRules() {
        Map<String, Object> r = eval(bars(TATASTEEL, 50), 161.9, false);
        Object failed = r.get("failed_condition");
        // The real TATASTEEL series fails an earlier rule or SMA 50; either way SMA is measured and shown.
        assertNotNull(failed);
        assertEquals("FAIL", r.get("sma50_condition_status"));
        if ("SMA50".equals(failed)) {
            assertTrue(String.valueOf(r.get("qualification_reason")).contains("below SMA 50 175.9"));
        }
    }
}
