package com.traderakshak.service;

import com.traderakshak.entity.User;
import com.traderakshak.util.DateUtil;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.doReturn;

/**
 * 14 Dec 2026: the newest stored day was incomplete, so the RSI 45 screen stood on an older day and
 * still called itself today's. The market is made to look open whatever the clock says; every change
 * is rolled back.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {"spring.datasource.password=123456", "sync.enabled=false", "server.ssl.enabled=false"})
@Transactional
class TodayNotJudgedIT {

    @SpyBean StockTrackerService svc;
    @Autowired AutoStrategySourceService autoSource;
    @PersistenceContext EntityManager em;
    String today = DateUtil.today();

    @BeforeEach
    void anOpenMarketWithNothingStoredForToday() {
        doReturn(true).when(svc).todaySessionStarted();
        em.createNativeQuery("DELETE FROM broker_market_candles WHERE trade_date = ?1").setParameter(1, today).executeUpdate();
        em.createNativeQuery("DELETE FROM volbreakout_shortlist WHERE trade_date = ?1").setParameter(1, today).executeUpdate();
        em.createNativeQuery("DELETE FROM live_price_quotes").executeUpdate();
        Assumptions.assumeTrue(svc.newestStoredSession() != null);
    }

    void nothingIsCalledTodays(Map<String, Object> panel) {
        assertEquals(false, panel.get("live_session"));
        assertNotEquals(today, panel.get("evaluating_session"));
        assertEquals(List.of(), panel.get("top10"));
        assertEquals(panel.get("today_not_judged"), panel.get("message"));

        Map<String, Object> freeze = svc.finalizeVolumeBreakoutDay(1L, 1L, StockTrackerService.STRATEGY_VOLUME, null);
        assertEquals(false, freeze.get("success"));
        assertEquals(today, freeze.get("trade_date"));
        assertEquals(false, freeze.get("prices_are_current"));
        assertEquals(0L, ((Number) em.createNativeQuery("SELECT COUNT(*) FROM volbreakout_shortlist WHERE trade_date = ?1")
            .setParameter(1, today).getSingleResult()).longValue(), "nothing is stored under today's date");

        User u = new User();
        u.setId(1L);
        u.setInstitutionId(1L);
        Map<String, Object> auto = autoSource.resolve(u, AutoStrategySourceService.RSI45_VOLUME);
        assertEquals(List.of(), auto.get("symbols"), "no order is placed from an older day's list");
        assertEquals(panel.get("today_not_judged"), auto.get("message"));
    }

    @Test
    void anIncompleteNewestDay() {
        // One stock's candle on a later trading day makes that day the newest stored, and incomplete.
        java.time.LocalDate d = java.time.LocalDate.parse(today).minusDays(1);
        while (!svc.isTradingDay(d)) d = d.minusDays(1);
        String partial = d.toString();
        em.createNativeQuery("DELETE FROM broker_market_candles WHERE trade_date >= ?1 AND UPPER(COALESCE(candle_mode,''))='DAILY' "
            + "AND id <> (SELECT MIN(id) FROM broker_market_candles WHERE trade_date = ?1 AND UPPER(COALESCE(candle_mode,''))='DAILY')").setParameter(1, partial).executeUpdate();
        Assumptions.assumeTrue(partial.equals(svc.newestStoredSession()), "the last trading day has at least one stored candle");

        Map<String, Object> panel = svc.getVolumeBreakoutCurrent(1L, 1L, 0, false, Boolean.FALSE);
        assertEquals(partial, panel.get("missing_day"));
        assertTrue(String.valueOf(panel.get("message")).contains(partial));
        nothingIsCalledTodays(panel);
    }

    @Test
    void noLivePrices() {
        Map<String, Object> panel = svc.getVolumeBreakoutCurrent(1L, 1L, 0, false, Boolean.FALSE);
        assertNotNull(panel.get("today_not_judged"));
        nothingIsCalledTodays(panel);
    }

    @Test
    void outsideMarketHoursTheStoredDayIsShownAsItself() {
        doReturn(false).when(svc).todaySessionStarted();
        Map<String, Object> panel = svc.getVolumeBreakoutCurrent(1L, 1L, 0, false, Boolean.FALSE);
        assertNull(panel.get("today_not_judged"));
        assertEquals(panel.get("as_of"), panel.get("evaluating_session"));
        assertNotNull(panel.get("entry_funnel"));
    }
}
