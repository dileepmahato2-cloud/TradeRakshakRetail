package com.traderakshak.controller;
import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.repository.UserRepository;
import com.traderakshak.service.AuditLog;
import com.traderakshak.service.UserAccessService;
import com.traderakshak.util.DateUtil;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.*;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import java.util.*;
@RestController @RequestMapping("/users") @RequiredArgsConstructor
@Tag(name="User Management", description="Admin user CRUD")
public class UsersController {
    private final UserRepository repo;
    private final PasswordEncoder encoder;
    private final UserAccessService access;
    private final AuditLog audit;

    @GetMapping @PreAuthorize("hasAnyRole('ADMIN','PLATFORM_ADMIN','SUPER_ADMIN','INSTITUTION_ADMIN')")
    public ResponseEntity<ApiResponse<List<User>>> list(@AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok(access.visibleTo(actor)));
    }

    @PostMapping @Transactional @PreAuthorize("hasAnyRole('ADMIN','PLATFORM_ADMIN','SUPER_ADMIN','INSTITUTION_ADMIN')")
    public ResponseEntity<ApiResponse<User>> save(@RequestBody SaveRequest req, @AuthenticationPrincipal User actor) {
        Optional<User> existing = repo.findByEmail(req.getEmail().toLowerCase());
        if (existing.isPresent())
            return ResponseEntity.ok(ApiResponse.ok("User updated.", apply(actor, existing.get().getId(), req)));
        String role = req.getRole() == null || req.getRole().isBlank() ? "free_trial" : User.normalizeRole(req.getRole());
        access.requireAssignable(actor, role);
        boolean typed = req.getPassword() != null && !req.getPassword().isBlank();
        String password = typed ? UserAccessService.checkPassword(req.getPassword()) : UserAccessService.temporaryPassword();
        long seq = repo.countAll() + 1;
        String trUserId = "TR-" + DateUtil.currentYear() + "-" + String.format("%06d", seq);
        User newUser = User.builder()
            .trUserId(trUserId).institutionId(access.instituteFor(actor, null, null)).name(req.getName())
            .email(req.getEmail().toLowerCase())
            .password(encoder.encode(password)).mustChangePassword(true)
            .role(role).userType(role).createdBy(actor.getId()).level(req.getLevel()).plan(req.getPlan())
            .segments(req.getSegments()).status(req.getStatus()).mobile(req.getMobile())
            .createdAt(DateUtil.now()).updatedAt(DateUtil.now()).build();
        newUser = repo.save(newUser);
        audit.user(actor, "USER_CREATED", newUser, Map.of("type", role, "id", trUserId));
        return ResponseEntity.ok(ApiResponse.ok("User created. TR ID: " + trUserId
            + (typed ? "" : ". Temporary password (shown once): " + password), newUser));
    }

    @PutMapping("/{id}") @Transactional @PreAuthorize("hasAnyRole('ADMIN','PLATFORM_ADMIN','SUPER_ADMIN','INSTITUTION_ADMIN')")
    public ResponseEntity<ApiResponse<User>> update(@PathVariable Long id, @RequestBody SaveRequest req,
                                                    @AuthenticationPrincipal User actor) {
        return ResponseEntity.ok(ApiResponse.ok("User updated.", apply(actor, id, req)));
    }

    private User apply(User actor, Long id, SaveRequest req) {
        User u = access.require(actor, id);
        String role = req.getRole() == null || req.getRole().isBlank() ? null : User.normalizeRole(req.getRole());
        if (role != null) access.requireAssignable(actor, role);
        access.requireSafeChange(actor, u, role, req.getStatus());
        if (role != null) { u.setRole(role); u.setUserType(role); }
        u.setName(req.getName()); u.setLevel(req.getLevel());
        u.setPlan(req.getPlan()); u.setStatus(req.getStatus()); u.setMobile(req.getMobile());
        u.setSegments(req.getSegments()); u.setPlanExpiry(req.getPlanExpiry()); u.setUpdatedAt(DateUtil.now());
        if (req.getPassword() != null && !req.getPassword().isBlank()) {
            u.setPassword(encoder.encode(UserAccessService.checkPassword(req.getPassword())));
            u.setMustChangePassword(true);
            audit.user(actor, "PASSWORD_RESET", u, null);
        }
        audit.user(actor, "USER_UPDATED", u, Map.of("type", String.valueOf(u.getUserType()), "status", String.valueOf(u.getStatus()), "plan", String.valueOf(u.getPlan())));
        return repo.save(u);
    }

    @GetMapping("/me")
    public ResponseEntity<ApiResponse<User>> me(@AuthenticationPrincipal User u) {
        return ResponseEntity.ok(ApiResponse.ok(u));
    }

    @PutMapping("/me")
    public ResponseEntity<ApiResponse<User>> updateMe(@RequestBody SaveRequest req, @AuthenticationPrincipal User u) {
        // The password has its own call, /auth/change-password, which asks for the current one.
        u.setName(req.getName()); u.setMobile(req.getMobile()); u.setUpdatedAt(DateUtil.now());
        return ResponseEntity.ok(ApiResponse.ok("Profile updated.", repo.save(u)));
    }

    @Data static class SaveRequest {
        private String name, email, password, role, level, plan, segments="EQ-INT,EQ-SWG", status="active", mobile, planExpiry;
    }
}
