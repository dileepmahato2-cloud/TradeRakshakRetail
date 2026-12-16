package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.service.support.NotificationCenterService;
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

    @GetMapping
    public ResponseEntity<ApiResponse<Map<String, Object>>> mine(@RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "false") boolean unread,
                                                                @AuthenticationPrincipal User u) {
        return ResponseEntity.ok(ApiResponse.ok(notices.mine(u.getId(), page, unread)));
    }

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
