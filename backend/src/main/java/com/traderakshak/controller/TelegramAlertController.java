package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.security.PermissionService;
import com.traderakshak.service.TelegramAlertService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Telegram alerts settings and actions. Super Admin only: telegram_alerts.edit (endpoints.txt) AND the
 * SUPER_ADMIN role, checked here even while access control only watches, because these post to a
 * public channel in the platform's name.
 */
@RestController
@RequestMapping("/admin/telegram-alerts")
@RequiredArgsConstructor
public class TelegramAlertController {

    private final TelegramAlertService telegram;
    private final PermissionService permissions;

    @GetMapping
    public ResponseEntity<ApiResponse<Map<String, Object>>> get(@AuthenticationPrincipal User u) {
        return guarded(u, () -> {
            Map<String, Object> out = new LinkedHashMap<>(telegram.settings());
            out.put("history", telegram.history(100));
            out.put("institute_channels", telegram.instituteChannels(null));
            return ApiResponse.ok(out);
        });
    }

    @PutMapping
    public ResponseEntity<ApiResponse<Map<String, Object>>> save(@AuthenticationPrincipal User u, @RequestBody Map<String, Object> req) {
        return guarded(u, () -> ApiResponse.ok("Saved.", telegram.save(u, req)));
    }

    @PostMapping("/disconnect")
    public ResponseEntity<ApiResponse<Map<String, Object>>> disconnect(@AuthenticationPrincipal User u) {
        return guarded(u, () -> ApiResponse.ok("Disconnected. The bot token was removed and both schedules switched off.", telegram.disconnect(u)));
    }

    @PostMapping("/preview")
    public ResponseEntity<ApiResponse<Map<String, Object>>> preview(@AuthenticationPrincipal User u, @RequestBody(required = false) Map<String, Object> req) {
        Map<String, Object> r = req == null ? Map.of() : req;
        return guarded(u, () -> ApiResponse.ok(telegram.preview(Objects.toString(r.get("opening_note"), ""), Objects.toString(r.get("kind"), "daily"))));
    }

    @PostMapping("/test")
    public ResponseEntity<ApiResponse<Map<String, Object>>> test(@AuthenticationPrincipal User u, @RequestBody(required = false) Map<String, Object> req) {
        boolean fail = req != null && Boolean.TRUE.equals(req.get("simulate_failure"));
        return guarded(u, () -> { Map<String, Object> m = telegram.sendTest(u, fail); return ApiResponse.ok(Objects.toString(m.get("message")), m); });
    }

    @PostMapping("/run-daily")
    public ResponseEntity<ApiResponse<Map<String, Object>>> runDaily(@AuthenticationPrincipal User u) {
        return guarded(u, () -> { Map<String, Object> m = telegram.runDaily(u); return ApiResponse.ok(Objects.toString(m.get("message")), m); });
    }

    @PostMapping("/run-weekly")
    public ResponseEntity<ApiResponse<Map<String, Object>>> runWeekly(@AuthenticationPrincipal User u) {
        return guarded(u, () -> { Map<String, Object> m = telegram.runWeekly(u); return ApiResponse.ok(Objects.toString(m.get("message")), m); });
    }

    @PutMapping("/live")
    public ResponseEntity<ApiResponse<Map<String, Object>>> live(@AuthenticationPrincipal User u, @RequestBody Map<String, Object> req) {
        boolean on = Boolean.TRUE.equals(req.get("on"));
        return guarded(u, () -> ApiResponse.ok(on ? "Live sending is on: posts now go to Telegram." : "Live sending is off: posts are demo posts in the outbox.", telegram.setLive(u, on)));
    }

    @PutMapping("/institute-channels/{instituteId}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> saveChannel(@AuthenticationPrincipal User u, @PathVariable long instituteId, @RequestBody Map<String, Object> req) {
        return guarded(u, () -> ApiResponse.ok("Institute channel saved.", Map.of("institute_channels", telegram.saveInstituteChannel(u, instituteId, req))));
    }

    @DeleteMapping("/institute-channels/{instituteId}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> removeChannel(@AuthenticationPrincipal User u, @PathVariable long instituteId) {
        return guarded(u, () -> ApiResponse.ok("Institute channel removed.", Map.of("institute_channels", telegram.removeInstituteChannel(u, instituteId))));
    }

    private ResponseEntity<ApiResponse<Map<String, Object>>> guarded(User u, Supplier<ApiResponse<Map<String, Object>>> body) {
        if (u == null || !"SUPER_ADMIN".equals(PermissionService.roleOf(u)) || !permissions.can(u, "telegram_alerts.edit"))
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(ApiResponse.error("TG-403", "Telegram alerts are for the Super Admin only."));
        try {
            return ResponseEntity.ok(body.get());
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error("TG-001", e.getMessage()));
        }
    }
}
