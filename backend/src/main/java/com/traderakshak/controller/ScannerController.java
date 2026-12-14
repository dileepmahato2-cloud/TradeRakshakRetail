package com.traderakshak.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.service.scanner.ScannerService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** The Chartink-style scanner behind the Strategy Builder page. */
@RestController
@RequestMapping("/scanner")
@Tag(name = "Scanner", description = "Chartink-style condition scanner: strategies, universes, scans")
public class ScannerController {

    private final ScannerService svc;

    public ScannerController(ScannerService svc) {
        this.svc = svc;
    }

    private static long uid(User u) {
        return u == null || u.getId() == null ? 1L : u.getId();
    }

    @GetMapping("/catalogue")
    @Operation(summary = "Indicators with their parameters, operators, timeframes and universes")
    public ResponseEntity<ApiResponse<Map<String, Object>>> catalogue(@AuthenticationPrincipal User u) {
        return ResponseEntity.ok(ApiResponse.ok(svc.catalogue(uid(u))));
    }

    @PostMapping("/scan")
    @Operation(summary = "Run conditions on a universe without saving them")
    public ResponseEntity<ApiResponse<Map<String, Object>>> scan(@RequestBody JsonNode body,
                                                                 @AuthenticationPrincipal User u) {
        Map<String, Object> r = svc.scan(request(body), uid(u));
        return respond(r);
    }

    @GetMapping("/strategies")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> list(@AuthenticationPrincipal User u) {
        return ResponseEntity.ok(ApiResponse.ok(svc.list(uid(u))));
    }

    @GetMapping("/strategies/{id}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> get(@PathVariable long id, @AuthenticationPrincipal User u) {
        Map<String, Object> s = svc.get(uid(u), id);
        return s == null ? notFound() : ResponseEntity.ok(ApiResponse.ok(s));
    }

    @PostMapping("/strategies")
    public ResponseEntity<ApiResponse<Map<String, Object>>> create(@RequestBody JsonNode body, @AuthenticationPrincipal User u) {
        return saved(save(null, body, u));
    }

    @PutMapping("/strategies/{id}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> update(@PathVariable long id, @RequestBody JsonNode body,
                                                                   @AuthenticationPrincipal User u) {
        Map<String, Object> r = save(id, body, u);
        return r == null ? notFound() : saved(r);
    }

    public record Track(boolean on) {}

    @PutMapping("/strategies/{id}/track")
    @Operation(summary = "Keep the stocks of a saved strategy every trading day at 3:15 PM, for its owner only")
    public ResponseEntity<ApiResponse<Map<String, Object>>> track(@PathVariable long id, @RequestBody Track t, @AuthenticationPrincipal User u) {
        return svc.track(uid(u), id, t.on()) ? ResponseEntity.ok(ApiResponse.ok("Saved.", Map.of("id", id, "track_daily", t.on()))) : notFound();
    }

    @DeleteMapping("/strategies/{id}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> delete(@PathVariable long id, @AuthenticationPrincipal User u) {
        return svc.delete(uid(u), id) ? ResponseEntity.ok(ApiResponse.ok("Deleted.", Map.of("id", id))) : notFound();
    }

    @PostMapping("/strategies/{id}/duplicate")
    public ResponseEntity<ApiResponse<Map<String, Object>>> duplicate(@PathVariable long id, @AuthenticationPrincipal User u) {
        Map<String, Object> r = svc.duplicate(uid(u), id);
        return r == null ? notFound() : ResponseEntity.ok(ApiResponse.ok("Duplicated.", r));
    }

    @PostMapping("/strategies/{id}/scan")
    @Operation(summary = "Run a saved strategy on its universe")
    public ResponseEntity<ApiResponse<Map<String, Object>>> scanSaved(@PathVariable long id,
                                                                      @RequestBody(required = false) JsonNode body,
                                                                      @AuthenticationPrincipal User u) {
        Map<String, Object> s = svc.get(uid(u), id);
        if (s == null) return notFound();
        boolean live = body == null || !body.has("include_live") || body.path("include_live").asBoolean(true);
        Long wl = s.get("watchlist_id") instanceof Number n ? n.longValue() : null;
        Map<String, Object> r = svc.scan(new ScannerService.ScanRequest((JsonNode) s.get("definition"),
            String.valueOf(s.get("universe")), wl, live, null), uid(u));
        if (!r.containsKey("errors")) svc.recordRun(uid(u), id, ((Number) r.getOrDefault("matched", 0)).intValue());
        return respond(r);
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private static ScannerService.ScanRequest request(JsonNode b) {
        List<String> only = new ArrayList<>();
        if (b.path("symbols").isArray()) b.path("symbols").forEach(n -> only.add(n.asText()));
        Long wl = b.hasNonNull("watchlist_id") ? b.path("watchlist_id").asLong() : null;
        return new ScannerService.ScanRequest(b.path("definition"), b.path("universe").asText("ALL_CASH"), wl,
            !b.has("include_live") || b.path("include_live").asBoolean(true), only);
    }

    private Map<String, Object> save(Long id, JsonNode b, User u) {
        Long wl = b.hasNonNull("watchlist_id") ? b.path("watchlist_id").asLong() : null;
        long inst = u == null || u.getInstitutionId() == null ? 1L : u.getInstitutionId();
        return svc.save(uid(u), inst, id, b.path("name").asText(null), b.path("description").asText(null),
            b.path("universe").asText("ALL_CASH"), wl, b.path("definition"));
    }

    @SuppressWarnings("unchecked")
    private static ResponseEntity<ApiResponse<Map<String, Object>>> respond(Map<String, Object> r) {
        if (r.get("errors") instanceof List<?> errs && !errs.isEmpty()) {
            ApiResponse<Map<String, Object>> body = ApiResponse.error("SCAN-INVALID", String.join(" ", (List<String>) errs));
            body.setData(r);
            return ResponseEntity.badRequest().body(body);
        }
        return ResponseEntity.ok(ApiResponse.ok(r));
    }

    private static ResponseEntity<ApiResponse<Map<String, Object>>> saved(Map<String, Object> r) {
        if (r.containsKey("errors")) return respond(r);
        return ResponseEntity.ok(ApiResponse.ok("Saved.", r));
    }

    private static <T> ResponseEntity<ApiResponse<T>> notFound() {
        return ResponseEntity.status(404).body(ApiResponse.error("SCAN-404", "Strategy not found."));
    }
}
