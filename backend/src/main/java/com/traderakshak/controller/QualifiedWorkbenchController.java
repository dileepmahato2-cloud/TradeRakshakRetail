package com.traderakshak.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.service.qsw.QswService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Qualified Stocks, the user's own part: uploads, the stock table, strategies, runs, results, export
 * and Telegram posts. The permission of each address is in endpoints.txt; who may see whose record is
 * decided in QswService / QswScope. A record this login may not see answers "not found", never
 * "forbidden", so ids cannot be tried one by one.
 */
@RestController
@RequestMapping("/qualified-stocks/workbench")
@RequiredArgsConstructor
public class QualifiedWorkbenchController {

    private final QswService qs;
    private final com.traderakshak.service.insights.WordsRejectionLog wordsLog;

    @GetMapping("/context")
    public ResponseEntity<ApiResponse<Object>> context(@AuthenticationPrincipal User u) { return run(() -> qs.context(u)); }

    @GetMapping("/template")
    public ResponseEntity<byte[]> template() {
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"qualified-stocks-template.xlsx\"")
            .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
            .body(qs.template());
    }

    @PostMapping("/uploads/check")
    public ResponseEntity<ApiResponse<Object>> check(@AuthenticationPrincipal User u, @RequestParam("file") MultipartFile file) {
        return run(() -> qs.check(u, file.getOriginalFilename(), bytes(file)));
    }

    @PostMapping("/uploads")
    public ResponseEntity<ApiResponse<Object>> upload(@AuthenticationPrincipal User u, @RequestParam("file") MultipartFile file) {
        Map<String, Object> out;
        try {
            out = qs.save(u, file.getOriginalFilename(), bytes(file));
        } catch (AccessDeniedException e) {
            return notFound();
        } catch (IllegalArgumentException | IllegalStateException e) {
            wordsLog.note(e, "Qualified Stocks");
            return ResponseEntity.badRequest().body(ApiResponse.error("QS-001", e.getMessage()));
        }
        if (!Boolean.TRUE.equals(out.get("saved")))
            return ResponseEntity.badRequest().body(ApiResponse.<Object>builder().success(false).errorCode("QS-002")
                .message("The file has problems and was not saved. Fix the rows listed and upload it again.").data(out).build());
        return ResponseEntity.ok(ApiResponse.ok("Saved " + out.get("rows_saved") + " stock(s).", out));
    }

    @GetMapping("/uploads")
    public ResponseEntity<ApiResponse<Object>> uploads(@AuthenticationPrincipal User u, @RequestParam(required = false) Long owner) {
        return run(() -> qs.uploads(u, owner));
    }

    @GetMapping("/uploads/{id}/rows")
    public ResponseEntity<ApiResponse<Object>> rows(@AuthenticationPrincipal User u, @PathVariable long id,
                                                    @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "10") int size,
                                                    @RequestParam(required = false) String q, @RequestParam(required = false) String sort,
                                                    @RequestParam(required = false) String dir) {
        return run(() -> qs.rows(u, id, page, size, q, sort, dir));
    }

    @GetMapping("/strategies")
    public ResponseEntity<ApiResponse<Object>> strategies(@AuthenticationPrincipal User u, @RequestParam(required = false) Long owner) {
        return run(() -> qs.strategies(u, owner));
    }

    @GetMapping("/strategies/{id}")
    public ResponseEntity<ApiResponse<Object>> strategy(@AuthenticationPrincipal User u, @PathVariable long id) { return run(() -> qs.getStrategy(u, id)); }

    @PostMapping("/strategies")
    public ResponseEntity<ApiResponse<Object>> create(@AuthenticationPrincipal User u, @RequestBody JsonNode body) {
        return run(() -> qs.saveStrategy(u, null, body), "Strategy saved.");
    }

    @PutMapping("/strategies/{id}")
    public ResponseEntity<ApiResponse<Object>> update(@AuthenticationPrincipal User u, @PathVariable long id, @RequestBody JsonNode body) {
        return run(() -> qs.saveStrategy(u, id, body), "Strategy saved.");
    }

    @PostMapping("/strategies/{id}/clone")
    public ResponseEntity<ApiResponse<Object>> cloneIt(@AuthenticationPrincipal User u, @PathVariable long id) {
        return run(() -> qs.cloneStrategy(u, id), "Cloned into your strategies.");
    }

    @DeleteMapping("/strategies/{id}")
    public ResponseEntity<ApiResponse<Object>> delete(@AuthenticationPrincipal User u, @PathVariable long id) {
        return run(() -> { qs.deleteStrategy(u, id); return Map.of("deleted", id); }, "Strategy deleted.");
    }

    @PostMapping("/strategies/{id}/run")
    public ResponseEntity<ApiResponse<Object>> runIt(@AuthenticationPrincipal User u, @PathVariable long id, @RequestBody(required = false) Map<String, Object> body) {
        Long upload = body != null && body.get("upload_id") instanceof Number n ? n.longValue() : null;
        return run(() -> qs.run(u, id, upload));
    }

    @GetMapping("/strategies/{id}/runs")
    public ResponseEntity<ApiResponse<Object>> runs(@AuthenticationPrincipal User u, @PathVariable long id) { return run(() -> qs.runs(u, id)); }

    @GetMapping("/runs/{id}")
    public ResponseEntity<ApiResponse<Object>> result(@AuthenticationPrincipal User u, @PathVariable long id) { return run(() -> qs.result(u, id)); }

    @GetMapping("/runs/{id}/export")
    public ResponseEntity<byte[]> export(@AuthenticationPrincipal User u, @PathVariable long id) {
        try {
            byte[] body = qs.exportCsv(u, id).getBytes(StandardCharsets.UTF_8);
            return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"qualified-stocks-run-" + id + ".csv\"")
                .contentType(MediaType.parseMediaType("text/csv; charset=UTF-8")).body(body);
        } catch (AccessDeniedException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
    }

    @GetMapping("/runs/{id}/telegram-preview")
    public ResponseEntity<ApiResponse<Object>> preview(@AuthenticationPrincipal User u, @PathVariable long id) { return run(() -> qs.telegramPreview(u, id)); }

    @GetMapping("/posts")
    public ResponseEntity<ApiResponse<Object>> posts(@AuthenticationPrincipal User u, @RequestParam(required = false) Long owner) {
        return run(() -> qs.posts(u, owner));
    }

    private static byte[] bytes(MultipartFile f) {
        try { return f.getBytes(); } catch (IOException e) { throw new IllegalStateException("The file could not be read. Try again."); }
    }

    private ResponseEntity<ApiResponse<Object>> run(Supplier<Object> body) { return run(body, null); }

    private ResponseEntity<ApiResponse<Object>> run(Supplier<Object> body, String message) {
        try {
            Object out = body.get();
            return ResponseEntity.ok(message == null ? ApiResponse.ok(out) : ApiResponse.ok(message, out));
        } catch (AccessDeniedException e) {
            return notFound();
        } catch (IllegalArgumentException | IllegalStateException e) {
            wordsLog.note(e, "Qualified Stocks");
            return ResponseEntity.badRequest().body(ApiResponse.error("QS-001", e.getMessage()));
        }
    }

    private static <T> ResponseEntity<ApiResponse<T>> notFound() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error("QS-404", "Not found, or not available to this login."));
    }
}
