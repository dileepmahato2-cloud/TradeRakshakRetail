package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.service.insights.InsightCatalog.Filters;
import com.traderakshak.service.insights.InsightsService;
import com.traderakshak.service.insights.InsightsService.ListQuery;
import com.traderakshak.service.support.SupportException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Application Insights. Every address checks the viewer, the section and the scope in the service;
 * a number, list or user outside them answers "Not found", whatever the address or id asked for.
 */
@RestController
@RequestMapping("/insights")
@RequiredArgsConstructor
public class InsightsController {

    private final InsightsService insights;

    private static Filters f(String from, String to, String asOf, Long institute, String category, String status) {
        return InsightsService.filters(from, to, asOf, institute, category, status);
    }

    @GetMapping("/me")
    public ResponseEntity<ApiResponse<Object>> me(@AuthenticationPrincipal User u) { return run(() -> insights.me(u)); }

    @GetMapping("/summary")
    public ResponseEntity<ApiResponse<Object>> summary(@AuthenticationPrincipal User u, @RequestParam(required = false) String from, @RequestParam(required = false) String to,
            @RequestParam(required = false) String asOf, @RequestParam(required = false) Long institute, @RequestParam(required = false) String category,
            @RequestParam(required = false) String status) {
        return run(() -> insights.summary(u, f(from, to, asOf, institute, category, status)));
    }

    @GetMapping("/risks")
    public ResponseEntity<ApiResponse<Object>> risks(@AuthenticationPrincipal User u, @RequestParam(required = false) Long institute, @RequestParam(required = false) String category) {
        return run(() -> insights.risks(u, f(null, null, null, institute, category, null)));
    }

    @GetMapping("/rules")
    public ResponseEntity<ApiResponse<Object>> rules(@AuthenticationPrincipal User u) { return run(() -> insights.ruleList(u)); }

    @PutMapping("/rules/{key}")
    public ResponseEntity<ApiResponse<Object>> saveRule(@AuthenticationPrincipal User u, @PathVariable String key, @RequestBody Map<String, Object> body) {
        return run(() -> insights.saveRule(u, key, body));
    }

    @GetMapping("/support")
    public ResponseEntity<ApiResponse<Object>> support(@AuthenticationPrincipal User u, @RequestParam(required = false) String from, @RequestParam(required = false) String to,
            @RequestParam(required = false) Long institute, @RequestParam(required = false) String category) {
        return run(() -> insights.support(u, f(from, to, null, institute, category, null)));
    }

    @GetMapping("/usage")
    public ResponseEntity<ApiResponse<Object>> usage(@AuthenticationPrincipal User u, @RequestParam(required = false) String from, @RequestParam(required = false) String to,
            @RequestParam(required = false) Long institute, @RequestParam(required = false) String category) {
        return run(() -> insights.usage(u, f(from, to, null, institute, category, null)));
    }

    @GetMapping("/sales")
    public ResponseEntity<ApiResponse<Object>> sales(@AuthenticationPrincipal User u, @RequestParam(required = false) String from, @RequestParam(required = false) String to) {
        return run(() -> insights.sales(u, f(from, to, null, null, null, null)));
    }

    @GetMapping("/list")
    public ResponseEntity<ApiResponse<Object>> list(@AuthenticationPrincipal User u, @RequestParam String key, @RequestParam(required = false) String param,
            @RequestParam(defaultValue = "1") int page, @RequestParam(required = false) String search, @RequestParam(required = false) String sort,
            @RequestParam(required = false) String dir, @RequestParam(required = false) String from, @RequestParam(required = false) String to,
            @RequestParam(required = false) String asOf, @RequestParam(required = false) Long institute, @RequestParam(required = false) String category,
            @RequestParam(required = false) String status) {
        return run(() -> insights.list(u, f(from, to, asOf, institute, category, status), new ListQuery(key, param, page, search, sort, dir)));
    }

    @GetMapping("/export")
    public ResponseEntity<?> export(@AuthenticationPrincipal User u, @RequestParam String key, @RequestParam(required = false) String param,
            @RequestParam(required = false) String search, @RequestParam(required = false) String sort, @RequestParam(required = false) String dir,
            @RequestParam(required = false) String columns, @RequestParam(required = false) String from, @RequestParam(required = false) String to,
            @RequestParam(required = false) String asOf, @RequestParam(required = false) Long institute, @RequestParam(required = false) String category,
            @RequestParam(required = false) String status) {
        try {
            List<String> cols = columns == null || columns.isBlank() ? List.of() : Arrays.asList(columns.split(","));
            String csv = insights.export(u, f(from, to, asOf, institute, category, status), new ListQuery(key, param, 1, search, sort, dir), cols);
            String name = "insights-" + key.replaceAll("[^a-z_]", "") + "-" + LocalDate.now() + ".csv";
            return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + "\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8)).body(csv.getBytes(StandardCharsets.UTF_8));
        } catch (AccessDeniedException e) {
            return notFound();
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error("INS-001", e.getMessage()));
        }
    }

    @GetMapping("/user/{id}")
    public ResponseEntity<ApiResponse<Object>> user(@AuthenticationPrincipal User u, @PathVariable long id) { return run(() -> insights.user(u, id)); }

    @GetMapping("/demo/{id}")
    public ResponseEntity<ApiResponse<Object>> demo(@AuthenticationPrincipal User u, @PathVariable long id) { return run(() -> insights.demo(u, id)); }

    @GetMapping("/thread/{kind}/{id}")
    public ResponseEntity<ApiResponse<Object>> thread(@AuthenticationPrincipal User u, @PathVariable String kind, @PathVariable long id) {
        return run(() -> insights.thread(u, kind, id));
    }

    @PostMapping("/thread/{kind}/{id}/reply")
    public ResponseEntity<ApiResponse<Object>> reply(@AuthenticationPrincipal User u, @PathVariable String kind, @PathVariable long id, @RequestBody Map<String, Object> body) {
        return run(() -> insights.reply(u, kind, id, body.get("body") == null ? null : String.valueOf(body.get("body")), Boolean.TRUE.equals(body.get("internal"))));
    }

    private ResponseEntity<ApiResponse<Object>> run(Supplier<Object> body) {
        try {
            return ResponseEntity.ok(ApiResponse.ok(body.get()));
        } catch (AccessDeniedException e) {
            return notFound();
        } catch (SupportException e) {
            return ResponseEntity.status(e.getStatus()).body(ApiResponse.error(e.getCode(), e.getMessage()));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error("INS-001", e.getMessage()));
        }
    }

    private static <T> ResponseEntity<ApiResponse<T>> notFound() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error("INS-404", "Not found, or not available to this login."));
    }
}
