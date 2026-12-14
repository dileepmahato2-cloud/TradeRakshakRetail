package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.service.AuditLog;
import com.traderakshak.service.LoginActivityService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** Who signed in, and what administrators and institutes did. */
@RestController @RequiredArgsConstructor
public class ActivityController {

    private final LoginActivityService logins;
    private final AuditLog audit;

    @GetMapping("/login-activity")
    public ResponseEntity<ApiResponse<Map<String, Object>>> logins(@AuthenticationPrincipal User actor,
            @RequestParam(required = false) String from, @RequestParam(required = false) String to,
            @RequestParam(required = false) String result, @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") int page) {
        return ResponseEntity.ok(ApiResponse.ok(logins.page(actor, from, to, result, search, page)));
    }

    @GetMapping("/audit-log")
    public ResponseEntity<ApiResponse<Map<String, Object>>> audit(
            @RequestParam(required = false) String from, @RequestParam(required = false) String to,
            @RequestParam(required = false) String action, @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") int page) {
        return ResponseEntity.ok(ApiResponse.ok(audit.page(from, to, action, search, page)));
    }
}
