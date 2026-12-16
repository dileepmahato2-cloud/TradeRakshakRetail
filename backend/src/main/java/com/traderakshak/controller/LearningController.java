package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.service.learning.FeeRecordService;
import com.traderakshak.service.learning.LearningService;
import com.traderakshak.service.support.SupportException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.util.*;

/** Phase 7 learning and fee records. Who may see or change what is decided in the services for every call. */
@RestController
@RequestMapping("/learning")
@RequiredArgsConstructor
public class LearningController {

    private final LearningService learning;
    private final FeeRecordService fees;

    private static <T> ResponseEntity<ApiResponse<T>> ok(T body) { return ResponseEntity.ok(ApiResponse.ok(body)); }
    private static <T> ResponseEntity<ApiResponse<T>> ok(String msg, T body) { return ResponseEntity.ok(ApiResponse.ok(msg, body)); }

    // ── Managing ──
    @GetMapping("/manage/overview") public ResponseEntity<ApiResponse<Map<String, Object>>> overview(@AuthenticationPrincipal User u) { return ok(learning.overview(u)); }
    @GetMapping("/manage/students") public ResponseEntity<ApiResponse<List<Map<String, Object>>>> students(@AuthenticationPrincipal User u) { return ok(learning.students(u)); }
    @PostMapping("/manage/courses") public ResponseEntity<ApiResponse<Map<String, Object>>> newCourse(@RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) { return ok("Course created as a draft.", learning.saveCourse(u, null, b)); }
    @GetMapping("/manage/courses/{id}") public ResponseEntity<ApiResponse<Map<String, Object>>> course(@PathVariable long id, @AuthenticationPrincipal User u) { return ok(learning.course(u, id)); }
    @PutMapping("/manage/courses/{id}") public ResponseEntity<ApiResponse<Map<String, Object>>> saveCourse(@PathVariable long id, @RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) { return ok("Saved.", learning.saveCourse(u, id, b)); }
    @PostMapping("/manage/courses/{id}/publish") public ResponseEntity<ApiResponse<Map<String, Object>>> publish(@PathVariable long id, @AuthenticationPrincipal User u) { return ok("Published.", learning.setCourseStatus(u, id, true)); }
    @PostMapping("/manage/courses/{id}/unpublish") public ResponseEntity<ApiResponse<Map<String, Object>>> unpublish(@PathVariable long id, @AuthenticationPrincipal User u) { return ok("Back to draft.", learning.setCourseStatus(u, id, false)); }
    @PostMapping("/manage/courses/{id}/modules") public ResponseEntity<ApiResponse<Map<String, Object>>> addModule(@PathVariable long id, @RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) { return ok("Module added.", learning.saveModule(u, id, null, b)); }
    @PutMapping("/manage/courses/{id}/modules/{mid}") public ResponseEntity<ApiResponse<Map<String, Object>>> saveModule(@PathVariable long id, @PathVariable long mid, @RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) { return ok("Saved.", learning.saveModule(u, id, mid, b)); }
    @DeleteMapping("/manage/courses/{id}/modules/{mid}") public ResponseEntity<ApiResponse<Map<String, Object>>> deleteModule(@PathVariable long id, @PathVariable long mid, @AuthenticationPrincipal User u) { return ok("Removed.", learning.deleteModule(u, id, mid)); }
    @PostMapping("/manage/courses/{id}/lessons") public ResponseEntity<ApiResponse<Map<String, Object>>> addLesson(@PathVariable long id, @RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) { return ok("Lesson added.", learning.saveLesson(u, id, null, b)); }
    @PutMapping("/manage/courses/{id}/lessons/{lid}") public ResponseEntity<ApiResponse<Map<String, Object>>> saveLesson(@PathVariable long id, @PathVariable long lid, @RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) { return ok("Saved.", learning.saveLesson(u, id, lid, b)); }
    @DeleteMapping("/manage/courses/{id}/lessons/{lid}") public ResponseEntity<ApiResponse<Map<String, Object>>> deleteLesson(@PathVariable long id, @PathVariable long lid, @AuthenticationPrincipal User u) { return ok("Removed.", learning.deleteLesson(u, id, lid)); }
    @PostMapping("/manage/courses/{id}/tests") public ResponseEntity<ApiResponse<Map<String, Object>>> addTest(@PathVariable long id, @RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) { return ok("Test added.", learning.saveTest(u, id, null, b)); }
    @PutMapping("/manage/courses/{id}/tests/{tid}") public ResponseEntity<ApiResponse<Map<String, Object>>> saveTest(@PathVariable long id, @PathVariable long tid, @RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) { return ok("Saved.", learning.saveTest(u, id, tid, b)); }
    @PostMapping("/manage/courses/{id}/tests/{tid}/questions") public ResponseEntity<ApiResponse<Map<String, Object>>> addQuestion(@PathVariable long id, @PathVariable long tid, @RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) { return ok("Question added.", learning.addQuestion(u, id, tid, b)); }
    @DeleteMapping("/manage/courses/{id}/questions/{qid}") public ResponseEntity<ApiResponse<Map<String, Object>>> deleteQuestion(@PathVariable long id, @PathVariable long qid, @AuthenticationPrincipal User u) { return ok("Removed.", learning.deleteQuestion(u, id, qid)); }
    @PostMapping("/manage/batches") public ResponseEntity<ApiResponse<Map<String, Object>>> newBatch(@RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) { return ok("Batch created.", learning.saveBatch(u, null, b)); }
    @PutMapping("/manage/batches/{id}") public ResponseEntity<ApiResponse<Map<String, Object>>> saveBatch(@PathVariable long id, @RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) { return ok("Saved.", learning.saveBatch(u, id, b)); }
    @GetMapping("/manage/batches/{id}/students") public ResponseEntity<ApiResponse<Map<String, Object>>> batchStudents(@PathVariable long id, @AuthenticationPrincipal User u) { return ok(learning.batchStudents(u, id)); }
    @PostMapping("/manage/batches/{id}/students") public ResponseEntity<ApiResponse<Map<String, Object>>> enrol(@PathVariable long id, @RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) {
        List<Long> ids = new ArrayList<>();
        if (b.get("user_ids") instanceof Collection<?> c) for (Object o : c) if (o instanceof Number n) ids.add(n.longValue());
        return ok("Enrolled.", learning.enrol(u, id, ids));
    }
    @DeleteMapping("/manage/batches/{id}/students/{sid}") public ResponseEntity<ApiResponse<Map<String, Object>>> unenrol(@PathVariable long id, @PathVariable long sid, @AuthenticationPrincipal User u) { return ok("Removed from the batch.", learning.unenrol(u, id, sid)); }
    @GetMapping("/manage/batches/{id}/progress") public ResponseEntity<ApiResponse<Map<String, Object>>> progress(@PathVariable long id, @AuthenticationPrincipal User u) { return ok(learning.progress(u, id)); }
    @PostMapping("/manage/live-classes") public ResponseEntity<ApiResponse<Map<String, Object>>> newClass(@RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) { return ok("Class added; the batch was told.", learning.saveLiveClass(u, null, b)); }
    @PutMapping("/manage/live-classes/{id}") public ResponseEntity<ApiResponse<Map<String, Object>>> saveClass(@PathVariable long id, @RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) { return ok("Saved.", learning.saveLiveClass(u, id, b)); }
    @GetMapping("/manage/journal/{studentId}") public ResponseEntity<ApiResponse<Map<String, Object>>> journal(@PathVariable long studentId, @AuthenticationPrincipal User u) { return ok(learning.journal(u, studentId)); }
    @PostMapping("/manage/journal/{studentId}/comments") public ResponseEntity<ApiResponse<Map<String, Object>>> comment(@PathVariable long studentId, @RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) {
        Long jid = b.get("journal_id") instanceof Number n ? n.longValue() : null;
        return ok("Comment added; the student was told.", learning.comment(u, studentId, jid, String.valueOf(b.getOrDefault("body", ""))));
    }

