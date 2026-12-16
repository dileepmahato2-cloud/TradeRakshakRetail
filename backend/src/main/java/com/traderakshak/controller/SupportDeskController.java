package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.service.support.SupportDeskService;
import com.traderakshak.service.support.SupportDeskService.Kind;
import com.traderakshak.service.support.SupportException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Phase 6: Track My Requests, the System Issue and Feedback desks, and the response targets. Visibility is in the service. */
@RestController
@RequestMapping("/support")
@RequiredArgsConstructor
public class SupportDeskController {

    private final SupportDeskService desk;

    private final com.traderakshak.service.support.SupportExtrasService extras;
    private final com.traderakshak.service.support.SupportExcelService excel;

    @GetMapping("/options")
    public ResponseEntity<ApiResponse<Map<String, Object>>> options(@AuthenticationPrincipal User u) { return ResponseEntity.ok(ApiResponse.ok(desk.options(u))); }

    @PostMapping("/issues")
    public ResponseEntity<ApiResponse<Map<String, Object>>> createIssue(@RequestBody Map<String, Object> body, @AuthenticationPrincipal User u) {
        Map<String, Object> r = desk.createIssue(u, body);
        return ResponseEntity.ok(ApiResponse.ok("Issue " + r.get("ref_no") + " submitted.", r));
    }

    @PostMapping("/feedback")
    public ResponseEntity<ApiResponse<Map<String, Object>>> createFeedback(@RequestBody Map<String, Object> body, @AuthenticationPrincipal User u) {
        Map<String, Object> r = desk.createFeedback(u, body);
        return ResponseEntity.ok(ApiResponse.ok("Feedback " + r.get("ref_no") + " submitted.", r));
    }

    @GetMapping("/mine")
    public ResponseEntity<ApiResponse<Map<String, Object>>> mine(@AuthenticationPrincipal User u) { return ResponseEntity.ok(ApiResponse.ok(desk.mine(u))); }

    @GetMapping("/{kind}/{id}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> detail(@PathVariable String kind, @PathVariable long id, @AuthenticationPrincipal User u) {
        return ResponseEntity.ok(ApiResponse.ok(desk.detail(u, kind(kind), id)));
    }

    @PostMapping("/{kind}/{id}/comments")
    public ResponseEntity<ApiResponse<Map<String, Object>>> comment(@PathVariable String kind, @PathVariable long id, @RequestBody Map<String, Object> body, @AuthenticationPrincipal User u) {
        desk.comment(u, kind(kind), id, String.valueOf(body.getOrDefault("body", "")), Boolean.TRUE.equals(body.get("internal")));
        return ResponseEntity.ok(ApiResponse.ok("Reply added.", desk.detail(u, kind(kind), id)));
    }

    @PostMapping("/issue/{id}/reopen")
    public ResponseEntity<ApiResponse<Map<String, Object>>> reopen(@PathVariable long id, @RequestBody(required = false) Map<String, Object> body, @AuthenticationPrincipal User u) {
        desk.reopen(u, id, body == null ? null : String.valueOf(body.getOrDefault("reason", "")));
        return ResponseEntity.ok(ApiResponse.ok("Reopened.", desk.detail(u, Kind.ISSUE, id)));
    }

    @PostMapping("/issue/{id}/rating")
    public ResponseEntity<ApiResponse<Map<String, Object>>> rate(@PathVariable long id, @RequestBody Map<String, Object> body, @AuthenticationPrincipal User u) {
        desk.rate(u, id, body.get("score") instanceof Number n ? n.intValue() : 0);
        return ResponseEntity.ok(ApiResponse.ok("Thank you for rating.", desk.detail(u, Kind.ISSUE, id)));
    }

    @GetMapping("/desk/issues")
    public ResponseEntity<ApiResponse<Map<String, Object>>> issueDesk(@AuthenticationPrincipal User u) { return ResponseEntity.ok(ApiResponse.ok(desk.issueDesk(u))); }

    @GetMapping("/desk/feedback")
    public ResponseEntity<ApiResponse<Map<String, Object>>> feedbackDesk(@AuthenticationPrincipal User u) { return ResponseEntity.ok(ApiResponse.ok(desk.feedbackDesk(u))); }

    @PatchMapping("/desk/{kind}/{id}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> update(@PathVariable String kind, @PathVariable long id, @RequestBody Map<String, Object> body, @AuthenticationPrincipal User u) {
        return ResponseEntity.ok(ApiResponse.ok("Saved.", desk.update(u, kind(kind), id, body)));
    }

    /** The supplied template, unchanged. */
    @GetMapping("/desk/{kind}/template")
    public ResponseEntity<byte[]> template(@PathVariable String kind, @AuthenticationPrincipal User u) throws java.io.IOException {
        Kind k = kind(kind);
        if (!desk.has(u, SupportDeskService.deskPerm(k))) throw new SupportException(403, "SUP-403", "Only the desk can download this template.");
        return xlsx(excel.template(k), k == Kind.ISSUE ? "TradeRakshak_SystemIssue_Template.xlsx" : "TradeRakshak_Feedback_Template.xlsx");
    }

