package com.traderakshak.service;

import com.traderakshak.util.DateUtil;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Eligible Stocks 0-5% against the local database: every ELIGIBLE row satisfies every rule, the
 * diagnostics add up, the order is RS, and a refresh is fast.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {"spring.datasource.password=123456", "sync.enabled=false",
                                  "server.ssl.enabled=false"})
class EligibleQualificationIT {

    @Autowired EligibleStockQualificationService svc;
    @Autowired StockTrackerService tracker;
    @PersistenceContext EntityManager em;

    /** Recent stored sessions, judged on their closes: exercises every step on real data. */
    @Test
    @SuppressWarnings("unchecked")
    void pastSessionsMeetEveryRule() {
        List<Object> days = em.createNativeQuery("SELECT trade_date FROM broker_market_candles "
            + "WHERE upper(coalesce(candle_mode,''))='DAILY' AND close>0 GROUP BY trade_date "
            + "HAVING count(*) >= 50 ORDER BY trade_date DESC LIMIT 8").getResultList();
        int eligibleTotal = 0;
        for (Object day : days) {
            Map<String, Object> r = svc.qualify(1L, 1L, String.valueOf(day));
            assertEquals(Boolean.FALSE, r.get("live_session"));
            eligibleTotal += check(r);
        }
        System.out.println("ELIGIBLE past sessions: " + eligibleTotal + " eligible row(s) checked");
    }

    /** Live quotes injected for stocks just below base, rolled back: the live path end to end. */
    @Test
    @Transactional
    @SuppressWarnings("unchecked")
    void livePricesQualifyDuringTheSession() {
        int injected = injectLiveQuotes();
        Map<String, Object> r = svc.qualify(1L, 1L, null);
        assertEquals(Boolean.TRUE, r.get("live_session"));
        assertEquals(DateUtil.today(), r.get("qualification_date"));
        int n = check(r);
        List<Map<String, Object>> diag = (List<Map<String, Object>>) r.get("diagnostics");
        assertTrue(((Number) diag.get(3).get("passed")).intValue() >= injected / 2,
            "injected crossings reach the volume test");
        System.out.println("ELIGIBLE live: " + injected + " injected, " + n + " eligible");
    }

    /**
     * With Nifty 500 stored (as on the server: index_data NIFTY500 closes plus the live index
     * bar), every eligible row carries an RS and the list is in RS order. The local database has
     * no index rows, so a series is inserted and rolled back.
     */
    @Test
    @Transactional
    @SuppressWarnings("unchecked")
    void rsIsMeasuredAndOrdersTheListWhenNifty500IsStored() {
        int injected = injectLiveQuotes();
        String today = DateUtil.today();
        java.time.LocalDate t = java.time.LocalDate.parse(today);
        em.createNativeQuery("DELETE FROM index_data WHERE symbol='NIFTY500'").executeUpdate();
        for (java.time.LocalDate d = t.minusDays(200); d.isBefore(t); d = d.plusDays(1)) {
            em.createNativeQuery("INSERT INTO index_data(symbol, index_name, trade_date, close, source) "
                + "VALUES ('NIFTY500','NIFTY 500',?1,1000,'TEST')").setParameter(1, d.toString()).executeUpdate();
        }
        em.createNativeQuery("INSERT INTO broker_index_candles(broker_name, broker_security_id, exchange_segment, "
            + "symbol, candle_mode, interval_key, candle_time, trade_date, open, high, low, close, source) "
            + "VALUES ('dhan','19','TESTSEG','NIFTY 500','INTRADAY',1,?1,?2,1010,1010,1010,1010,'TEST')")
            .setParameter(1, today + " 11:00:00").setParameter(2, today).executeUpdate();

        Map<String, Object> r = svc.qualify(1L, 1L, null);
        assertEquals("OK", r.get("rs_status"), String.valueOf(r.get("rs_note")));
        assertEquals(1.0, d(r, "benchmark_return_55d"), 1e-9, "Nifty 500 1000 -> 1010");
        int n = check(r);
        List<Map<String, Object>> eligible = ((List<Map<String, Object>>) r.get("stocks")).stream()
            .filter(s -> "ELIGIBLE".equals(s.get("final_eligibility_status"))).toList();
        Assumptions.assumeTrue(n > 1, "need two eligible rows to see an order");
        long measured = eligible.stream().filter(s -> s.get("rs_55d") != null).count();
        assertTrue(measured > 0, "no eligible row got an RS");
        for (Map<String, Object> s : eligible) {
            if (s.get("rs_55d") == null) continue;
            assertEquals(d(s, "stock_return_55d") - 1.0, d(s, "rs_55d"), 0.011, s.get("symbol") + " RS = stock - Nifty 500");
        }
        System.out.println("ELIGIBLE rs: " + injected + " injected, " + n + " eligible, " + measured
            + " with RS, first " + eligible.get(0).get("symbol") + " rs=" + eligible.get(0).get("rs_55d")
            + ", last " + eligible.get(eligible.size() - 1).get("symbol") + " rs="
            + eligible.get(eligible.size() - 1).get("rs_55d"));
    }

