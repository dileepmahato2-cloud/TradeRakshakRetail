package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.security.PermissionService;
import com.traderakshak.service.DataCentreService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The Data Warehouse business centres' own figures: overview, broker data, database maintenance and
 * the backup schedule. Reads need data_warehouse.view and writes data_warehouse.edit (endpoints.txt).
 * Maintenance is "Admin Only" in the brief, so its action is also held to the Super Admin here.
 */
@RestController
@RequestMapping("/data/centre")
@RequiredArgsConstructor
public class DataCentreController {

    private final DataCentreService centre;
    private final PermissionService permissions;

    @GetMapping("/overview")
    public ResponseEntity<ApiResponse<Map<String, Object>>> overview(@AuthenticationPrincipal User u,
                                                                     @RequestParam(defaultValue = "false") boolean refresh) {
        return run(u, "data_warehouse.view", false, () -> ApiResponse.ok(centre.overview(refresh)));
    }

    @GetMapping("/brokers")
    public ResponseEntity<ApiResponse<Map<String, Object>>> brokers(@AuthenticationPrincipal User u) {
        return run(u, "data_warehouse.view", false, () -> ApiResponse.ok(centre.brokers(u)));
    }

    @GetMapping("/history")
    public ResponseEntity<ApiResponse<Map<String, Object>>> history(@AuthenticationPrincipal User u,
                                                                    @RequestParam(required = false) String kind) {
        return run(u, "data_warehouse.view", false, () -> ApiResponse.ok(centre.history(kind)));
    }

    @GetMapping("/maintenance")
    public ResponseEntity<ApiResponse<Map<String, Object>>> maintenance(@AuthenticationPrincipal User u) {
        return run(u, "data_warehouse.view", true, () -> ApiResponse.ok(centre.maintenance()));
    }

    @PostMapping("/maintenance/optimise")
    public ResponseEntity<ApiResponse<Map<String, Object>>> optimise(@AuthenticationPrincipal User u) {
        return run(u, "data_warehouse.edit", true, () -> {
            Map<String, Object> m = centre.optimise(u);
            return ApiResponse.ok(String.valueOf(m.get("message")), m);
        });
    }

    @GetMapping("/backup-schedule")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> schedule(@AuthenticationPrincipal User u) {
        return run(u, "data_warehouse.view", false, () -> ApiResponse.ok(centre.schedule()));
    }

    @PutMapping("/backup-schedule")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> saveSchedule(@AuthenticationPrincipal User u, @RequestBody Map<String, Object> req) {
        return run(u, "data_warehouse.edit", false, () -> ApiResponse.ok("Backup schedule saved.", centre.saveSchedule(u, req)));
    }

    private <T> ResponseEntity<ApiResponse<T>> run(User u, String perm, boolean superAdminOnly, Supplier<ApiResponse<T>> body) {
        if (u == null || !permissions.can(u, perm))
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(ApiResponse.error("DC-403", "You do not have access to this part of the Data Warehouse."));
        if (superAdminOnly && !"SUPER_ADMIN".equals(PermissionService.roleOf(u)))
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(ApiResponse.error("DC-403", "Database maintenance is for the Super Admin only."));
        try {
            return ResponseEntity.ok(body.get());
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error("DC-001", e.getMessage()));
        }
    }
}
