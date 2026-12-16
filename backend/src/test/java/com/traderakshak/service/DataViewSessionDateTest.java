package com.traderakshak.service;

import com.traderakshak.controller.TradingController;
import com.traderakshak.service.DataLagService.Scope;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Method;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** On the institute data view, paper trades are dated on the cut-off session, not today. */
class DataViewSessionDateTest {

    private static final DataLagService.Cutoff CUT = DataLagService.compute(Scope.INSTITUTE, 30, LocalDate.of(2026, 12, 15), true, true,
        d -> d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY);
    private static final DataView.Lagged VIEW = new DataView.Lagged(CUT, (s, d) -> Map.of());

    private static Object call(Object target, String name, Class<?>[] types, Object... args) throws Exception {
        Method m = findIn(target.getClass(), name, types);   // walks up past a Mockito subclass
        m.setAccessible(true);
        return m.invoke(target, args);
    }
    private static Method findIn(Class<?> c, String n, Class<?>[] t) throws NoSuchMethodException {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try { return k.getDeclaredMethod(n, t); } catch (NoSuchMethodException ignored) {}
        }
        throw new NoSuchMethodException(n);
    }

    @Test
    void paperOrdersTakeTheSessionOfTheirDelayedClose() throws Exception {
        TradingController c = mock(TradingController.class, CALLS_REAL_METHODS);
        Class<?>[] t = {Map.class};
        Map<String, Object> req = new HashMap<>();
        req.put("priceAsOf", "2026-11-13");
        req.put("signalAt", "2026-12-15 10:00:00");   // what a browser might send: ignored on the view

        DataView.within(VIEW, () -> {
            try {
                assertEquals("2026-11-13", call(c, "sessionDay", t, req));
                assertEquals("2026-11-13 15:30:00", call(c, "sessionTime", t, req));
                assertEquals(CUT.asOf().toString(), call(c, "sessionDay", t, (Object) null));   // today's P&L on the view
            } catch (Exception e) { throw new RuntimeException(e); }
            return null;
        });
        assertEquals(com.traderakshak.util.DateUtil.today(), call(c, "sessionDay", t, req), "platform: today");
    }

    @Test
    void timeExitNeverLooksPastTheJudgedSession() throws Exception {
        PositionMonitorService m = new PositionMonitorService(mock(AppConfigService.class), null, null, null,
            mock(MarketCalendarService.class), mock(DataLagService.class));
        EntityManager em = mock(EntityManager.class);
        Query q = mock(Query.class, RETURNS_SELF);
        when(q.getSingleResult()).thenReturn(0L);
        when(em.createNativeQuery(anyString())).thenReturn(q);
        ReflectionTestUtils.setField(m, "em", em);
        Class<?>[] t = {String.class, String.class, String.class};

        assertEquals(false, call(m, "isTimeExitDue", t, "volbreakout", "2026-11-10", "2026-11-13"));
        verify(em).createNativeQuery(contains("trade_date <= ?"));
        verify(q).setParameter(2, "2026-11-13");

        clearInvocations(em);
        assertEquals(false, call(m, "isTimeExitDue", t, "volbreakout", "2026-11-13", "2026-11-13"));
        verifyNoInteractions(em);   // same session: not due, nothing asked
    }
}