    /** Live quotes at base x 1.02 with 3x volume for stocks that closed just below base. */
    private int injectLiveQuotes() {
        String today = DateUtil.today();
        String newest = tracker.newestStoredSession();
        Assumptions.assumeTrue(tracker.todaySessionStarted() && newest != null && newest.compareTo(today) < 0,
            "only meaningful on a trading day after 09:15, before today's candle is stored");
        Assumptions.assumeTrue(svc.qualify(1L, 1L, null).get("missing_day") == null, "yesterday's prices are not stored, so the live list is withheld");
        List<Object[]> cands = em.createNativeQuery(
            "SELECT ts.symbol, ts.base_price, c.volume, c.high, c.low FROM tracked_stocks ts "
          + "JOIN broker_market_candles c ON upper(c.symbol)=upper(ts.symbol) "
          + " AND upper(coalesce(c.candle_mode,''))='DAILY' AND c.trade_date = ?1 "
          + "WHERE ts.institution_id=1 AND ts.is_active=1 AND ts.base_price > 0 "
          + "AND c.close > 0 AND c.close < ts.base_price AND c.close > ts.base_price * 0.93 "
          + "AND c.volume > 0 ORDER BY ts.symbol").setParameter(1, newest).getResultList();
        Assumptions.assumeTrue(cands.size() >= 3, "need stocks just below base");
        int i = 0;
        for (Object[] c : cands) {
            double base = ((Number) c[1]).doubleValue();
            double px = Math.round(base * 1.02 * 100) / 100.0;
            em.createNativeQuery(
                "INSERT INTO live_price_quotes(broker_name,exchange_segment,broker_security_id,symbol,"
              + "trading_symbol,current_price,last_traded_price,high_price,low_price,volume,"
              + "price_updated_at,updated_at,created_at) VALUES ('dhan','TESTSEG',?1,?2,?2,?3,?3,?4,?5,?6,?7,?7,?7)")
                .setParameter(1, "ELIGTEST" + (i++)).setParameter(2, String.valueOf(c[0]))
                .setParameter(3, px).setParameter(4, px * 1.01).setParameter(5, base * 0.98)
                .setParameter(6, ((Number) c[2]).doubleValue() * 3)
                .setParameter(7, DateUtil.now()).executeUpdate();
        }
        return cands.size();
    }

    @SuppressWarnings("unchecked")
    private int check(Map<String, Object> r) {
        System.out.println("ELIGIBLE session " + r.get("qualification_date") + " " + r.get("timing"));
        for (Map<String, Object> s : (List<Map<String, Object>>) r.get("diagnostics")) {
            System.out.println("ELIGIBLE  " + s.get("condition") + ": tested " + s.get("tested") + ", passed "
                + s.get("passed") + ", failed " + s.get("failed") + ", not measurable " + s.get("not_measurable"));
        }
        List<Map<String, Object>> stocks = (List<Map<String, Object>>) r.get("stocks");
        List<Map<String, Object>> eligible = stocks.stream()
            .filter(s -> "ELIGIBLE".equals(s.get("final_eligibility_status"))).toList();
        for (Map<String, Object> s : eligible) {
            System.out.println("ELIGIBLE  #" + s.get("rank") + " " + s.get("symbol") + " ret=" + s.get("return_pct")
                + " vr=" + s.get("volume_ratio") + " rsi=" + s.get("daily_rsi14") + " month="
                + s.get("current_month_return_pct") + " k/d=" + s.get("stoch_k") + "/" + s.get("stoch_d")
                + " rs=" + s.get("rs_55d"));
            double base = d(s, "base_price"), px = d(s, "current_price"), prev = d(s, "previous_close");
            assertTrue(prev < base, s.get("symbol") + " previous close");
            assertTrue(px >= base, s.get("symbol") + " crossing");
            assertTrue(d(s, "return_pct") >= 0 && d(s, "return_pct") <= 5, s.get("symbol") + " band");
            assertTrue(d(s, "volume") > d(s, "avg_20d_volume") && ((Number) s.get("volume_sessions")).intValue() >= 20,
                s.get("symbol") + " volume");
            assertTrue(d(s, "daily_rsi14") >= 45 && d(s, "daily_rsi14") <= 65, s.get("symbol") + " rsi");
            assertTrue(d(s, "current_month_return_pct") > 0 && d(s, "current_month_return_pct") < 10,
                s.get("symbol") + " month");
            assertTrue(s.get("stoch_last_cross") != null && d(s, "stoch_k") >= d(s, "stoch_d"),
                s.get("symbol") + " stochastic");
        }
        for (int i = 1; i < eligible.size(); i++) {
            assertTrue(StockTrackerService.RS_ORDER.compare(eligible.get(i - 1), eligible.get(i)) <= 0,
                "RS order at " + i);
        }
        List<Map<String, Object>> diag = (List<Map<String, Object>>) r.get("diagnostics");
        for (int i = 1; i < diag.size(); i++) {
            Map<String, Object> s = diag.get(i);
            assertEquals(((Number) diag.get(i - 1).get("passed")).intValue(), ((Number) s.get("tested")).intValue(),
                "step " + i + " tests what the previous step passed");
            assertEquals(((Number) s.get("tested")).intValue(),
                ((Number) s.get("passed")).intValue() + ((Number) s.get("failed")).intValue()
                    + ((Number) s.get("not_measurable")).intValue(), "step " + i + " adds up");
        }
        assertEquals(eligible.size(), ((Number) diag.get(diag.size() - 1).get("passed")).intValue());
        return eligible.size();
    }

