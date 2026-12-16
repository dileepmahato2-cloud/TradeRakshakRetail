package com.traderakshak.service;

import com.traderakshak.util.DateUtil;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * During the market the newest stored close is used as "yesterday's". When yesterday is not stored
 * that close is of an older day, and a stock that crossed its base price days ago looks like one
 * crossing now: no list may come out of that (2026-12-14, prices stored only up to 4 December).
 */
class EligibleMissingDayTest {

    private final StockTrackerService tracker = mock(StockTrackerService.class);
    private final EntityManager em = mock(EntityManager.class, RETURNS_DEEP_STUBS);
    private final EligibleStockQualificationService svc = new EligibleStockQualificationService(em, tracker, new TechnicalIndicatorEngine());

    private Map<String, Object> live(LocalDate newest) {
        when(tracker.todaySessionStarted()).thenReturn(true);
        when(tracker.isTradingDay(any())).thenReturn(true);
        when(tracker.newestStoredSession()).thenReturn(newest.toString());
        when(em.createNativeQuery(anyString()).setParameter(anyInt(), any()).setParameter(anyInt(), any()).getResultList()).thenReturn(List.of());
        return svc.qualify(1L, 1L, null);
    }

    @Test
    void noLiveListWhenYesterdayIsNotStored() {
        LocalDate today = LocalDate.parse(DateUtil.today());
        Map<String, Object> r = live(today.minusDays(3));
        assertEquals(true, r.get("live_session"));
        assertEquals(today.minusDays(1).toString(), r.get("missing_day"));
        assertEquals(List.of(), r.get("stocks"));
        assertTrue(String.valueOf(r.get("message")).contains("Data page"));
        verify(tracker, never()).liveSessionBars(any(), any());
    }

    @Test
    void theLiveListIsJudgedWhenYesterdayIsStored() {
        Map<String, Object> r = live(LocalDate.parse(DateUtil.today()).minusDays(1));
        assertNull(r.get("missing_day"));
        verify(tracker).liveSessionBars(any(), any());
    }
}
