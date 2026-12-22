package com.traderakshak.controller;

import com.traderakshak.entity.User;
import com.traderakshak.security.JwtService;
import com.traderakshak.security.SessionService;
import com.traderakshak.service.DhanLivePriceService;
import com.traderakshak.service.LivePriceBroadcaster;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Live streams leave room for ordinary requests (load test 2026-12-22: no cap meant 99.9% refused at 3,000). */
class LivePriceStreamCapTest {

    private final LivePriceBroadcaster broadcaster = mock(LivePriceBroadcaster.class);
    private final JwtService jwt = mock(JwtService.class);
    private final SessionService sessions = mock(SessionService.class);
    private final UserDetailsService users = mock(UserDetailsService.class);
    private final LivePriceController controller =
        new LivePriceController(mock(DhanLivePriceService.class), broadcaster, jwt, sessions, users);

    @Test
    void capKeepsTenPercentAndAtLeastAHundredConnections() {
        assertEquals(2700, LivePriceController.streamCap(3000));    // 2 GB server
        assertEquals(7200, LivePriceController.streamCap(8000));    // 4 GB
        assertEquals(900, LivePriceController.streamCap(1000));     // the 100 floor
        assertEquals(1, LivePriceController.streamCap(50));
    }

    @Test
    void overTheCapTheStreamIsRefusedWithRetryAfterAndNotRegistered() {
        User u = mock(User.class);
        when(u.getRoleCode()).thenReturn("SUPER_ADMIN");
        when(jwt.extractUsername("t")).thenReturn("a");
        when(users.loadUserByUsername("a")).thenReturn(u);
        when(sessions.accepts(eq("t"), any())).thenReturn(true);
        ReflectionTestUtils.setField(controller, "maxConnections", 3000);
        SseEmitter emitter = new SseEmitter();
        when(broadcaster.register()).thenReturn(emitter);

        when(broadcaster.clientCount()).thenReturn(2699);
        assertSame(emitter, controller.stream("t").getBody());

        when(broadcaster.clientCount()).thenReturn(2700);
        var refused = controller.stream("t");
        assertEquals(503, refused.getStatusCode().value());
        assertEquals("60", refused.getHeaders().getFirst("Retry-After"));
        verify(broadcaster, times(1)).register();
    }
}
