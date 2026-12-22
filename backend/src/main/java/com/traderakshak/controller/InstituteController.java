package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.service.InstitutePeopleService;
import com.traderakshak.service.InstitutePeopleService.Institute;
import com.traderakshak.service.InstitutePeopleService.Kind;
import com.traderakshak.service.InstitutePeopleService.Person;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * An institute's own people. Facilitators and students have separate addresses because each has its
 * own permissions (access/endpoints.txt).
 */
@RestController @RequiredArgsConstructor
public class InstituteController {

    private final InstitutePeopleService people;

    public record Status(boolean active) {}
    public record Mapping(List<Long> studentIds, Long facilitatorId) {}

    private static <T> ResponseEntity<ApiResponse<T>> ok(T data) { return ResponseEntity.ok(ApiResponse.ok(data)); }
    private static ResponseEntity<ApiResponse<Void>> done(String text) { return ResponseEntity.ok(ApiResponse.ok(text, null)); }

    // ── Facilitators ─────────────────────────────────────────────────────────

    @GetMapping("/institute/facilitators")
    public ResponseEntity<ApiResponse<Map<String, Object>>> facilitators(@AuthenticationPrincipal User actor, @RequestParam(required = false) String search,
            @RequestParam(required = false) String status, @RequestParam(defaultValue = "0") int page) {
        return ok(people.page(actor, Kind.FACILITATOR, search, status, null, page));
    }

    @PostMapping("/institute/facilitators")
    public ResponseEntity<ApiResponse<Map<String, Object>>> addFacilitator(@AuthenticationPrincipal User actor, @RequestBody Person p) { return ok(people.create(actor, Kind.FACILITATOR, p)); }

    @PutMapping("/institute/facilitators/{id}")
    public ResponseEntity<ApiResponse<Void>> editFacilitator(@AuthenticationPrincipal User actor, @PathVariable Long id, @RequestBody Person p) {
        people.update(actor, Kind.FACILITATOR, id, p);
        return done("Saved.");
    }

    @PutMapping("/institute/facilitators/{id}/status")
    public ResponseEntity<ApiResponse<Void>> facilitatorStatus(@AuthenticationPrincipal User actor, @PathVariable Long id, @RequestBody Status s) {
        people.setActive(actor, Kind.FACILITATOR, id, s.active());
        return done("Saved.");
    }

    @PostMapping("/institute/facilitators/{id}/reset-password")
    public ResponseEntity<ApiResponse<Map<String, Object>>> resetFacilitator(@AuthenticationPrincipal User actor, @PathVariable Long id) { return ok(people.resetPassword(actor, Kind.FACILITATOR, id)); }

    @PostMapping("/institute/facilitators/bulk")
    public ResponseEntity<ApiResponse<Map<String, Object>>> uploadFacilitators(@AuthenticationPrincipal User actor, @RequestParam("file") MultipartFile file) throws IOException {
        return ok(people.upload(actor, Kind.FACILITATOR, file.getOriginalFilename(), file.getBytes()));
    }

    @GetMapping("/institute/facilitators/template")
    public ResponseEntity<byte[]> facilitatorTemplate() { return template(Kind.FACILITATOR); }

    // ── Students ─────────────────────────────────────────────────────────────

    @GetMapping("/institute/students")
    public ResponseEntity<ApiResponse<Map<String, Object>>> students(@AuthenticationPrincipal User actor, @RequestParam(required = false) String search,
            @RequestParam(required = false) String status, @RequestParam(required = false) String facilitator, @RequestParam(defaultValue = "0") int page) {
        return ok(people.page(actor, Kind.STUDENT, search, status, facilitator, page));
    }

    @PostMapping("/institute/students")
    public ResponseEntity<ApiResponse<Map<String, Object>>> addStudent(@AuthenticationPrincipal User actor, @RequestBody Person p) { return ok(people.create(actor, Kind.STUDENT, p)); }

    @PutMapping("/institute/students/{id}")
    public ResponseEntity<ApiResponse<Void>> editStudent(@AuthenticationPrincipal User actor, @PathVariable Long id, @RequestBody Person p) {
        people.update(actor, Kind.STUDENT, id, p);
        return done("Saved.");
    }

