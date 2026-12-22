package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.repository.UserRepository;
import com.traderakshak.security.PasswordPolicy;
import com.traderakshak.security.PermissionService;
import com.traderakshak.service.TwoFactorService;
import com.traderakshak.service.UserAccessService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.*;

/**
 * Phase 3 screens: your own two-factor, employee templates, the institute ceiling and an Institute Admin's grants
 * to their own facilitators and students. Each action's permission is checked here as well as by endpoints.txt.
 */
@RestController
@RequiredArgsConstructor
public class SecurityAccessController {

    private final TwoFactorService twoFactor;
    private final PermissionService permissions;
    private final UserRepository users;
    private final UserAccessService access;

    // ── Your own two-factor ──────────────────────────────────────────────────

    @GetMapping("/security/two-factor")
    public ResponseEntity<ApiResponse<Map<String, Object>>> status(@AuthenticationPrincipal User me) {
        Map<String, Object> out = new LinkedHashMap<>(twoFactor.status(me));
        out.put("password_min_with_mfa", PasswordPolicy.MIN_WITH_MFA);
        out.put("password_min_without", PasswordPolicy.MIN_PASSWORD_ONLY);
        return ResponseEntity.ok(ApiResponse.ok(out));
    }

    /** Super Admin only: switch two-factor for the company. OFF = nobody is asked; PROMPT asks; ENFORCE requires. */
    @PutMapping("/security/two-factor/mode")
    public ResponseEntity<ApiResponse<Map<String, Object>>> mode(@RequestBody Map<String, String> body, @AuthenticationPrincipal User me) {
        String m = twoFactor.setMode(me, body.get("mode"));
        return ResponseEntity.ok(ApiResponse.ok("Two-factor is now: " + switch (m) { case "OFF" -> "Off"; case "PROMPT" -> "Ask"; default -> "Required"; } + ".", Map.of("mode", m)));
    }

    @PostMapping("/security/two-factor/setup")
    public ResponseEntity<ApiResponse<Map<String, Object>>> setup(@AuthenticationPrincipal User me) {
        return ResponseEntity.ok(ApiResponse.ok(twoFactor.begin(me)));
    }

    @PostMapping("/security/two-factor/confirm")
    public ResponseEntity<ApiResponse<Map<String, Object>>> confirm(@RequestBody Map<String, String> body, @AuthenticationPrincipal User me) {
        List<String> codes = twoFactor.confirm(me, body.get("code"));
        return ResponseEntity.ok(ApiResponse.ok("Two-factor is on.", Map.of("backup_codes", codes)));
    }

    @PostMapping("/security/two-factor/backup-codes")
    public ResponseEntity<ApiResponse<Map<String, Object>>> backupCodes(@RequestBody Map<String, String> body, @AuthenticationPrincipal User me) {
        return ResponseEntity.ok(ApiResponse.ok("New backup codes.", Map.of("backup_codes", twoFactor.regenerate(me, body.get("code")))));
    }

    @PostMapping("/security/two-factor/disable")
    public ResponseEntity<ApiResponse<Map<String, Object>>> disable(@RequestBody Map<String, String> body, @AuthenticationPrincipal User me) {
        User fresh = users.findById(me.getId()).orElseThrow();
        twoFactor.disable(me, body.get("password"), body.get("code"), fresh.getPassword());
        return ResponseEntity.ok(ApiResponse.ok("Two-factor is off.", Map.of()));
    }

    // ── Employee templates ───────────────────────────────────────────────────

    @GetMapping("/employee-templates")
    public ResponseEntity<ApiResponse<Map<String, Object>>> templates(@AuthenticationPrincipal User actor) {
        permissions.require(actor, "employee_templates.view", "GET", "/api/employee-templates");
        Map<String, Object> out = new LinkedHashMap<>(permissions.templates());
        out.put("can_edit", permissions.can(actor, "employee_templates.edit"));
        out.put("can_assign", permissions.can(actor, "employee_templates.assign"));
        return ResponseEntity.ok(ApiResponse.ok(out));
    }

    @PutMapping("/employee-templates/{code}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> saveTemplate(@PathVariable String code, @RequestBody Map<String, List<String>> body,
                                                                         @AuthenticationPrincipal User actor) {
        permissions.require(actor, "employee_templates.edit", "PUT", "/api/employee-templates/{code}");
        permissions.saveTemplate(actor, code, body.getOrDefault("permissions", List.of()));
        return ResponseEntity.ok(ApiResponse.ok("Template saved. Logins it was applied to keep their grants until it is applied again.", Map.of("code", code)));
    }

    @PostMapping("/employee-templates/{code}/apply/{userId}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> apply(@PathVariable String code, @PathVariable Long userId,
                                                                  @AuthenticationPrincipal User actor) {
        permissions.require(actor, "employee_templates.assign", "POST", "/api/employee-templates/{code}/apply/{userId}");
        User target = access.require(actor, userId);
        permissions.applyTemplate(actor, target, code);
        return ResponseEntity.ok(ApiResponse.ok("Template applied.", Map.of("code", code, "user_id", userId)));
    }

    // ── Institute ceiling ────────────────────────────────────────────────────

    @GetMapping("/institute-ceiling")
    public ResponseEntity<ApiResponse<Map<String, Object>>> ceiling(@RequestParam(required = false) Long institutionId,
                                                                    @AuthenticationPrincipal User actor) {
        permissions.require(actor, "institute_ceiling.view", "GET", "/api/institute-ceiling");
        Map<String, Object> out = new LinkedHashMap<>(permissions.ceiling(institutionId));
        out.put("can_edit", permissions.can(actor, "institute_ceiling.edit"));
        return ResponseEntity.ok(ApiResponse.ok(out));
    }

    @PutMapping("/institute-ceiling/{institutionId}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> saveCeiling(@PathVariable Long institutionId, @RequestBody Map<String, Object> body,
                                                                        @AuthenticationPrincipal User actor) {
        permissions.require(actor, "institute_ceiling.edit", "PUT", "/api/institute-ceiling/{institutionId}");
        boolean clear = Boolean.TRUE.equals(body.get("clear"));
        List<String> allowed = new ArrayList<>();
        if (body.get("allowed") instanceof List<?> l) for (Object o : l) allowed.add(String.valueOf(o));
        permissions.saveCeiling(actor, institutionId, allowed, clear);
        return ResponseEntity.ok(ApiResponse.ok(clear ? "Ceiling removed." : "Ceiling saved. It applies to every login of the institute at once.",
            Map.of("institution_id", institutionId)));
    }

    // ── An Institute Admin's grants to own facilitators and students ─────────

    @GetMapping("/institute/people/{id}/permissions")
    public ResponseEntity<ApiResponse<Map<String, Object>>> personPermissions(@PathVariable Long id, @AuthenticationPrincipal User actor) {
        User target = access.require(actor, id);
        Map<String, Object> out = new LinkedHashMap<>(permissions.user(target));
        out.put("ceiling", permissions.ceiling(target.getInstitutionId()).get("allowed"));
        out.put("mine", permissions.of(actor));
        return ResponseEntity.ok(ApiResponse.ok(out));
    }

    @PutMapping("/institute/people/{id}/permissions")
    public ResponseEntity<ApiResponse<Map<String, Object>>> savePersonPermissions(@PathVariable Long id, @RequestBody Map<String, Boolean> overrides,
                                                                                  @AuthenticationPrincipal User actor) {
        User target = access.require(actor, id);
        permissions.saveUserWithinInstitute(actor, target, overrides);
        return ResponseEntity.ok(ApiResponse.ok("Permissions saved.", Map.of("id", id)));
    }
}
