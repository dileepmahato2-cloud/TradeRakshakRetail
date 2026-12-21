package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.service.attention.AttentionAlertService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Attention Alerts. Two halves that must not be confused with each other.
 *
 * <p><b>/mine</b> is for every login and returns RESULTS ONLY - the stock, the rule's name, the
 * figure, the date. No threshold, no look-back, no basis, no scope: the rule is the platform's own
 * logic, and Phase 3B says a reader may use it and not read it.
 *
 * <p><b>/rules</b> is Super Admin only, twice over: this annotation, and a line in endpoints.txt
 * that the server checks on every request. A reader cannot reach it by changing the address.
 */
@RestController
@RequestMapping("/attention")
@RequiredArgsConstructor
@Tag(name = "Attention Alerts", description = "What a reader is shown after signing in, and the rules behind it")
public class AttentionAlertController {

    private final AttentionAlertService alerts;

    @Data
    public static class RuleChange {
        private Boolean enabled;
        private String severity;
        private String thresholdPct;
        private String periodDays;
        private String lossCount;
        private String basis;
        private String scope;
        private String scopeList;
        private String audienceRoles;
        private String message;
        private Boolean showThreshold;
        private Boolean runEod;
        private Boolean runHourly;

        /** Only the fields that were actually sent, so an absent field keeps its stored value. */
        Map<String, Object> changes() {
            Map<String, Object> m = new LinkedHashMap<>();
            if (enabled != null) m.put("enabled", enabled);
            if (severity != null) m.put("severity", severity);
            if (thresholdPct != null) m.put("threshold_pct", thresholdPct);
            if (periodDays != null) m.put("period_days", periodDays);
            if (lossCount != null) m.put("loss_count", lossCount);
            if (basis != null) m.put("basis", basis);
            if (scope != null) m.put("scope", scope);
            if (scopeList != null) m.put("scope_list", scopeList);
            if (audienceRoles != null) m.put("audience_roles", audienceRoles);
            if (message != null) m.put("message", message);
            if (showThreshold != null) m.put("show_threshold", showThreshold);
            if (runEod != null) m.put("run_eod", runEod);
            if (runHourly != null) m.put("run_hourly", runHourly);
            return m;
        }
    }

    @Data
    public static class Snooze { private int hours = 8; }

    @Data
    public static class Rollback { private int version; }

    // ── Every login ──────────────────────────────────────────────────────────

    @GetMapping("/mine")
    @Operation(summary = "This reader's open alerts: results only, never the rule behind them")
    public ResponseEntity<ApiResponse<Map<String, Object>>> mine(@AuthenticationPrincipal User u) {
        return ResponseEntity.ok(ApiResponse.ok(alerts.mine(u)));
    }

    @PostMapping("/mine/{id}/ack")
    @Operation(summary = "Mark one alert as seen")
    public ResponseEntity<ApiResponse<String>> ack(@PathVariable long id, @AuthenticationPrincipal User u) {
        alerts.acknowledge(u, id);
        return ResponseEntity.ok(ApiResponse.ok("Done.", String.valueOf(id)));
    }

    @PostMapping("/mine/snooze")
    @Operation(summary = "Put every open alert aside for a while, without marking any as seen")
    public ResponseEntity<ApiResponse<Integer>> snooze(@RequestBody(required = false) Snooze body,
                                                       @AuthenticationPrincipal User u) {
        return ResponseEntity.ok(ApiResponse.ok("Done.", alerts.snooze(u, body == null ? 8 : body.getHours())));
    }

    // ── Super Admin only ─────────────────────────────────────────────────────

    @GetMapping("/rules")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @Operation(summary = "The three rules as they stand")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> rules() {
        return ResponseEntity.ok(ApiResponse.ok(alerts.rules()));
    }

    @PutMapping("/rules/{key}")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @Operation(summary = "Change a rule; the version it replaces is kept")
    public ResponseEntity<ApiResponse<Map<String, Object>>> save(@PathVariable String key,
                                                                 @RequestBody RuleChange body,
                                                                 @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok("Saved.", alerts.saveRule(actor, key, body.changes())));
    }

    @GetMapping("/rules/{key}/history")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @Operation(summary = "Every version kept for one rule, newest first")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> history(@PathVariable String key) {
        return ResponseEntity.ok(ApiResponse.ok(alerts.history(key)));
    }

    @PostMapping("/rules/{key}/rollback")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @Operation(summary = "Put a rule back to one of its past versions")
    public ResponseEntity<ApiResponse<Map<String, Object>>> rollback(@PathVariable String key,
                                                                     @RequestBody Rollback body,
                                                                     @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok("Rolled back.", alerts.rollbackRule(actor, key, body.getVersion())));
    }

    @PostMapping("/run")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @Operation(summary = "Evaluate the rules now instead of waiting for the next scheduled run")
    public ResponseEntity<ApiResponse<Integer>> run() {
        return ResponseEntity.ok(ApiResponse.ok("Evaluated.", alerts.runNow(false)));
    }
}
