package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.service.chart.ChartBuilder;
import com.traderakshak.service.chart.ChartBuilderService;
import com.traderakshak.service.chart.ChartBuilderTemplates;
import com.traderakshak.service.chart.ChartAlertService;
import com.traderakshak.service.chart.ChartMarkerService;
import com.traderakshak.service.chart.ChartMarkers;
import com.traderakshak.service.chart.ChartStrategyService;
import com.traderakshak.service.chart.ChartSavedService;
import com.traderakshak.service.chart.ChartService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.function.Supplier;

/**
 * The Chart screen: data source and lag, symbol search, price bars, indicators, the watchlist, saved
 * layouts and drawings. The permission
 * of each address is in endpoints.txt; the price cut-off is decided in ChartService from the account.
 * Someone else's record this login may not see answers "not found".
 */
@RestController
@RequestMapping("/chart")
@RequiredArgsConstructor
public class ChartController {

    private final ChartService chart;
    private final ChartSavedService saved;
    private final ChartBuilderService builder;
    private final ChartMarkerService markers;
    private final ChartStrategyService strategies;
    private final ChartAlertService alerts;
    private final com.traderakshak.service.insights.WordsRejectionLog wordsLog;

    @GetMapping("/meta")
    public ResponseEntity<ApiResponse<Object>> meta(@AuthenticationPrincipal User u) { return run(() -> chart.meta(u)); }

    @GetMapping("/symbols")
    public ResponseEntity<ApiResponse<Object>> symbols(@RequestParam(required = false) String q) { return run(() -> chart.symbols(q)); }

    @GetMapping("/bars")
    public ResponseEntity<ApiResponse<Object>> bars(@AuthenticationPrincipal User u, @RequestParam String symbol,
                                                    @RequestParam(defaultValue = "1D") String tf,
                                                    @RequestParam(required = false) String before,
                                                    @RequestParam(required = false) Integer limit) {
        return run(() -> chart.bars(u, symbol, tf, before, limit));
    }

    @GetMapping("/watchlist")
    public ResponseEntity<ApiResponse<Object>> watchlist(@AuthenticationPrincipal User u, @RequestParam(required = false) Long owner) {
        return run(() -> chart.watchlist(u, owner));
    }

    @PostMapping("/watchlist")
    public ResponseEntity<ApiResponse<Object>> add(@AuthenticationPrincipal User u, @RequestBody Map<String, Object> body) {
        return run(() -> chart.addToWatchlist(u, body == null ? null : String.valueOf(body.get("symbol"))));
    }

    @DeleteMapping("/watchlist/{symbol}")
    public ResponseEntity<ApiResponse<Object>> remove(@AuthenticationPrincipal User u, @PathVariable String symbol) {
        return run(() -> chart.removeFromWatchlist(u, symbol));
    }

    @GetMapping("/indicators")
    public ResponseEntity<ApiResponse<Object>> indicators(@AuthenticationPrincipal User u, @RequestParam String symbol,
                                                          @RequestParam(defaultValue = "1D") String tf,
                                                          @RequestParam(required = false) String before,
                                                          @RequestParam(required = false) Integer count,
                                                          @RequestParam String list) {
        return run(() -> chart.indicators(u, symbol, tf, before, count, list));
    }

    @GetMapping("/layouts")
    public ResponseEntity<ApiResponse<Object>> layouts(@AuthenticationPrincipal User u, @RequestParam(required = false) Long owner) {
        return run(() -> saved.layouts(u, owner));
    }

    @PostMapping("/layouts")
    public ResponseEntity<ApiResponse<Object>> createLayout(@AuthenticationPrincipal User u, @RequestBody Map<String, Object> body) {
        return run(() -> saved.createLayout(u, body));
    }

    @PutMapping("/layouts/{id}")
    public ResponseEntity<ApiResponse<Object>> updateLayout(@AuthenticationPrincipal User u, @PathVariable long id, @RequestBody Map<String, Object> body) {
        return run(() -> saved.updateLayout(u, id, body));
    }

    @DeleteMapping("/layouts/{id}")
    public ResponseEntity<ApiResponse<Object>> deleteLayout(@AuthenticationPrincipal User u, @PathVariable long id) {
        return run(() -> saved.deleteLayout(u, id));
    }

    @GetMapping("/drawings")
    public ResponseEntity<ApiResponse<Object>> drawings(@AuthenticationPrincipal User u, @RequestParam String symbol,
                                                        @RequestParam(required = false) Long owner) {
        return run(() -> saved.drawings(u, symbol, owner));
    }

    @PutMapping("/drawings/{symbol}")
    public ResponseEntity<ApiResponse<Object>> saveDrawings(@AuthenticationPrincipal User u, @PathVariable String symbol, @RequestBody Object body) {
        return run(() -> saved.saveDrawings(u, symbol, body));
    }

    // ── Indicator builder (phase 3) ──

    @GetMapping("/builder")
    public ResponseEntity<ApiResponse<Object>> builderList(@AuthenticationPrincipal User u, @RequestParam(required = false) Long owner) {
        return run(() -> builder.list(u, owner));
    }

    @GetMapping("/builder/blocks")
    public ResponseEntity<ApiResponse<Object>> builderBlocks() {
        return run(() -> Map.of("blocks", ChartBuilder.catalogue(), "sources", ChartBuilder.SOURCES, "templates", ChartBuilderTemplates.all(),
            "max_steps", ChartBuilder.MAX_STEPS, "max_levels", ChartBuilder.MAX_LEVELS, "version", ChartBuilder.VERSION));
    }

