package com.traderakshak.service;

import com.traderakshak.util.DateUtil;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The live screen judges TODAY on live quotes. Before the fix it judged "Current Price >= Base"
 * on the previous session's close and then "Previous Close < Base" on that same close, so no
 * stock could ever qualify while the market was open (7 Dec 2026: empty panel, empty freeze).
 *
 * <p>Runs only on a trading day after 09:15 IST, before today's daily candle is stored, because
 * that is the only time the live overlay applies. Quotes are inserted inside the test transaction
 * and rolled back.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {"spring.datasource.password=123456", "sync.enabled=false",
                                  "server.ssl.enabled=false"})
class LiveQualificationIT {

    @Autowired StockTrackerService svc;
    @PersistenceContext EntityManager em;

    @Test
    @Transactional
    @SuppressWarnings("unchecked")
    void crossingStocksQualifyOnLivePrices() {
        String today = DateUtil.today();
        // A newest day with incomplete prices is refused (TodayNotJudgedIT). Without it, the day before is the newest.
        Map<String, Object> stored = svc.getVolumeBreakoutCurrent(1L, 1L, 0, false, Boolean.FALSE);
        if (stored.get("missing_day") != null)
            em.createNativeQuery("DELETE FROM broker_market_candles WHERE trade_date > ?1").setParameter(1, stored.get("as_of")).executeUpdate();
        Object newest = em.createNativeQuery("SELECT MAX(trade_date) FROM broker_market_candles "
            + "WHERE UPPER(COALESCE(candle_mode,''))='DAILY'").getSingleResult();
        Assumptions.assumeTrue(svc.todaySessionStarted() && newest != null
            && String.valueOf(newest).compareTo(today) < 0,
            "only meaningful on a trading day after 09:15, before today's candle is stored");
        String prev = String.valueOf(newest);

        // Stocks whose previous close is below their current base price: a live price above base
        // is a crossing.
        List<Object[]> cands = em.createNativeQuery(
            "SELECT ts.symbol, ts.base_price, c.close, c.volume FROM tracked_stocks ts "
          + "JOIN broker_market_candles c ON upper(c.symbol)=upper(ts.symbol) "
          + " AND upper(coalesce(c.candle_mode,''))='DAILY' AND c.trade_date = ?1 "
          + "WHERE ts.institution_id=1 AND ts.user_id=1 AND ts.is_active=1 AND ts.base_price > 0 "
          + "AND c.close > 0 AND c.close < ts.base_price AND c.close > ts.base_price * 0.95 "
          + "AND c.volume > 0 ORDER BY ts.symbol LIMIT 15")
            .setParameter(1, prev).getResultList();
        Assumptions.assumeTrue(cands.size() >= 3, "need a few stocks just below base");

        int i = 0;
        Set<String> injected = new HashSet<>();
        for (Object[] c : cands) {
            String sym = String.valueOf(c[0]);
            double base = ((Number) c[1]).doubleValue();
            double vol = ((Number) c[3]).doubleValue();
            double px = Math.round(base * 1.04 * 100) / 100.0;
            em.createNativeQuery(
                "INSERT INTO live_price_quotes(broker_name,exchange_segment,broker_security_id,symbol,"
              + "trading_symbol,current_price,last_traded_price,high_price,low_price,volume,"
              + "price_updated_at,updated_at,created_at) VALUES ('dhan','TESTSEG',?1,?2,?2,?3,?3,?3,?4,?5,?6,?6,?6)")
                .setParameter(1, "LIVETEST" + (i++)).setParameter(2, sym)
                .setParameter(3, px).setParameter(4, base * 0.99).setParameter(5, vol * 25)
                .setParameter(6, DateUtil.now()).executeUpdate();
            injected.add(sym.toUpperCase());
        }

        Map<String, Object> out = svc.getVolumeBreakoutCurrent(1L, 1L, 0, false, Boolean.FALSE);
        assertEquals(Boolean.TRUE, out.get("live_session"), "screen is the live session");
        assertEquals(today, out.get("evaluating_session"));
        List<Map<String, Object>> rows = (List<Map<String, Object>>) out.get("top10");
        System.out.println("LIVE qualified=" + rows.size() + " of " + cands.size() + " injected; funnel="
            + out.get("entry_funnel"));
        for (Map<String, Object> r : rows) {
            System.out.println("  " + r.get("rank") + " " + r.get("symbol") + " prev=" + r.get("previous_close")
                + " (" + r.get("previous_close_date") + ") base=" + r.get("base_price") + " now="
                + r.get("current_price") + " vol=" + r.get("volume") + " ratio=" + r.get("volume_ratio")
                + " rsi=" + r.get("rsi14") + " rs=" + r.get("rs_55d"));
            assertTrue(injected.contains(String.valueOf(r.get("symbol")).toUpperCase()),
                "only stocks with a live quote today can qualify live: " + r.get("symbol"));
            assertEquals(prev, r.get("previous_close_date"), "previous close is the last stored session");
        }
        assertFalse(rows.isEmpty(), "stocks crossing on live prices must qualify");
    }
}
