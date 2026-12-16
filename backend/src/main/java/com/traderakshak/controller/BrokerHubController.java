package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.service.BrokerHubService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.*;

/**
 * Broker connections, generic (design v5, section 8). Responses never carry a secret: secret fields come back as
 * "stored / not stored" only. The trade function stays off; nothing here orders or suggests a trade.
 */
@RestController
@RequestMapping("/broker-hub")
@RequiredArgsConstructor
public class BrokerHubController {

    private final BrokerHubService hub;
    private final ObjectProvider<BrokerController> dhan;
    private final JdbcTemplate jdbc;

    @GetMapping
    public ResponseEntity<ApiResponse<Map<String, Object>>> overview(@AuthenticationPrincipal User u) {
        return ResponseEntity.ok(ApiResponse.ok(Map.of("brokers", hub.catalogue(), "connections", hub.mine(u))));
    }

    @PostMapping("/connections")
    public ResponseEntity<ApiResponse<Map<String, Object>>> create(@RequestBody Map<String, Object> body, @AuthenticationPrincipal User u) {
        return ResponseEntity.ok(ApiResponse.ok("Saved. Run Test to check it.",
            hub.create(u, str(body.get("broker")), str(body.get("label")), strings(body.get("values")))));
    }

    @PutMapping("/connections/{id}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> update(@PathVariable long id, @RequestBody Map<String, Object> body, @AuthenticationPrincipal User u) {
        hub.updateValues(u, id, str(body.get("label")), strings(body.get("values")));
        return ResponseEntity.ok(ApiResponse.ok("Saved.", Map.of("id", id)));
    }

    @PutMapping("/connections/{id}/secrets/{field}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> replaceSecret(@PathVariable long id, @PathVariable String field,
                                                                          @RequestBody Map<String, String> body, @AuthenticationPrincipal User u) {
        hub.replaceSecret(u, id, field, body.get("value"));
        return ResponseEntity.ok(ApiResponse.ok("Replaced. The old value is gone.", Map.of("id", id, "field", field)));
    }

    @PutMapping("/connections/{id}/static-ip")
    public ResponseEntity<ApiResponse<Map<String, Object>>> staticIp(@PathVariable long id, @RequestBody Map<String, String> body, @AuthenticationPrincipal User u) {
        hub.setStaticIp(u, id, body.get("static_ip"));
        return ResponseEntity.ok(ApiResponse.ok("Saved.", Map.of("id", id)));
    }

    /** Dhan: runs the existing Dhan check. Others: checks the details are complete (no adapter yet). */
    @PostMapping("/connections/{id}/test")
    public ResponseEntity<ApiResponse<Map<String, Object>>> test(@PathVariable long id, @AuthenticationPrincipal User u) {
        Long credential = hub.legacyCredential(u, id);
        if (credential == null) return ResponseEntity.ok(ApiResponse.ok(hub.testConnectOnly(u, id)));
        ResponseEntity<ApiResponse<Map<String, Object>>> r = dhan.getObject().verifyBroker(credential, u);
        boolean ok = r.getBody() != null && r.getBody().isSuccess();
        String msg = r.getBody() == null ? "No answer from the Dhan check." : r.getBody().getMessage();
        LocalDateTime expires = jdbc.queryForList("SELECT token_expiry FROM broker_credentials WHERE id = ?", String.class, credential)
            .stream().filter(Objects::nonNull).filter(s -> s.matches("^\\d{4}-\\d{2}-\\d{2}.*")).findFirst()
            .map(s -> LocalDateTime.parse(s.replace(' ', 'T').substring(0, 19))).orElse(null);
        hub.recordTest(id, ok ? "OK" : "FAILED", msg, expires);
        return ResponseEntity.ok(ApiResponse.ok(Map.of("ok", ok, "message", msg == null ? "" : msg, "health", ok ? "OK" : "FAILED")));
    }

    @DeleteMapping("/connections/{id}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> remove(@PathVariable long id, @AuthenticationPrincipal User u) {
        hub.remove(u, id);
        return ResponseEntity.ok(ApiResponse.ok("Removed. Its secrets were deleted.", Map.of("id", id)));
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }

    private static Map<String, String> strings(Object o) {
        Map<String, String> out = new LinkedHashMap<>();
        if (o instanceof Map<?, ?> m) m.forEach((k, v) -> out.put(String.valueOf(k), v == null ? null : String.valueOf(v)));
        return out;
    }
}