    @PutMapping("/institute/students/{id}/status")
    public ResponseEntity<ApiResponse<Void>> studentStatus(@AuthenticationPrincipal User actor, @PathVariable Long id, @RequestBody Status s) {
        people.setActive(actor, Kind.STUDENT, id, s.active());
        return done("Saved.");
    }

    @PostMapping("/institute/students/{id}/reset-password")
    public ResponseEntity<ApiResponse<Map<String, Object>>> resetStudent(@AuthenticationPrincipal User actor, @PathVariable Long id) { return ok(people.resetPassword(actor, Kind.STUDENT, id)); }

    @PostMapping("/institute/students/bulk")
    public ResponseEntity<ApiResponse<Map<String, Object>>> uploadStudents(@AuthenticationPrincipal User actor, @RequestParam("file") MultipartFile file) throws IOException {
        return ok(people.upload(actor, Kind.STUDENT, file.getOriginalFilename(), file.getBytes()));
    }

    @GetMapping("/institute/students/template")
    public ResponseEntity<byte[]> studentTemplate() { return template(Kind.STUDENT); }

    private static ResponseEntity<byte[]> template(Kind kind) {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.parseMediaType("text/csv"));
        h.setContentDisposition(ContentDisposition.attachment().filename((kind == Kind.STUDENT ? "students" : "facilitators") + "_template.csv").build());
        return ResponseEntity.ok().headers(h).body(InstitutePeopleService.template(kind).getBytes(StandardCharsets.UTF_8));
    }

    // ── Mapping ──────────────────────────────────────────────────────────────

    @GetMapping("/institute/mapping")
    public ResponseEntity<ApiResponse<Map<String, Object>>> mapping(@AuthenticationPrincipal User actor, @RequestParam(required = false) String search,
            @RequestParam(required = false) String status, @RequestParam(required = false) String facilitator, @RequestParam(defaultValue = "0") int page) {
        return ok(people.page(actor, Kind.STUDENT, search, status, facilitator, page));
    }

    @PutMapping("/institute/mapping")
    public ResponseEntity<ApiResponse<Integer>> map(@AuthenticationPrincipal User actor, @RequestBody Mapping m) { return ok(people.map(actor, m.studentIds(), m.facilitatorId())); }

    @GetMapping("/institute/mapping/history")
    public ResponseEntity<ApiResponse<Map<String, Object>>> history(@AuthenticationPrincipal User actor, @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") int page) { return ok(people.history(actor, search, page)); }

    /** For the facilitator who is signed in. */
    @GetMapping("/facilitator/students")
    public ResponseEntity<ApiResponse<Map<String, Object>>> mine(@AuthenticationPrincipal User actor, @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") int page) { return ok(people.mine(actor, search, page)); }

    // ── Institutes, for administrators ───────────────────────────────────────

    @GetMapping("/institutes")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> institutes() { return ok(people.institutes()); }

    @PostMapping("/institutes")
    public ResponseEntity<ApiResponse<Long>> addInstitute(@AuthenticationPrincipal User actor, @RequestBody Institute i) { return ok(people.saveInstitute(actor, null, i)); }

    /** A manager login; password optional (blank: one is made and shown once). */
    public record NewManager(String name, String email, String mobile, String password) {}
    public record NewPassword(String password) {}

    @PostMapping("/institutes/{id}/managers")
    public ResponseEntity<ApiResponse<Map<String, Object>>> addManager(@AuthenticationPrincipal User actor, @PathVariable long id, @RequestBody NewManager m) {
        return ok(people.addManager(actor, id, new Person(m.name(), m.email(), m.mobile(), null, null), m.password()));
    }

    @PostMapping("/institutes/{id}/managers/{userId}/password")
    public ResponseEntity<ApiResponse<Map<String, Object>>> setManagerPassword(@AuthenticationPrincipal User actor, @PathVariable long id, @PathVariable Long userId,
            @RequestBody(required = false) NewPassword p) {
        return ok(people.setManagerPassword(actor, id, userId, p == null ? null : p.password()));
    }

    @PutMapping("/institutes/{id}")
    public ResponseEntity<ApiResponse<Long>> editInstitute(@AuthenticationPrincipal User actor, @PathVariable Long id, @RequestBody Institute i) { return ok(people.saveInstitute(actor, id, i)); }
}
