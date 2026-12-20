package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.service.platform.PlatformConfigService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.*;

/**
 * Markets and segments (System Settings, phase 3A). Both reading and changing are administrator
 * work: the Scanner does not call this at all - it learns its segments from /api/rules/meta, which
 * reads the same table. Changing is narrowed again to Super Admin, and the service writes every
 * change to the audit log.
 *
 * <p>The read returns disabled markets too, each with its note, so a screen can say WHY a market is
 * not available rather than leaving a gap.
 */
@RestController
@RequestMapping("/platform")
@RequiredArgsConstructor
@Tag(name = "Platform configuration", description = "Which markets and segments this platform works in")
public class PlatformConfigController {

    private final PlatformConfigService platform;

    @Data
    public static class ExchangeChange {
        private boolean enabled;
        private String note;
    }

    @Data
    public static class SegmentChange {
        private Boolean enabled;
        private Boolean scansReady;
        private String note;
    }

    @GetMapping("/markets")
    @Operation(summary = "Every market and segment, enabled or not, with the reason when not")
    public ResponseEntity<ApiResponse<Map<String, Object>>> markets() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("exchanges", platform.exchanges());
        out.put("segments", platform.segments());
        out.put("enabled_segments", platform.segmentCodes());
        return ResponseEntity.ok(ApiResponse.ok(out));
    }

    @PutMapping("/markets/{code}")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @Operation(summary = "Switch a market on or off")
    public ResponseEntity<ApiResponse<String>> setExchange(@PathVariable String code,
                                                           @RequestBody ExchangeChange body,
                                                           @AuthenticationPrincipal User actor) {
        platform.setExchangeEnabled(actor, code, body.isEnabled(), body.getNote());
        return ResponseEntity.ok(ApiResponse.ok("Saved.", code));
    }

    @PutMapping("/markets/{exchange}/segments/{code}")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @Operation(summary = "Switch a segment on or off, or mark whether scans can run in it")
    public ResponseEntity<ApiResponse<String>> setSegment(@PathVariable String exchange,
                                                          @PathVariable String code,
                                                          @RequestBody SegmentChange body,
                                                          @AuthenticationPrincipal User actor) {
        platform.setSegment(actor, exchange, code, body.getEnabled(), body.getScansReady(), body.getNote());
        return ResponseEntity.ok(ApiResponse.ok("Saved.", exchange + " " + code));
    }
}