    /** Filled template: every row checked; {@code commit=true} imports only when no row has an error. */
    @PostMapping(value = "/desk/{kind}/upload", consumes = "multipart/form-data")
    public ResponseEntity<ApiResponse<Map<String, Object>>> upload(@PathVariable String kind, @RequestParam("file") org.springframework.web.multipart.MultipartFile file,
                                                                  @RequestParam(defaultValue = "false") boolean commit, @AuthenticationPrincipal User u) throws java.io.IOException {
        if (file.isEmpty() || file.getSize() > 5L * 1024 * 1024) throw new SupportException(400, "SUP-034", "Choose an .xlsx file of up to 5 MB.");
        Map<String, Object> r = excel.upload(u, kind(kind), file.getBytes(), commit);
        String msg = Boolean.TRUE.equals(r.get("committed")) ? r.get("imported") + " imported." : ((Number) r.get("errors")).longValue() == 0 ? "All rows are valid. Import them to raise the requests." : r.get("errors") + " row(s) need fixing. Nothing was imported.";
        return ResponseEntity.ok(ApiResponse.ok(msg, r));
    }

    @GetMapping("/desk/{kind}/export")
    public ResponseEntity<byte[]> export(@PathVariable String kind, @AuthenticationPrincipal User u) throws java.io.IOException {
        Kind k = kind(kind);
        return xlsx(excel.export(u, k), (k == Kind.ISSUE ? "system-issues-" : "feedback-") + java.time.LocalDate.now(com.traderakshak.service.support.SupportSla.IST) + ".xlsx");
    }

    private static ResponseEntity<byte[]> xlsx(byte[] body, String name) {
        return ResponseEntity.ok()
            .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + "\"")
            .contentType(org.springframework.http.MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
            .body(body);
    }

    // ── Known incidents (FR-10), merge (FR-09), reports (FR-14) ───────────────────

    @GetMapping("/incidents")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> incidents(@AuthenticationPrincipal User u) { return ResponseEntity.ok(ApiResponse.ok(extras.active(u))); }

    @PostMapping("/incidents/{id}/follow")
    public ResponseEntity<ApiResponse<Map<String, Object>>> follow(@PathVariable long id, @RequestBody Map<String, Object> body, @AuthenticationPrincipal User u) {
        boolean on = !Boolean.FALSE.equals(body.get("follow"));
        return ResponseEntity.ok(ApiResponse.ok(on ? "You will be told when it is fixed." : "You no longer follow it.", extras.follow(u, id, on)));
    }

    @GetMapping("/desk/incidents")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> allIncidents(@AuthenticationPrincipal User u) { return ResponseEntity.ok(ApiResponse.ok(extras.all(u))); }

    @PostMapping("/desk/incidents")
    public ResponseEntity<ApiResponse<Map<String, Object>>> openIncident(@RequestBody Map<String, Object> body, @AuthenticationPrincipal User u) {
        return ResponseEntity.ok(ApiResponse.ok("The banner is showing to everyone.", extras.open(u, body)));
    }

    @PostMapping("/desk/incidents/{id}/resolve")
    public ResponseEntity<ApiResponse<Map<String, Object>>> resolveIncident(@PathVariable long id, @RequestBody Map<String, Object> body, @AuthenticationPrincipal User u) {
        Map<String, Object> r = extras.resolve(u, id, body.get("resolution") == null ? null : String.valueOf(body.get("resolution")));
        return ResponseEntity.ok(ApiResponse.ok("Resolved; " + r.get("told") + " follower(s) told.", r));
    }

    @PostMapping("/desk/issue/{id}/merge")
    public ResponseEntity<ApiResponse<Map<String, Object>>> merge(@PathVariable long id, @RequestBody Map<String, Object> body, @AuthenticationPrincipal User u) {
        Map<String, Object> r = extras.merge(u, id, body.get("into") == null ? null : String.valueOf(body.get("into")),
            body.get("version") instanceof Number n ? n.intValue() : -1);
        return ResponseEntity.ok(ApiResponse.ok("Merged into " + r.get("merged_into") + "; the raiser was told.", r));
    }

    @GetMapping("/desk/reports")
    public ResponseEntity<ApiResponse<Map<String, Object>>> reports(@RequestParam(defaultValue = "90") int days, @AuthenticationPrincipal User u) {
        return ResponseEntity.ok(ApiResponse.ok(extras.reports(u, days)));
    }

    @GetMapping("/sla")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> sla() { return ResponseEntity.ok(ApiResponse.ok(desk.policies())); }

    @PutMapping("/sla/{priority}")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> saveSla(@PathVariable String priority, @RequestBody Map<String, Object> body, @AuthenticationPrincipal User u) {
        return ResponseEntity.ok(ApiResponse.ok("Response targets saved.", desk.savePolicy(u, priority, body)));
    }

    private static Kind kind(String k) {
        return switch (k) {
            case "issue", "issues", "ISSUE" -> Kind.ISSUE;
            case "feedback", "FEEDBACK" -> Kind.FEEDBACK;
            default -> throw new SupportException(404, "SUP-404", "Unknown request type.");
        };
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
