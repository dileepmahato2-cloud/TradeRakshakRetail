package com.traderakshak.security;

import com.traderakshak.entity.User;
import com.traderakshak.service.AppConfigService;
import com.traderakshak.service.DataLagService;
import com.traderakshak.service.DataView;
import com.traderakshak.service.MarketCalendarService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * The data view is decided from the signed-in account on the server: institute logins read the 30-day
 * view (and are logged), platform logins read live, and nothing in the request can switch between them.
 */
class DataViewInterceptorTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final DataLagService dataLag = new DataLagService(mock(AppConfigService.class), mock(MarketCalendarService.class), jdbc);
    private final DataViewInterceptor interceptor = new DataViewInterceptor(new InstituteDataRules(), dataLag);

    /** A handler in our own package, as the controllers are. */
    public void handler() {}

    @AfterEach
    void tidy() { SecurityContextHolder.clearContext(); DataView.close(); }

    private static User user(String type, long institute) {
        User u = User.builder().userType(type).role(type).institutionId(institute).status("active").build();
        u.setId(11L);
        return u;
    }

    private MockHttpServletRequest request(String method, String address, User who) {
        MockHttpServletRequest r = new MockHttpServletRequest(method, address);
        r.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, address);
        if (who != null)
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(who, null, List.of()));
        return r;
    }

    private HandlerMethod handlerMethod() throws Exception {
        return new HandlerMethod(this, getClass().getMethod("handler"));
    }

    @Test
    void instituteReadsTheThirtyDayViewAndIsLogged() throws Exception {
        User student = user("paid_subscriber", 5);
        MockHttpServletRequest req = request("GET", "/api/trading/positions/open", student);
        assertTrue(interceptor.preHandle(req, new MockHttpServletResponse(), handlerMethod()));

        DataView.Lagged view = DataView.current().orElseThrow();
        assertEquals(DataLagService.Scope.INSTITUTE, view.cutoff().scope());
        assertTrue(view.cutoff().lagDays() >= 30);
        assertFalse(view.cutoff().cutOff().isAfter(LocalDate.now().minusDays(30)));
        verify(jdbc).update(startsWith("INSERT INTO data_use_log"), eq(11L), eq(5L), any(), eq("pnl.positions"), eq(30), any());

        interceptor.afterCompletion(req, new MockHttpServletResponse(), handlerMethod(), null);
        assertTrue(DataView.current().isEmpty(), "the view must not outlive the request");
    }

    @Test
    void anAddressWithoutMarketDataIsNotLogged() throws Exception {
        interceptor.preHandle(request("GET", "/api/profile", user("trainer", 5)), new MockHttpServletResponse(), handlerMethod());
        assertTrue(DataView.current().isPresent());
        verifyNoInteractions(jdbc);
    }

    @Test
    void anUnlistedMarketScreenIsRefusedToInstituteScope() throws Exception {
        for (String a : List.of("/api/tracker/**", "/api/option-strikes", "/api/strategy-builder/scan", "/api/sr/indices")) {
            MockHttpServletRequest req = request("GET", a, user("institution_admin", 5));
            assertThrows(AccessDeniedException.class, () -> interceptor.preHandle(req, new MockHttpServletResponse(), handlerMethod()), a);
        }
        verifyNoInteractions(jdbc);
    }

    @Test
    void headersAndParametersCannotChangeTheScope() throws Exception {
        User student = user("paid_subscriber", 5);
        MockHttpServletRequest req = request("GET", "/api/journal/v2", student);
        req.addHeader("X-Data-Scope", "PLATFORM");
        req.addHeader("X-Institution-Id", "1");
        req.addHeader("X-Lag-Days", "0");
        req.setParameter("scope", "platform");
        req.setParameter("lag_days", "0");
        req.setParameter("institutionId", "1");
        interceptor.preHandle(req, new MockHttpServletResponse(), handlerMethod());
        assertEquals(DataLagService.Scope.INSTITUTE, DataView.current().orElseThrow().cutoff().scope());

        DataView.close();
        SecurityContextHolder.clearContext();
        MockHttpServletRequest unlisted = request("GET", "/api/tracker/**", student);
        unlisted.addHeader("X-Data-Scope", "PLATFORM");
        unlisted.setParameter("scope", "platform");
        assertThrows(AccessDeniedException.class, () -> interceptor.preHandle(unlisted, new MockHttpServletResponse(), handlerMethod()));
    }

    @Test
    void platformReadsLiveWhateverTheRequestClaims() throws Exception {
        for (User u : List.of(user("paid_subscriber", 1), user("super_admin", 1), user("platform_admin", 1))) {
            MockHttpServletRequest req = request("GET", "/api/tracker/**", u);
            req.addHeader("X-Data-Scope", "INSTITUTE");
            req.setParameter("scope", "institute");
            assertTrue(interceptor.preHandle(req, new MockHttpServletResponse(), handlerMethod()));
            assertTrue(DataView.current().isEmpty(), u.getUserType());
            SecurityContextHolder.clearContext();
        }
        verifyNoInteractions(jdbc);
    }

    @Test
    void aPublicAddressWithNoLoginOpensNothing() throws Exception {
        assertTrue(interceptor.preHandle(request("POST", "/api/auth/login", null), new MockHttpServletResponse(), handlerMethod()));
        assertTrue(DataView.current().isEmpty());
    }

    @Test
    void aViewLeftOnAPooledThreadIsDropped() throws Exception {
        DataView.open(new DataView.Lagged(dataLag.cutoff(DataLagService.Scope.INSTITUTE), (s, d) -> java.util.Map.of()));
        interceptor.preHandle(request("GET", "/api/tracker/**", user("paid_subscriber", 1)), new MockHttpServletResponse(), handlerMethod());
        assertTrue(DataView.current().isEmpty());
    }
}