    @PostMapping("/builder/preview")
    public ResponseEntity<ApiResponse<Object>> builderPreview(@AuthenticationPrincipal User u, @RequestBody Map<String, Object> body) {
        return run(() -> chart.preview(u, body));
    }

    @PostMapping("/builder")
    public ResponseEntity<ApiResponse<Object>> builderCreate(@AuthenticationPrincipal User u, @RequestBody Map<String, Object> body) {
        return run(() -> builder.create(u, body));
    }

    @PutMapping("/builder/{id}")
    public ResponseEntity<ApiResponse<Object>> builderUpdate(@AuthenticationPrincipal User u, @PathVariable long id, @RequestBody Map<String, Object> body) {
        return run(() -> builder.update(u, id, body));
    }

    @DeleteMapping("/builder/{id}")
    public ResponseEntity<ApiResponse<Object>> builderDelete(@AuthenticationPrincipal User u, @PathVariable long id) {
        return run(() -> builder.delete(u, id));
    }

    @PutMapping("/builder/{id}/share")
    public ResponseEntity<ApiResponse<Object>> builderShare(@AuthenticationPrincipal User u, @PathVariable long id, @RequestBody Map<String, Object> body) {
        return run(() -> builder.share(u, id, body != null && Boolean.TRUE.equals(body.get("shared"))));
    }

    // ── Condition markers (phase 4) ──

    @GetMapping("/markers")
    public ResponseEntity<ApiResponse<Object>> markerList(@AuthenticationPrincipal User u, @RequestParam(required = false) Long owner) {
        return run(() -> {
            Map<String, Object> m = new java.util.LinkedHashMap<>(markers.list(u, owner));
            m.put("shapes", ChartMarkers.SHAPES); m.put("positions", ChartMarkers.POSITIONS);
            m.put("sizes", ChartMarkers.SIZES); m.put("colours", ChartMarkers.COLOURS); m.put("max_label", ChartMarkers.MAX_LABEL);
            m.put("templates", ChartBuilderTemplates.conditions());
            return m;
        });
    }

    @GetMapping("/markers/run")
    public ResponseEntity<ApiResponse<Object>> markerRun(@AuthenticationPrincipal User u, @RequestParam String symbol,
                                                         @RequestParam(defaultValue = "1D") String tf, @RequestParam(required = false) String before,
                                                         @RequestParam(required = false) Integer count, @RequestParam(defaultValue = "") String rules) {
        return run(() -> markers.run(u, symbol, tf, before, count, rules));
    }

    @PostMapping("/markers")
    public ResponseEntity<ApiResponse<Object>> markerCreate(@AuthenticationPrincipal User u, @RequestBody Map<String, Object> body) {
        return run(() -> markers.create(u, body));
    }

    @PutMapping("/markers/{id}")
    public ResponseEntity<ApiResponse<Object>> markerUpdate(@AuthenticationPrincipal User u, @PathVariable long id, @RequestBody Map<String, Object> body) {
        return run(() -> markers.update(u, id, body));
    }

    @DeleteMapping("/markers/{id}")
    public ResponseEntity<ApiResponse<Object>> markerDelete(@AuthenticationPrincipal User u, @PathVariable long id) {
        return run(() -> markers.delete(u, id));
    }

    // ── Strategies on the chart (phase 5) ──

    @GetMapping("/strategies")
    public ResponseEntity<ApiResponse<Object>> strategyList(@AuthenticationPrincipal User u, @RequestParam(defaultValue = "1D") String tf) {
        return run(() -> strategies.list(u, tf));
    }

    @GetMapping("/strategies/{id}/run")
    public ResponseEntity<ApiResponse<Object>> strategyRun(@AuthenticationPrincipal User u, @PathVariable long id, @RequestParam String symbol,
                                                           @RequestParam(defaultValue = "1D") String tf, @RequestParam(required = false) String before,
                                                           @RequestParam(required = false) Integer count, @RequestParam(required = false) String ignore,
                                                           @RequestParam(required = false) Long run) {
        return run(() -> strategies.run(u, id, symbol, tf, before, count, ignore, run));
    }

    // ── Telegram alerts (phase 6) ──

    @GetMapping("/alerts")
    public ResponseEntity<ApiResponse<Object>> alertList(@AuthenticationPrincipal User u, @RequestParam(required = false) Long owner) {
        return run(() -> alerts.list(u, owner));
    }

    @PostMapping("/alerts")
    public ResponseEntity<ApiResponse<Object>> alertCreate(@AuthenticationPrincipal User u, @RequestBody Map<String, Object> body) {
        return run(() -> alerts.create(u, body));
    }

    @DeleteMapping("/alerts/{id}")
    public ResponseEntity<ApiResponse<Object>> alertDelete(@AuthenticationPrincipal User u, @PathVariable long id) {
        return run(() -> alerts.delete(u, id));
    }

    @GetMapping("/alerts/{id}/preview")
    public ResponseEntity<ApiResponse<Object>> alertPreview(@AuthenticationPrincipal User u, @PathVariable long id) {
        return run(() -> alerts.preview(u, id));
    }

    @PostMapping("/alerts/{id}/check")
    public ResponseEntity<ApiResponse<Object>> alertCheck(@AuthenticationPrincipal User u, @PathVariable long id) {
        return run(() -> alerts.checkNow(u, id));
    }

    private ResponseEntity<ApiResponse<Object>> run(Supplier<Object> body) {
        try {
            return ResponseEntity.ok(ApiResponse.ok(body.get()));
        } catch (AccessDeniedException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error("CH-404", "Not found."));
        } catch (IllegalArgumentException | IllegalStateException e) {
            wordsLog.note(e, "Chart");
            return ResponseEntity.badRequest().body(ApiResponse.error("CH-001", e.getMessage()));
        }
    }
}
