package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.security.AccessGuard;
import com.traderakshak.security.PermissionService;
import com.traderakshak.service.support.NotificationCenterService;
import com.traderakshak.service.support.NotificationDeliveryService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** Phase 6 notification centre: each login reads and clears only its own notices. */
@RestController
@RequestMapping("/notification-center")
@RequiredArgsConstructor
public class NotificationCenterController {

    private final NotificationCenterService notices;
    private final NotificationDeliveryService delivery;
    private final PermissionService permissions;

    @GetMapping
    public ResponseEntity<ApiResponse<Map<String, Object>>> mine(@RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "false") boolean unread,
                                                                @RequestParam(required = false) String category, @AuthenticationPrincipal User u) {
        return ResponseEntity.ok(ApiResponse.ok(notices.mine(u.getId(), page, unread, category)));
    }

    /** Category by channel, and quiet hours (design 12.2). Security is shown but cannot be switched off. */
    @GetMapping("/prefs")
    public ResponseEntity<ApiResponse<Map<String, Object>>> prefs(@AuthenticationPrincipal User u) {
        Map<String, Object> out = new java.util.LinkedHashMap<>(delivery.prefs(u.getId()));
        out.put("canSeeDelivery", mayReadDelivery(u));
        return ResponseEntity.ok(ApiResponse.ok(out));
    }

    @PutMapping("/prefs")
    public ResponseEntity<ApiResponse<Map<String, Object>>> savePrefs(@RequestBody Map<String, Object> req, @AuthenticationPrincipal User u) {
        delivery.savePrefs(u.getId(), u.getInstitutionId(), req);
        return ResponseEntity.ok(ApiResponse.ok("Saved.", delivery.prefs(u.getId())));
    }

    /** Every email and SMS attempt. Holds names and subjects, so it is checked here even while access control only watches. */
    @GetMapping("/delivery")
    public ResponseEntity<ApiResponse<Map<String, Object>>> deliveryLog(@RequestParam(defaultValue = "1") int page, @RequestParam(required = false) String status,
                                                                       @RequestParam(required = false) String channel, @AuthenticationPrincipal User u) {
        if (!mayReadDelivery(u)) return ResponseEntity.status(403).body(ApiResponse.error("NOTIFY-403", "The delivery log is for administrators."));
        return ResponseEntity.ok(ApiResponse.ok(delivery.deliveryLog(page, status, channel)));
    }

    private boolean mayReadDelivery(User u) { return AccessGuard.operator(u) && permissions.can(u, "notification_delivery.view"); }

    @GetMapping("/unread-count")
    public ResponseEntity<ApiResponse<Map<String, Object>>> unread(@AuthenticationPrincipal User u) { return ResponseEntity.ok(ApiResponse.ok(Map.of("unread", notices.unread(u.getId())))); }

    @PostMapping("/{id}/read")
    public ResponseEntity<ApiResponse<Map<String, Object>>> read(@PathVariable long id, @AuthenticationPrincipal User u) {
        notices.read(u.getId(), id);
        return ResponseEntity.ok(ApiResponse.ok(Map.of("unread", notices.unread(u.getId()))));
    }

    @PostMapping("/read-all")
    public ResponseEntity<ApiResponse<Map<String, Object>>> readAll(@AuthenticationPrincipal User u) {
        int n = notices.readAll(u.getId());
        return ResponseEntity.ok(ApiResponse.ok(n + " marked read.", Map.of("unread", 0)));
    }
}
