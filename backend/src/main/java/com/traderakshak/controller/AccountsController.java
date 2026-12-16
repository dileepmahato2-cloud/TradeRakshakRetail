package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.security.AccessGuard;
import com.traderakshak.security.PermissionService;
import com.traderakshak.service.AccountStatusService;
import com.traderakshak.service.TwoFactorService;
import com.traderakshak.service.UserAccessService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/** Accounts and status (design v5, section 4). Who may manage whom is {@link AccessGuard}; the action needs accounts.*. */
@RestController
@RequestMapping("/accounts")
@RequiredArgsConstructor
public class AccountsController {

    private final AccountStatusService accounts;
    private final PermissionService permissions;
    private final TwoFactorService twoFactor;
    private final UserAccessService access;

    @GetMapping
    public ResponseEntity<ApiResponse<Map<String, Object>>> list(@RequestParam(required = false) String status,
                                                                 @RequestParam(required = false) String q,
                                                                 @AuthenticationPrincipal User actor) {
        permissions.require(actor, "accounts.view", "GET", "/api/accounts");
        return ResponseEntity.ok(ApiResponse.ok(Map.of(
            "rows", accounts.list(actor, status, q),
            "statuses", AccountStatusService.STATUSES,
            "restore_days", AccountStatusService.RESTORE_DAYS,
            "can_edit", permissions.can(actor, "accounts.edit"),
            "can_delete", permissions.can(actor, "accounts.delete"))));
    }

    @GetMapping("/{id}/history")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> history(@PathVariable Long id, @AuthenticationPrincipal User actor) {
        permissions.require(actor, "accounts.view", "GET", "/api/accounts/{id}/history");
        return ResponseEntity.ok(ApiResponse.ok(accounts.history(actor, id)));
    }

    @PostMapping("/{id}/status")
    public ResponseEntity<ApiResponse<Map<String, Object>>> status(@PathVariable Long id, @RequestBody Map<String, String> body,
                                                                   @AuthenticationPrincipal User actor) {
        permissions.require(actor, "accounts.edit", "POST", "/api/accounts/{id}/status");
        return ResponseEntity.ok(ApiResponse.ok("Status changed.", accounts.change(actor, id, body.get("status"), body.get("reason"))));
    }

    @PostMapping("/{id}/unlock")
    public ResponseEntity<ApiResponse<Map<String, Object>>> unlock(@PathVariable Long id, @RequestBody Map<String, String> body,
                                                                   @AuthenticationPrincipal User actor) {
        permissions.require(actor, "accounts.edit", "POST", "/api/accounts/{id}/unlock");
        return ResponseEntity.ok(ApiResponse.ok("Unlocked.", accounts.unlock(actor, id, body.get("reason"))));
    }

    @PostMapping("/{id}/delete")
    public ResponseEntity<ApiResponse<Map<String, Object>>> delete(@PathVariable Long id, @RequestBody Map<String, String> body,
                                                                   @AuthenticationPrincipal User actor) {
        permissions.require(actor, "accounts.delete", "POST", "/api/accounts/{id}/delete");
        return ResponseEntity.ok(ApiResponse.ok("Deleted. It can be restored for " + AccountStatusService.RESTORE_DAYS + " days.",
            accounts.delete(actor, id, body.get("reason"))));
    }

    @PostMapping("/{id}/restore")
    public ResponseEntity<ApiResponse<Map<String, Object>>> restore(@PathVariable Long id, @RequestBody Map<String, String> body,
                                                                    @AuthenticationPrincipal User actor) {
        permissions.require(actor, "accounts.delete", "POST", "/api/accounts/{id}/restore");
        return ResponseEntity.ok(ApiResponse.ok("Restored.", accounts.restore(actor, id, body.get("reason"))));
    }

    /** Lost phone: clears the login's two-factor so it is set up again at next sign-in. */
    @PostMapping("/{id}/reset-two-factor")
    public ResponseEntity<ApiResponse<Map<String, Object>>> resetTwoFactor(@PathVariable Long id, @RequestBody Map<String, String> body,
                                                                           @AuthenticationPrincipal User actor) {
        permissions.require(actor, "accounts.edit", "POST", "/api/accounts/{id}/reset-two-factor");
        User target = access.require(actor, id);
        if (actor.getId().equals(target.getId())) throw AccessGuard.denied();
        twoFactor.reset(actor, target, AccountStatusService.requireReason(body.get("reason")));
        return ResponseEntity.ok(ApiResponse.ok("Two-factor cleared; it is set up again at next sign-in.", Map.of("id", id)));
    }
}