    // ── Learners ──
    @GetMapping("/my") public ResponseEntity<ApiResponse<Map<String, Object>>> mine(@AuthenticationPrincipal User u) { return ok(learning.mine(u)); }
    @GetMapping("/my/courses/{id}") public ResponseEntity<ApiResponse<Map<String, Object>>> learn(@PathVariable long id, @AuthenticationPrincipal User u) { return ok(learning.learn(u, id)); }
    @PostMapping("/my/lessons/{id}/complete") public ResponseEntity<ApiResponse<Map<String, Object>>> complete(@PathVariable long id, @AuthenticationPrincipal User u) { return ok("Marked done.", learning.complete(u, id)); }
    @PostMapping("/my/tests/{id}/start") public ResponseEntity<ApiResponse<Map<String, Object>>> start(@PathVariable long id, @AuthenticationPrincipal User u) { return ok(learning.start(u, id)); }
    @PostMapping("/my/attempts/{id}/submit") public ResponseEntity<ApiResponse<Map<String, Object>>> submit(@PathVariable long id, @RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) {
        @SuppressWarnings("unchecked") Map<String, Object> answers = b.get("answers") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        return ok(learning.submit(u, id, answers));
    }
    @GetMapping("/certificates/{id}") public ResponseEntity<ApiResponse<Map<String, Object>>> certificate(@PathVariable long id, @AuthenticationPrincipal User u) { return ok(learning.certificate(u, id)); }
    /** The certificate as a PDF with a QR code to the public check page; same access as viewing it. */
    @GetMapping("/certificates/{id}/pdf")
    public ResponseEntity<byte[]> certificatePdf(@PathVariable long id, @AuthenticationPrincipal User u) {
        Map<String, Object> c = learning.certificate(u, id);
        String base = org.springframework.web.servlet.support.ServletUriComponentsBuilder.fromCurrentContextPath().build().toUriString().replaceAll("/api/?$", "");
        String url = base + "/verify/" + c.get("verification_token");
        String file = String.valueOf(c.get("certificate_number")).replaceAll("[^A-Za-z0-9-]", "") + ".pdf";
        return ResponseEntity.ok().contentType(org.springframework.http.MediaType.APPLICATION_PDF)
            .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + file + "\"")
            .body(com.traderakshak.service.learning.CertificatePdf.render(c, url));
    }

    @GetMapping("/certificates/verify/{token}") public ResponseEntity<ApiResponse<Map<String, Object>>> verify(@PathVariable String token) { return ok(learning.verify(token)); }

    // ── Fees ──
    @GetMapping("/fees") public ResponseEntity<ApiResponse<Map<String, Object>>> fees(@RequestParam(required = false) Long student, @RequestParam(required = false) Long batch, @AuthenticationPrincipal User u) { return ok(fees.list(u, student, batch)); }
    @PostMapping("/fees") public ResponseEntity<ApiResponse<Map<String, Object>>> record(@RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) { Map<String, Object> r = fees.record(u, b); return ok("Recorded as " + r.get("receipt_no") + ".", r); }
    @GetMapping("/fees/{id}") public ResponseEntity<ApiResponse<Map<String, Object>>> receipt(@PathVariable long id, @AuthenticationPrincipal User u) { return ok(fees.receipt(u, id)); }
    @PostMapping("/fees/{id}/void") public ResponseEntity<ApiResponse<Map<String, Object>>> voidIt(@PathVariable long id, @RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) { return ok("Voided.", fees.voidIt(u, id, String.valueOf(b.getOrDefault("reason", "")))); }
    @GetMapping("/fees/export") public ResponseEntity<byte[]> export(@RequestParam(required = false) Long student, @RequestParam(required = false) Long batch, @AuthenticationPrincipal User u) {
        byte[] body = ("﻿" + fees.csv(u, student, batch)).getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"fee-records.csv\"").contentType(MediaType.parseMediaType("text/csv; charset=UTF-8")).body(body);
    }

    @ExceptionHandler(SupportException.class)
    public ResponseEntity<Map<String, Object>> refused(SupportException e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("success", false);
        m.put("errorCode", e.getCode());
        m.put("message", e.getMessage());
        return ResponseEntity.status(e.getStatus()).body(m);
    }
}
