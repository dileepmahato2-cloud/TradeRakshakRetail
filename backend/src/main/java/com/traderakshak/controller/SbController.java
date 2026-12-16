package com.traderakshak.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.security.StrategyBuilderFlag;
import com.traderakshak.service.strategybuilder.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The new Strategy Builder's addresses. The contract is tools/strategy-builder/API.md; who may call what is
 * access/endpoints.txt. Every method passes the caller's own id down, and the services look nowhere else.
 */
@RestController @RequestMapping("/sb") @RequiredArgsConstructor
public class SbController {

    private final StrategyBuilderFlag flag;
    private final SbEngine engine;
    private final SbMarketData market;
    private final SbStrategies strategies;
    private final SbRuns runs;
    private final SbPaper paper;
    private volatile JsonNode catalog;

    /** Runs before every method: while the module is switched off there is nothing here. */
    @ModelAttribute
    void switchedOn() { if (!flag.on()) throw new SbException(404, "Not found."); }

    @ExceptionHandler(SbException.class)
    public ResponseEntity<Map<String, Object>> refused(SbException e) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("success", false);
        b.put("errorCode", "SB-" + e.getStatus());
        b.put("message", e.getMessage());
        if (e.getDetails() != null) b.put("details", e.getDetails());
        return ResponseEntity.status(e.getStatus()).contentType(MediaType.APPLICATION_JSON).body(b);
    }

    private static ResponseEntity<ApiResponse<Object>> ok(Object data) { return ResponseEntity.ok(ApiResponse.ok(data)); }

    private static long id(User u) {
        if (u == null || u.getId() == null) throw new SbException(401, "Please sign in.");
        return u.getId();
    }

    private static boolean flagOf(JsonNode body, String name) {
        if (!body.path(name).isBoolean()) throw new SbException(400, name + " must be true or false.");
        return body.get(name).asBoolean();
    }

    // ── Catalogue, checks ────────────────────────────────────────────────────

    @GetMapping("/catalog/indicators")
    public ResponseEntity<ApiResponse<Object>> indicators() {
        if (catalog == null) catalog = engine.ask(Map.of("op", "catalog"));
        return ok(catalog);
    }

    @GetMapping("/config")
    public ResponseEntity<ApiResponse<Object>> config() { return ok(runs.config()); }

    @GetMapping("/data/symbols")
    public ResponseEntity<ApiResponse<Object>> symbols(@RequestParam(defaultValue = "") String q) { return ok(market.search(q.length() > 60 ? q.substring(0, 60) : q)); }

    @PostMapping("/data/coverage")
    public ResponseEntity<ApiResponse<Object>> coverage(@RequestBody JsonNode body) { return ok(runs.coverage(body)); }

    @PostMapping("/strategies/validate")
    public ResponseEntity<ApiResponse<Object>> validate(@RequestBody JsonNode body) { return ok(strategies.validate(body)); }

    // ── Strategies ───────────────────────────────────────────────────────────

    @GetMapping("/strategies")
    public ResponseEntity<ApiResponse<Object>> list(@AuthenticationPrincipal User u) { return ok(strategies.list(id(u))); }

    @PostMapping("/strategies")
    public ResponseEntity<ApiResponse<Object>> create(@RequestBody JsonNode body, @AuthenticationPrincipal User u) { return ok(strategies.create(id(u), body)); }

    @GetMapping("/strategies/{id}")
    public ResponseEntity<ApiResponse<Object>> get(@PathVariable String id, @AuthenticationPrincipal User u) { return ok(strategies.withVersion(id(u), id)); }

    @PutMapping("/strategies/{id}")
    public ResponseEntity<ApiResponse<Object>> saveVersion(@PathVariable String id, @RequestBody JsonNode body, @AuthenticationPrincipal User u) { return ok(strategies.saveVersion(id(u), id, body)); }

    @PutMapping("/strategies/{id}/draft")
    public ResponseEntity<ApiResponse<Object>> saveDraft(@PathVariable String id, @RequestBody JsonNode body, @AuthenticationPrincipal User u) { return ok(strategies.saveDraft(id(u), id, body)); }

    @PostMapping("/strategies/{id}/duplicate")
    public ResponseEntity<ApiResponse<Object>> duplicate(@PathVariable String id, @AuthenticationPrincipal User u) { return ok(strategies.duplicate(id(u), id)); }

    @PutMapping("/strategies/{id}/watched")
    public ResponseEntity<ApiResponse<Object>> watched(@PathVariable String id, @RequestBody JsonNode body, @AuthenticationPrincipal User u) { return ok(strategies.setWatched(id(u), id, flagOf(body, "watched"))); }

    @PutMapping("/strategies/{id}/archived")
    public ResponseEntity<ApiResponse<Object>> archived(@PathVariable String id, @RequestBody JsonNode body, @AuthenticationPrincipal User u) { return ok(strategies.setArchived(id(u), id, flagOf(body, "archived"))); }

    @DeleteMapping("/strategies/{id}")
    public ResponseEntity<ApiResponse<Object>> remove(@PathVariable String id, @AuthenticationPrincipal User u) { strategies.remove(id(u), id); return ok(null); }

    @GetMapping("/strategies/{id}/versions")
    public ResponseEntity<ApiResponse<Object>> versions(@PathVariable String id, @RequestParam(required = false) String compare, @AuthenticationPrincipal User u) { return ok(strategies.history(id(u), id, compare)); }

    @PostMapping("/strategies/{id}/versions/{versionId}/restore")
    public ResponseEntity<ApiResponse<Object>> restore(@PathVariable String id, @PathVariable String versionId, @AuthenticationPrincipal User u) { return ok(strategies.restore(id(u), id, versionId)); }

    @GetMapping("/strategies/{id}/tunables")
    public ResponseEntity<ApiResponse<Object>> tunables(@PathVariable String id, @AuthenticationPrincipal User u) { return ok(runs.tunables(id(u), id)); }

    // ── Backtests ────────────────────────────────────────────────────────────

    @PostMapping("/backtests")
    public ResponseEntity<ApiResponse<Object>> startBacktest(@RequestBody JsonNode body, @AuthenticationPrincipal User u) { return ok(runs.startBacktest(id(u), body)); }

    @GetMapping("/backtests")
    public ResponseEntity<ApiResponse<Object>> backtests(@RequestParam(required = false) String strategyId, @AuthenticationPrincipal User u) { return ok(runs.runs(id(u), strategyId)); }

    @GetMapping("/backtests/{runId}")
    public ResponseEntity<ApiResponse<Object>> backtest(@PathVariable String runId, @AuthenticationPrincipal User u) { return ok(runs.run(id(u), runId)); }

    @GetMapping("/backtests/{runId}/trades")
    public ResponseEntity<?> trades(@PathVariable String runId, @RequestParam Map<String, String> q, @AuthenticationPrincipal User u) {
        JsonNode page = runs.trades(id(u), runId, q);
        if (!"csv".equals(q.get("format"))) return ok(page);
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"backtest-" + runId.replaceAll("[^A-Za-z0-9]", "") + "-trades.csv\"")
            .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8)).body(("﻿" + runs.csv(page.get("trades"))).getBytes(StandardCharsets.UTF_8));
    }

    @PostMapping("/backtests/{runId}/cancel")
    public ResponseEntity<ApiResponse<Object>> cancelBacktest(@PathVariable String runId, @AuthenticationPrincipal User u) { runs.cancel("backtest_run", id(u), runId); return ok(null); }

    @DeleteMapping("/backtests/{runId}")
    public ResponseEntity<ApiResponse<Object>> removeBacktest(@PathVariable String runId, @AuthenticationPrincipal User u) { runs.remove("backtest_run", id(u), runId); return ok(null); }

    // ── Optimisation ─────────────────────────────────────────────────────────

    @PostMapping("/optimizations")
    public ResponseEntity<ApiResponse<Object>> startOptimization(@RequestBody JsonNode body, @AuthenticationPrincipal User u) { return ok(runs.startOptimization(id(u), body)); }

    @GetMapping("/optimizations")
    public ResponseEntity<ApiResponse<Object>> optimizations(@AuthenticationPrincipal User u) { return ok(runs.optimizations(id(u))); }

    @GetMapping("/optimizations/{id}")
    public ResponseEntity<ApiResponse<Object>> optimization(@PathVariable String id, @AuthenticationPrincipal User u) { return ok(runs.optimization(id(u), id)); }

    @PostMapping("/optimizations/{id}/cancel")
    public ResponseEntity<ApiResponse<Object>> cancelOptimization(@PathVariable String id, @AuthenticationPrincipal User u) { runs.cancel("optimization_job", id(u), id); return ok(null); }

    @PostMapping("/optimizations/{id}/variants")
    public ResponseEntity<ApiResponse<Object>> variant(@PathVariable String id, @RequestBody JsonNode body, @AuthenticationPrincipal User u) { return ok(runs.saveVariant(id(u), id, body.get("values"))); }

    @DeleteMapping("/optimizations/{id}")
    public ResponseEntity<ApiResponse<Object>> removeOptimization(@PathVariable String id, @AuthenticationPrincipal User u) { runs.remove("optimization_job", id(u), id); return ok(null); }

    // ── Paper trading: simulated only ────────────────────────────────────────

    @PostMapping("/paper/{versionId}/start")
    public ResponseEntity<ApiResponse<Object>> startPaper(@PathVariable String versionId, @AuthenticationPrincipal User u) { return ok(paper.start(id(u), versionId)); }

    @PostMapping("/paper/{versionId}/stop")
    public ResponseEntity<ApiResponse<Object>> stopPaper(@PathVariable String versionId, @AuthenticationPrincipal User u) { return ok(paper.stop(id(u), versionId)); }

    @GetMapping("/paper/sessions")
    public ResponseEntity<ApiResponse<Object>> sessions(@AuthenticationPrincipal User u) { return ok(paper.sessions(id(u))); }

    @GetMapping("/paper/sessions/{id}")
    public ResponseEntity<ApiResponse<Object>> session(@PathVariable String id, @AuthenticationPrincipal User u) { return ok(paper.session(id(u), id)); }

    @PostMapping("/paper/sessions/{id}/pause")
    public ResponseEntity<ApiResponse<Object>> pausePaper(@PathVariable String id, @AuthenticationPrincipal User u) { return ok(paper.pause(id(u), id)); }

    @PostMapping("/paper/sessions/{id}/resume")
    public ResponseEntity<ApiResponse<Object>> resumePaper(@PathVariable String id, @AuthenticationPrincipal User u) { return ok(paper.resume(id(u), id)); }

    @DeleteMapping("/paper/sessions/{id}")
    public ResponseEntity<ApiResponse<Object>> removePaper(@PathVariable String id, @AuthenticationPrincipal User u) { paper.remove(id(u), id); return ok(null); }

    // ── Progress ─────────────────────────────────────────────────────────────

    @GetMapping("/activity")
    public ResponseEntity<ApiResponse<Object>> activity(@RequestParam(required = false) String since, @AuthenticationPrincipal User u) { return ok(paper.activity(id(u), since)); }
}