    @Test
    @SuppressWarnings("unchecked")
    void everyEligibleRowMeetsEveryRule() {
        Map<String, Object> r = null;
        for (int run = 1; run <= 2; run++) {
            long t = System.currentTimeMillis();
            r = svc.qualify(1L, 1L, null);
            // On a trading day the list is today's, and without yesterday's prices it is refused: judge the stored day.
            if (r.get("diagnostics") == null) {
                assertNotNull(r.get("missing_day"), String.valueOf(r.get("message")));
                r = svc.qualify(1L, 1L, "2026-12-04");
            }
            System.out.println("ELIGIBLE run" + run + " " + (System.currentTimeMillis() - t) + " ms "
                + r.get("timing") + " session=" + r.get("qualification_date") + " live=" + r.get("live_session")
                + " missing=" + r.get("missing_day") + " " + r.get("message"));
        }
        for (Map<String, Object> s : (List<Map<String, Object>>) r.get("diagnostics")) {
            System.out.println("ELIGIBLE  " + s.get("condition") + ": tested " + s.get("tested") + ", passed "
                + s.get("passed") + ", failed " + s.get("failed") + ", not measurable " + s.get("not_measurable"));
        }
        List<Map<String, Object>> stocks = (List<Map<String, Object>>) r.get("stocks");
        List<Map<String, Object>> eligible = stocks.stream()
            .filter(s -> "ELIGIBLE".equals(s.get("final_eligibility_status"))).toList();
        for (Map<String, Object> s : eligible) {
            System.out.println("ELIGIBLE  #" + s.get("rank") + " " + s.get("symbol") + " ret=" + s.get("return_pct")
                + " vr=" + s.get("volume_ratio") + " rsi=" + s.get("daily_rsi14") + " month="
                + s.get("current_month_return_pct") + " k/d=" + s.get("stoch_k") + "/" + s.get("stoch_d")
                + " rs=" + s.get("rs_55d"));
            double base = d(s, "base_price"), px = d(s, "current_price"), prev = d(s, "previous_close");
            assertTrue(prev < base, s.get("symbol") + " previous close");
            assertTrue(px >= base, s.get("symbol") + " crossing");
            assertTrue(d(s, "return_pct") >= 0 && d(s, "return_pct") <= 5, s.get("symbol") + " band");
            assertTrue(d(s, "volume") > d(s, "avg_20d_volume") && ((Number) s.get("volume_sessions")).intValue() >= 20,
                s.get("symbol") + " volume");
            assertTrue(d(s, "daily_rsi14") >= 45 && d(s, "daily_rsi14") <= 65, s.get("symbol") + " rsi");
            assertTrue(d(s, "current_month_return_pct") > 0 && d(s, "current_month_return_pct") < 10,
                s.get("symbol") + " month");
            assertTrue(s.get("stoch_last_cross") != null && d(s, "stoch_k") >= d(s, "stoch_d"),
                s.get("symbol") + " stochastic");
        }
        for (int i = 1; i < eligible.size(); i++) {
            assertTrue(StockTrackerService.RS_ORDER.compare(eligible.get(i - 1), eligible.get(i)) <= 0,
                "RS order at " + i);
        }
        List<Map<String, Object>> diag = (List<Map<String, Object>>) r.get("diagnostics");
        for (int i = 1; i < diag.size(); i++) {
            Map<String, Object> s = diag.get(i);
            assertEquals(((Number) diag.get(i - 1).get("passed")).intValue(), ((Number) s.get("tested")).intValue(),
                "step " + i + " tests what the previous step passed");
            assertEquals(((Number) s.get("tested")).intValue(),
                ((Number) s.get("passed")).intValue() + ((Number) s.get("failed")).intValue()
                    + ((Number) s.get("not_measurable")).intValue(), "step " + i + " adds up");
        }
        assertEquals(eligible.size(), ((Number) diag.get(diag.size() - 1).get("passed")).intValue());
        long warm = ((Number) ((Map<String, Object>) r.get("timing")).get("total_ms")).longValue();
        assertTrue(warm < 5000, "warm refresh took " + warm + " ms");
    }

    private static double d(Map<String, Object> m, String k) {
        Object v = m.get(k);
        return v instanceof Number n ? n.doubleValue() : Double.NaN;
    }
}
