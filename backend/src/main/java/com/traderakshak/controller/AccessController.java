package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.exception.TradeRakshakException;
import com.traderakshak.repository.UserRepository;
import com.traderakshak.security.PermissionService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/** The sidebar every login gets, and the Permissions screen. */
@RestController @RequestMapping("/access") @RequiredArgsConstructor
public class AccessController {

    private final PermissionService permissions;
    private final UserRepository users;
    private final com.traderakshak.security.AdminScreenFiles screenFiles;
    private final com.traderakshak.security.StrategyBuilderFlag strategyBuilder;
    private final com.traderakshak.service.brand.BrandService brand;

    @GetMapping("/me")
    public ResponseEntity<ApiResponse<Map<String, Object>>> me(@AuthenticationPrincipal User user, jakarta.servlet.http.HttpServletRequest request,
            jakarta.servlet.http.HttpServletResponse response) {
        screenFiles.pass(user, permissions.holdsAdminFunction(user), request, response);
        return ResponseEntity.ok(ApiResponse.ok(brand.applyTo(strategyBuilder.addTo(permissions.me(user)), user)));
    }

    @GetMapping("/catalogue")
    public ResponseEntity<ApiResponse<Map<String, Object>>> catalogue(@AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(permissions.catalogue(actor)));
    }

    public record RoleRequest(List<String> allowed) {}

    @PutMapping("/roles/{role}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> saveRole(@PathVariable String role, @RequestBody RoleRequest req,
                                                                     @AuthenticationPrincipal User actor) {
        // No list at all is a broken request, not "take everything away".
        if (req.allowed() == null) throw new TradeRakshakException("ACL-004", "The list of permissions is missing.");
        permissions.saveRole(actor, role, req.allowed());
        return ResponseEntity.ok(ApiResponse.ok("Permissions saved.", permissions.catalogue(actor)));
    }

    @GetMapping("/users")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> users() {
        return ResponseEntity.ok(ApiResponse.ok(permissions.users()));
    }

    @GetMapping("/users/{id}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> user(@PathVariable Long id) {
        return ResponseEntity.ok(ApiResponse.ok(permissions.user(find(id))));
    }

    public record UserRequest(Map<String, Boolean> overrides) {}

    @PutMapping("/users/{id}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> saveUser(@PathVariable Long id, @RequestBody UserRequest req,
                                                                     @AuthenticationPrincipal User actor) {
        if (req.overrides() == null) throw new TradeRakshakException("ACL-004", "The list of permissions is missing.");
        User target = find(id);
        permissions.saveUser(actor, target, req.overrides());
        return ResponseEntity.ok(ApiResponse.ok("Permissions saved.", permissions.user(target)));
    }

    @GetMapping("/refusals")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> refusals() {
        return ResponseEntity.ok(ApiResponse.ok(permissions.refusals()));
    }

    @DeleteMapping("/refusals")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> clearRefusals(@AuthenticationPrincipal User actor) {
        permissions.clearRefusals(actor);
        return ResponseEntity.ok(ApiResponse.ok("List cleared.", permissions.refusals()));
    }

    public record ModeRequest(String mode) {}

    @PutMapping("/mode")
    public ResponseEntity<ApiResponse<Map<String, Object>>> mode(@RequestBody ModeRequest req, @AuthenticationPrincipal User actor) {
        permissions.setMode(actor, req.mode());
        return ResponseEntity.ok(ApiResponse.ok("Saved.", permissions.catalogue(actor)));
    }

    private User find(Long id) {
        return users.findById(id).orElseThrow(() -> new TradeRakshakException("USR-404", "User not found."));
    }
}
