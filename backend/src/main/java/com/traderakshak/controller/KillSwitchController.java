package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.security.AccessGuard;
import com.traderakshak.security.PermissionService;
import com.traderakshak.service.KillSwitchService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * POST /trading/kill-switch (design v5 section 17). Anyone may stop their OWN real trading. Stopping
 * all trading, one broker or one connection needs kill_switch.edit and an operator login; that check
 * is enforced even while access control only watches, because it guards real money.
 */
@RestController
@RequiredArgsConstructor
public class KillSwitchController {

    private final KillSwitchService kill;
    private final PermissionService permissions;
    private final JdbcTemplate jdbc;

    @GetMapping("/trading/kill-switch")
    public ResponseEntity<ApiResponse<Map<String, Object>>> status(@AuthenticationPrincipal User u) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mine", kill.personal(u.getId()).orElse(null));
        // What stops this login's orders right now, whatever the broker (the broker-wide switches show
        // only once a broker is chosen, so they are listed for operators below).
        out.put("blocked", kill.blockedFor(u.getId(), null, null).orElse(null));
        boolean view = permissions.can(u, "kill_switch.view") && AccessGuard.operator(u);
        out.put("canView", view);
        out.put("canEdit", mayRunPlatformSwitch(u));
        if (view) {
            out.put("live", kill.live());
            out.put("history", kill.history(100));
            out.put("brokers", jdbc.queryForList("SELECT code, name FROM broker ORDER BY name"));
            out.put("connections", jdbc.queryForList(
                "SELECT c.id, c.broker_name, c.broker_label, c.client_id, u.name AS user_name, c.is_active "
                    + "FROM broker_credentials c LEFT JOIN users u ON u.id = c.user_id ORDER BY c.id"));
        }
        return ResponseEntity.ok(ApiResponse.ok(out));
    }

    @PostMapping("/trading/kill-switch")
    public ResponseEntity<ApiResponse<Map<String, Object>>> on(@AuthenticationPrincipal User u, @RequestBody Map<String, Object> req) {
        String scope = Objects.toString(req.get("scope"), "").toUpperCase();
        String target = Objects.toString(req.get("target"), null);
        if ("USER".equals(scope)) target = u.getId().toString();          // a person stops only themselves
        else if (!mayRunPlatformSwitch(u)) return refused();
        try {
            return ResponseEntity.ok(ApiResponse.ok("Switched on. Real orders it covers are refused from now.",
                kill.switchOn(u, scope, target, Objects.toString(req.get("reason"), ""))));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error("KILL-001", e.getMessage()));
        }
    }

    @PostMapping("/trading/kill-switch/{id}/off")
    public ResponseEntity<ApiResponse<Map<String, Object>>> off(@AuthenticationPrincipal User u, @PathVariable long id,
                                                               @RequestBody(required = false) Map<String, Object> req) {
        Map<String, Object> row = kill.liveRow(id).orElse(null);
        if (row == null) return ResponseEntity.badRequest().body(ApiResponse.error("KILL-002", "That switch is not on."));
        boolean own = "USER".equals(row.get("scope")) && u.getId().toString().equals(row.get("target"));
        if (!own && !mayRunPlatformSwitch(u)) return refused();
        kill.switchOff(u, id, req == null ? null : Objects.toString(req.get("note"), null));
        return ResponseEntity.ok(ApiResponse.ok("Switched off.", Map.of("id", id)));
    }

    private boolean mayRunPlatformSwitch(User u) {
        return AccessGuard.operator(u) && permissions.can(u, "kill_switch.edit");
    }

    private static <T> ResponseEntity<ApiResponse<T>> refused() {
        return ResponseEntity.status(403).body(ApiResponse.error("KILL-403", "Only the Super Admin can stop trading for others."));
    }
}
