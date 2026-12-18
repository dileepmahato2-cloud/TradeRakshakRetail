package com.traderakshak.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.entity.User;
import com.traderakshak.service.DataLagService.Scope;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Under the institute data view the shared price reads return nothing newer than the cut-off and never
 * reach a live source; with no view they are untouched.
 */
class DataViewPriceTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 15);
    private static final DataLagService.Cutoff CUT = DataLagService.compute(Scope.INSTITUTE, 30, TODAY, true, true,
        d -> d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY);

    /** A candle table with a row every day up to today; answers like the SQL: last close on or before the day. */
    private static Map<String, DataView.Close> table(Collection<String> symbols, LocalDate day) {
        Map<String, DataView.Close> out = new HashMap<>();
        LocalDate last = day.isAfter(TODAY) ? TODAY : day;
        for (String s : symbols) out.put(s, new DataView.Close(100 + last.getDayOfMonth(), last.toString()));
        return out;
    }

    private final List<LocalDate> asked = new ArrayList<>();
    private final DataView.Lagged view = new DataView.Lagged(CUT, (s, d) -> { asked.add(d); return table(s, d); });

    private static StockTrackerService tracker() {
        // No EntityManager is set: any database or live read under the view would throw.
        return new StockTrackerService(mock(TechnicalIndicatorEngine.class), mock(MarketCalendarService.class), new ObjectMapper(),
            mock(BlockingHttpService.class), mock(DhanBrokerService.class), mock(PlatformTransactionManager.class),
            mock(AppConfigService.class), mock(LivePriceBroadcaster.class), mock(StockUploadHistoryService.class));
    }

    @Test
    void cutOffIsMoreThanThirtyDaysBack() {
        assertEquals(LocalDate.of(2026, 11, 14), CUT.cutOff());
    }

    @Test
    void trackerPriceReadsNeverPassTheCutOff() {
        StockTrackerService t = tracker();
        List<String> syms = List.of("RELIANCE", "tcs-eq", "INFY.NS");
        DataView.within(view, () -> {
            var points = t.executablePricePoints(syms);
            assertEquals(Set.of("RELIANCE", "TCS", "INFY"), points.keySet());
            points.values().forEach(p -> {
                assertFalse(LocalDate.parse(p.asOf()).isAfter(CUT.cutOff()), p.toString());
                assertEquals("DELAYED_CLOSE", p.source());
            });
            var batch = t.resolveCurrentPricesBatch(syms, 5L);
            assertEquals(points.get("RELIANCE").price(), batch.get("RELIANCE"));
            assertEquals(batch, t.executablePrices(syms));
            return null;
        });
        assertFalse(asked.isEmpty());
        asked.forEach(d -> assertEquals(CUT.cutOff(), d, "the delayed read must be bounded by the cut-off"));
        assertTrue(DataView.current().isEmpty());
    }

    @Test
    void journalClosesAreCutAtTheCutOffAndNotStoredAsLive() {
        JournalMarketService m = new JournalMarketService(null, tracker(), null, null);
        EntityManager em = mock(EntityManager.class);
        Query q = mock(Query.class, RETURNS_SELF);
        when(q.getResultList()).thenReturn(List.of());
        when(em.createNativeQuery(anyString())).thenReturn(q);
        ReflectionTestUtils.setField(m, "em", em);

        DataView.within(view, () -> m.closes(List.of("RELIANCE"), TODAY.minusDays(90), TODAY));
        verify(q, atLeastOnce()).setParameter("t", CUT.cutOff().toString());
        verify(q, never()).setParameter("t", TODAY.toString());

        clearInvocations(em);
        DataView.within(view, () -> { m.recordLive(Map.of("RELIANCE", 1.0), TODAY); return null; });
        verifyNoInteractions(em);

        clearInvocations(q);
        m.closes(List.of("RELIANCE"), TODAY.minusDays(90), TODAY);   // platform / job: up to today
        verify(q, atLeastOnce()).setParameter("t", TODAY.toString());
    }

    @Test
    void theDelayedCloseQueryIsBoundedAndParameterised() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DataLagService s = new DataLagService(mock(AppConfigService.class), mock(MarketCalendarService.class), jdbc);
        s.closesOnOrBefore(List.of("reliance", " TCS "), CUT.cutOff());
        var sql = org.mockito.ArgumentCaptor.forClass(String.class);
        var args = org.mockito.ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).query(sql.capture(), any(RowCallbackHandler.class), args.capture());
        assertTrue(sql.getValue().contains("trade_date <= ?"));
        assertTrue(sql.getValue().contains("IN (?,?)"));
        assertTrue(sql.getValue().contains("DAILY"));
        assertFalse(sql.getValue().toUpperCase().contains("RELIANCE"), "symbols are bound, never spliced");
        assertEquals(List.of("RELIANCE", "TCS", CUT.cutOff().minusDays(DataLagService.CLOSE_LOOKBACK_DAYS).toString(), CUT.cutOff().toString()),
            Arrays.asList(args.getValue()));
    }

    @Test
    void platformHasNoViewAndInstituteAlwaysDoes() {
        DataLagService s = new DataLagService(mock(AppConfigService.class), mock(MarketCalendarService.class), null);
        for (String t : List.of("super_admin", "platform_admin", "paid_subscriber"))
            assertNull(s.laggedView(user(t, 1)), t);
        for (String t : List.of("institution_admin", "trainer", "paid_subscriber"))
            assertEquals(Scope.INSTITUTE, s.laggedView(user(t, 5)).cutoff().scope(), t);
        assertEquals(Scope.INSTITUTE, DataLagService.scopeOf("STUDENT", 5L));
        assertEquals(Scope.INSTITUTE, DataLagService.scopeOf("RETAIL", 9L));
        assertEquals(Scope.PLATFORM, DataLagService.scopeOf("RETAIL", 1L));
        assertEquals(Scope.PLATFORM, DataLagService.scopeOf("SUPER_ADMIN", 5L));
    }

    private static User user(String type, long institute) {
        User u = User.builder().userType(type).role(type).institutionId(institute).status("active").build();
        u.setId(3L);
        return u;
    }
}
