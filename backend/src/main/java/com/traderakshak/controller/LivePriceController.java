package com.traderakshak.controller;

import com.traderakshak.util.UserMessage;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.security.JwtService;
import com.traderakshak.service.DataLagService;
import com.traderakshak.service.LivePriceBroadcaster;
import com.traderakshak.service.DhanLivePriceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Collection;
import java.util.Map;

/**
 * Live prices. Institute logins never receive them (SEBI 30-day rule, design v5 15.4): the scope
 * comes from the account through {@link DataLagService} and is checked here, on the server.
 */
@RestController
@RequestMapping("/live-prices")
@RequiredArgsConstructor
@Slf4j
public class LivePriceController {

    private final DhanLivePriceService livePriceService;
    private final LivePriceBroadcaster broadcaster;
    private final JwtService jwtService;
    private final com.traderakshak.security.SessionService sessions;
    private final UserDetailsService userDetailsService;

    /**
     * Live streams may use at most 90% of the server's connections (at least 100 kept back), so
     * ordinary requests always find room. Measured 2026-12-22 at 2 GB sizing (3,000 connections):
     * with no cap, person 3,000's stream took the last connection and 99.9% of everyone's page
     * requests were refused. Over the cap the stream is refused with 503; the page works without
     * live prices and the browser tries again later.
     */
    @org.springframework.beans.factory.annotation.Value("${server.tomcat.max-connections:10000}")
    private int maxConnections = 10000;
    private volatile long lastBusyLog;

    static int streamCap(int maxConnections) {
        return Math.max(1, maxConnections - Math.max(100, maxConnections / 10));
    }

    @GetMapping("/status")
    public ResponseEntity<ApiResponse<Map<String, Object>>> status(@AuthenticationPrincipal User user) {
        DataLagService.requireLive(user);
        return ResponseEntity.ok(ApiResponse.ok(livePriceService.status()));
    }

    @GetMapping("/quotes")
    public ResponseEntity<ApiResponse<Collection<Map<String, Object>>>> quotes(@AuthenticationPrincipal User user) {
        DataLagService.requireLive(user);
        return ResponseEntity.ok(ApiResponse.ok(livePriceService.latestQuotes()));
    }

    @PostMapping("/restart")
    public ResponseEntity<ApiResponse<Map<String, Object>>> restart() {
        livePriceService.restart();
        return ResponseEntity.ok(ApiResponse.ok("Live price service reconnecting.", livePriceService.status()));
    }

    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> stream(@RequestParam("token") String token) {
        UserDetails viewer = acceptedViewer(token);
        if (viewer == null) {
            // EventSource clients send Accept: text/event-stream, so the JSON error body
            // produced by GlobalExceptionHandler cannot be negotiated and turns a stale
            // token into a 500. Answer with a bare 401 so the client re-authenticates.
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        if (!(viewer instanceof User u) || DataLagService.scopeOf(u) == DataLagService.Scope.INSTITUTE) {
            // Bare 403 for the same reason. The browser does not open the stream for these logins.
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        int cap = streamCap(maxConnections);
        if (broadcaster.clientCount() >= cap) {
            long now = System.currentTimeMillis();
            if (now - lastBusyLog > 60_000) {
                lastBusyLog = now;
                log.warn("[LivePrices] {} live streams open, the limit for {} connections. New viewers get pages without "
                    + "live prices until one closes; a bigger server raises the limit.", cap, maxConnections);
            }
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header("Retry-After", "60").build();
        }
        return ResponseEntity.ok(broadcaster.register());
    }

    /** The login behind a valid stream token, or null. */
    private UserDetails acceptedViewer(String token) {
        try {
            String username = jwtService.extractUsername(token);
            var userDetails = userDetailsService.loadUserByUsername(username);
            return sessions.accepts(token, userDetails) ? userDetails : null;
        } catch (Exception e) {
            log.debug("Live price stream token rejected: {}", UserMessage.of(e));
            return null;
        }
    }
}
