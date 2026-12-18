package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.service.AuditLog;
import com.traderakshak.service.registration.BotCheck;
import com.traderakshak.service.registration.DemoBookingService;
import com.traderakshak.service.registration.PreAccountMessages;
import com.traderakshak.service.registration.RegistrationService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The sign-in page's Register and Book a demo forms. No login: every step is held to the person
 * check, the per-address limits and the code rules in the services.
 */
@RestController
@RequestMapping("/auth")
@RequiredArgsConstructor
public class SignupController {

    private final RegistrationService registration;
    private final DemoBookingService demos;
    private final BotCheck bot;
    private final PreAccountMessages messages;

    @GetMapping("/signup/options")
    public ResponseEntity<ApiResponse<Map<String, Object>>> options() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("open", registration.open());
        out.put("demo", messages.demo());
        out.put("kinds", List.of("RETAIL", "DISTRIBUTOR"));
        return ResponseEntity.ok(ApiResponse.ok(out));
    }

    @GetMapping("/challenge")
    public ResponseEntity<ApiResponse<Map<String, Object>>> challenge(HttpServletRequest r) {
        bot.limit("challenge", AuditLog.ip(r), 60, java.time.Duration.ofHours(1));
        return ResponseEntity.ok(ApiResponse.ok(bot.challenge()));
    }

    @PostMapping("/signup/start")
    public ResponseEntity<ApiResponse<Map<String, Object>>> start(@RequestBody Map<String, Object> b, HttpServletRequest r) {
        return ok(registration.start(b, AuditLog.ip(r)));
    }

    @PostMapping("/signup/resend")
    public ResponseEntity<ApiResponse<Map<String, Object>>> resend(@RequestBody Map<String, Object> b, HttpServletRequest r) {
        return ok(registration.resend(s(b.get("token")), s(b.get("channel")), AuditLog.ip(r)));
    }

    @PostMapping("/signup/verify")
    public ResponseEntity<ApiResponse<Map<String, Object>>> verify(@RequestBody Map<String, Object> b, HttpServletRequest r) {
        return ok(registration.verify(s(b.get("token")), s(b.get("channel")), s(b.get("code")), AuditLog.ip(r)));
    }

    @PostMapping("/signup/complete")
    public ResponseEntity<ApiResponse<Map<String, Object>>> complete(@RequestBody Map<String, Object> b, HttpServletRequest r) {
        return ok(registration.complete(s(b.get("token")), s(b.get("password")), AuditLog.ip(r)));
    }

    @GetMapping("/demo/slots")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> slots() {
        return ResponseEntity.ok(ApiResponse.ok(demos.slots()));
    }

    @PostMapping("/demo/start")
    public ResponseEntity<ApiResponse<Map<String, Object>>> demoStart(@RequestBody Map<String, Object> b, HttpServletRequest r) {
        return ok(demos.start(b, AuditLog.ip(r)));
    }

    @PostMapping("/demo/resend")
    public ResponseEntity<ApiResponse<Map<String, Object>>> demoResend(@RequestBody Map<String, Object> b, HttpServletRequest r) {
        return ok(demos.resend(s(b.get("token")), AuditLog.ip(r)));
    }

    @PostMapping("/demo/confirm")
    public ResponseEntity<ApiResponse<Map<String, Object>>> demoConfirm(@RequestBody Map<String, Object> b, HttpServletRequest r) {
        return ok(demos.confirm(s(b.get("token")), s(b.get("code")), AuditLog.ip(r)));
    }

    @PostMapping("/demo/manage/start")
    public ResponseEntity<ApiResponse<Map<String, Object>>> manageStart(@RequestBody Map<String, Object> b, HttpServletRequest r) {
        return ok(demos.manageStart(b, AuditLog.ip(r)));
    }

    @PostMapping("/demo/manage/verify")
    public ResponseEntity<ApiResponse<Map<String, Object>>> manageVerify(@RequestBody Map<String, Object> b, HttpServletRequest r) {
        return ok(demos.manageVerify(s(b.get("token")), s(b.get("code")), AuditLog.ip(r)));
    }

    @PostMapping("/demo/manage/reschedule")
    public ResponseEntity<ApiResponse<Map<String, Object>>> reschedule(@RequestBody Map<String, Object> b, HttpServletRequest r) {
        return ok(demos.reschedule(s(b.get("token")), b.get("slot"), AuditLog.ip(r)));
    }

    @PostMapping("/demo/manage/cancel")
    public ResponseEntity<ApiResponse<Map<String, Object>>> cancel(@RequestBody Map<String, Object> b, HttpServletRequest r) {
        return ok(demos.cancel(s(b.get("token")), AuditLog.ip(r)));
    }

    @ExceptionHandler(com.traderakshak.service.registration.DemoBookingService.SlotTaken.class)
    public ResponseEntity<Map<String, Object>> taken(com.traderakshak.service.registration.DemoBookingService.SlotTaken e) {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("success", false); body.put("error", "DEMO-TAKEN"); body.put("message", e.getMessage());
        return ResponseEntity.status(409).body(body);
    }

    @ExceptionHandler(RegistrationService.FieldErrors.class)
    public ResponseEntity<Map<String, Object>> fields(RegistrationService.FieldErrors e) {
        return fieldErrors(e);
    }

    static ResponseEntity<Map<String, Object>> fieldErrors(RegistrationService.FieldErrors e) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", false);
        body.put("error", "VAL-001");
        body.put("message", e.fields().size() == 1 ? e.fields().values().iterator().next() : "Please correct the marked fields.");
        body.put("fieldErrors", e.fields());
        return ResponseEntity.badRequest().body(body);
    }

    private static ResponseEntity<ApiResponse<Map<String, Object>>> ok(Map<String, Object> m) { return ResponseEntity.ok(ApiResponse.ok(m)); }
    private static String s(Object o) { return o == null ? "" : String.valueOf(o); }
}
