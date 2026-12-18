package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.service.registration.DemoBookingService;
import com.traderakshak.service.registration.RegistrationService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/** Super Admin's Registrations list (distributor applications) and the Enquiries and demos desk. */
@RestController
@RequestMapping("")
@RequiredArgsConstructor
public class RegistrationDeskController {

    private final RegistrationService registration;
    private final DemoBookingService demos;

    @GetMapping("/registration-desk")
    public ResponseEntity<ApiResponse<Map<String, Object>>> list(@RequestParam(required = false) String decision,
                                                                 @RequestParam(defaultValue = "1") int page, @AuthenticationPrincipal User u) {
        return ResponseEntity.ok(ApiResponse.ok(registration.list(u, decision, page)));
    }

    /** For the menu count; zero for a login that cannot see the list. */
    @GetMapping("/registration-desk/pending-count")
    public ResponseEntity<ApiResponse<Long>> pending(@AuthenticationPrincipal User u) {
        return ResponseEntity.ok(ApiResponse.ok(registration.pendingCount(u)));
    }

    @PostMapping("/registration-desk/{id}/approve")
    public ResponseEntity<ApiResponse<Map<String, Object>>> approve(@PathVariable long id, @AuthenticationPrincipal User u) {
        return ResponseEntity.ok(ApiResponse.ok(registration.decide(u, id, true, null)));
    }

    @PostMapping("/registration-desk/{id}/reject")
    public ResponseEntity<ApiResponse<Map<String, Object>>> reject(@PathVariable long id, @RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) {
        return ResponseEntity.ok(ApiResponse.ok(registration.decide(u, id, false, b.get("reason") == null ? null : String.valueOf(b.get("reason")))));
    }

    @GetMapping("/demo-desk")
    public ResponseEntity<ApiResponse<Map<String, Object>>> demos(@RequestParam(required = false) String status, @RequestParam(required = false) String q,
                                                                  @RequestParam(defaultValue = "1") int page, @AuthenticationPrincipal User u) {
        return ResponseEntity.ok(ApiResponse.ok(demos.desk(u, status, q, page)));
    }

    @GetMapping("/demo-desk/{id}/history")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> history(@PathVariable long id, @AuthenticationPrincipal User u) {
        return ResponseEntity.ok(ApiResponse.ok(demos.history(u, id)));
    }

    @PutMapping("/demo-desk/{id}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> update(@PathVariable long id, @RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) {
        return ResponseEntity.ok(ApiResponse.ok(demos.update(u, id, b)));
    }

    @ExceptionHandler(com.traderakshak.service.registration.DemoBookingService.SlotTaken.class)
    public ResponseEntity<Map<String, Object>> taken(com.traderakshak.service.registration.DemoBookingService.SlotTaken e) {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("success", false); body.put("error", "DEMO-TAKEN"); body.put("message", e.getMessage());
        return ResponseEntity.status(409).body(body);
    }

    @ExceptionHandler(RegistrationService.FieldErrors.class)
    public ResponseEntity<Map<String, Object>> fields(RegistrationService.FieldErrors e) {
        return SignupController.fieldErrors(e);
    }
}
