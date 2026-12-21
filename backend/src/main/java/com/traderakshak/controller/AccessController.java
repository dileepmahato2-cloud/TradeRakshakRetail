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
    private final com.traderakshak.security.DeveloperPreviewFlag devPreview;
    private final com.traderakshak.service.brand.BrandService brand;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final com.traderakshak.service.AuditLog audit;

    @GetMapping("/me")
    public ResponseEntity<ApiResponse<Map<String, Object>>> me(@AuthenticationPrincipal User user, jakarta.servlet.http.HttpServletRequest request,
            jakarta.servlet.http.HttpServletResponse response) {
        screenFiles.pass(user, permissions.holdsAdminFunction(user), request, response);
        // devPreview merges into the feature map strategyBuilder put there; it must run after it.
        return ResponseEntity.ok(ApiResponse.ok(
            brand.applyTo(devPreview.addTo(strategyBuilder.addTo(permissions.me(user)), user), user)));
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

    /** The institutes a platform login is limited to (design v5 section 3); empty means not limited, except brand staff. */
    @GetMapping("/users/{id}/institutes")
    public ResponseEntity<ApiResponse<Map<String, Object>>> institutes(@PathVariable Long id) {
        User target = find(id);
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("assigned", brand.assigned(target.getId()));
        out.put("institutes", jdbc.queryForList("SELECT id, name FROM institutions WHERE id <> 1 ORDER BY name"));
        out.put("platformLogin", target.getInstitutionId() == null || target.getInstitutionId() == 1L);
        return ResponseEntity.ok(ApiResponse.ok(out));
    }

    public record InstitutesRequest(List<Long> ids) {}

    /** Super Admin only: whoever is limited must not be able to lift their own limit. */
    @PutMapping("/users/{id}/institutes")
    public ResponseEntity<ApiResponse<Map<String, Object>>> saveInstitutes(@PathVariable Long id, @RequestBody InstitutesRequest req,
                                                                           @AuthenticationPrincipal User actor) {
        if (!"SUPER_ADMIN".equals(PermissionService.roleOf(actor))) throw com.traderakshak.security.AccessGuard.denied();
        if (req.ids() == null) throw new TradeRakshakException("ACL-004", "The list of institutes is missing.");
        User target = find(id);
        if (target.getInstitutionId() != null && target.getInstitutionId() != 1L)
            throw new TradeRakshakException("ACL-020", "Only platform logins are assigned institutes; an institute's own people already belong to it.");
        java.util.Set<Long> wanted = new java.util.LinkedHashSet<>(req.ids());
        wanted.remove(1L);
        Integer known = wanted.isEmpty() ? 0 : jdbc.queryForObject("SELECT COUNT(*) FROM institutions WHERE id = ANY(?)", Integer.class,
            (Object) wanted.toArray(new Long[0]));
        if (known == null || known != wanted.size()) throw new TradeRakshakException("ACL-021", "One of those institutes does not exist.");
        jdbc.update("DELETE FROM acl_user_institutes WHERE user_id = ?", target.getId());
        for (Long inst : wanted) jdbc.update("INSERT INTO acl_user_institutes (user_id, institution_id, granted_by) VALUES (?,?,?)", target.getId(), inst, actor.getId());
        audit.record(actor, "USER_INSTITUTES_SET", "user", target.getId(), target.getName(), null, Map.of("institutes", wanted));
        return institutes(id);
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
