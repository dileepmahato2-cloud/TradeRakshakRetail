package com.traderakshak.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** "Why is a stock in the list, or not?" must give the list's own answer, for every stock the list judged. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {"spring.datasource.password=123456", "sync.enabled=false", "server.ssl.enabled=false"})
class EligibleCheckIT {

    @Autowired EligibleStockQualificationService svc;
    @Autowired StockTrackerService tracker;
    @PersistenceContext EntityManager em;

    @Test
    @SuppressWarnings("unchecked")
    void theCheckAgreesWithTheList() {
        List<Object> days = em.createNativeQuery("SELECT trade_date FROM broker_market_candles WHERE upper(coalesce(candle_mode,''))='DAILY' "
            + "AND close>0 GROUP BY trade_date HAVING count(*) >= 500 ORDER BY trade_date DESC LIMIT 6").getResultList();
        Assumptions.assumeFalse(days.isEmpty());
        int compared = 0;
        for (Object day : days) {
            Map<String, Object> q = svc.qualify(1L, 1L, String.valueOf(day));
            for (Map<String, Object> s : (List<Map<String, Object>>) q.get("stocks")) {
                Map<String, Object> c = svc.check(1L, 1L, String.valueOf(s.get("symbol")), String.valueOf(day));
                assertEquals("ELIGIBLE".equals(s.get("final_eligibility_status")), c.get("eligible"), day + " " + c);
                assertEquals(7, ((List<?>) c.get("rules")).size());
                compared++;
            }
            System.out.println("ELIGIBLECHECK " + day + " " + q.get("behind") + " " + q.get("diagnostics"));
            for (Map<String, Object> s : (List<Map<String, Object>>) q.get("stocks"))
                System.out.println("ELIGIBLEROW " + day + "|" + s.get("symbol") + "|" + s.get("base_price") + "|" + s.get("previous_close") + "|" + s.get("current_price")
                    + "|" + s.get("return_pct") + "|" + s.get("volume") + "|" + s.get("avg_20d_volume") + "|" + s.get("rsi14") + "|" + s.get("current_month_return_pct")
                    + "|" + s.get("stoch_k") + "|" + s.get("stoch_d") + "|" + s.get("stoch_k_prev") + "|" + s.get("stoch_d_prev") + "|" + s.get("stoch_last_cross")
                    + "|" + s.get("volume_condition_status") + "|" + s.get("rsi_condition_status") + "|" + s.get("month_return_condition_status") + "|" + s.get("stoch_condition_status")
                    + "|" + s.get("final_eligibility_status") + "|" + s.get("qualification_reason"));
        }
        assertTrue(compared > 0);
        System.out.println("ELIGIBLECHECK compared " + compared + " " + svc.check(1L, 1L, "hleglas", String.valueOf(days.get(0))));
    }

    /** Days rebuilt from hourly candles (loaded in the background after the first read) must not repeat a stored day. */
    @Test
    void everyStockHasOneBarPerDay() throws Exception {
        List<String> symbols = em.createNativeQuery("SELECT DISTINCT upper(trim(symbol)) FROM tracked_stocks WHERE is_active=1 AND base_price>0 LIMIT 400", String.class).getResultList();
        tracker.dailyBarsUpTo(symbols, "2026-12-11", 59);
        Thread.sleep(8000);
        tracker.dailyBarsUpTo(symbols, "2026-12-11", 60).forEach((s, bars) ->
            assertEquals(bars.size(), bars.stream().map(StockTrackerService.DayBar::date).distinct().count(), s + " has a day twice"));
    }

    /** A login without stocks opened the list first, and its empty set of prices was then given to the owner. */
    @Test
    @SuppressWarnings("unchecked")
    void aLoginWithoutStocksDoesNotEmptyTheListOfTheOwner() {
        svc.onDailyCandlesChanged(null);
        Map<String, Object> nobody = svc.qualify(987654L, 1L, null);
        assertTrue(String.valueOf(nobody.get("message")).contains("no uploaded stocks"), String.valueOf(nobody.get("message")));
        String day = "2026-12-04";          // a stored day: today's list is refused when yesterday's prices are missing
        svc.qualify(987654L, 1L, day);
        svc.onDailyCandlesChanged(null);
        svc.qualify(987654L, 1L, day);
        Map<String, Object> owner = svc.qualify(1L, 1L, day);
        Map<String, Object> first = ((List<Map<String, Object>>) owner.get("diagnostics")).get(1);
        assertTrue(((Number) first.get("not_measurable")).intValue() < ((Number) owner.get("scanned")).intValue() / 5, "the owner's closes are read: " + first);
    }

    /** A day fetched for the uploaded stocks only (about 1,300, not the market's 2,900) is a day of this list. */
    @Test
    void theNewestDayStoredForTheUploadedStocksIsUsed() {
        Object newest = em.createNativeQuery("SELECT MAX(trade_date) FROM (SELECT c.trade_date FROM broker_market_candles c JOIN tracked_stocks t "
            + "ON upper(t.symbol)=upper(c.symbol) AND t.user_id=1 AND t.institution_id=1 AND t.is_active=1 AND t.base_price>0 "
            + "WHERE upper(coalesce(c.candle_mode,''))='DAILY' AND c.close>0 AND c.volume>0 AND c.trade_date>='2026-11-20' GROUP BY c.trade_date HAVING count(DISTINCT c.symbol) >= 1100) z").getSingleResult();
        Map<String, Object> r = svc.qualify(1L, 1L, null);
        Assumptions.assumeFalse(Boolean.TRUE.equals(r.get("live_session")));
        assertEquals(String.valueOf(newest), r.get("qualification_date"));
    }

    @Test
    void aStockThatIsNotUploadedAndADayWithoutPricesSaySo() {
        assertTrue(String.valueOf(svc.check(1L, 1L, "NOSUCHSTOCK", null).get("message")).contains("not in your uploaded stocks"));
        assertTrue(String.valueOf(svc.qualify(1L, 1L, "2026-11-22").get("message")).contains("No daily prices are stored"), "a Sunday");
    }
}
