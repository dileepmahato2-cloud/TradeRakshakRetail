package com.traderakshak.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.service.fnosbt.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.*;

/**
 * F&amp;O Volume, Short Selling Strategy Backtesting: the owner's prototype, served inside the app.
 * Every address needs {@code fno_signals.view}, the key the F&amp;O Volume screen already uses, and every
 * record is filtered by the signed-in login. The existing F&amp;O Volume screen, its Backtesting study
 * and their addresses are untouched.
 */
@RestController
@RequestMapping("/fno/short-backtest")
@RequiredArgsConstructor
public class FnoShortBacktestController {

    private final FnoSbtData data;
    private final FnoSbtStore store;
    private final FnoSbtJobs jobs;
    private final FnoSbtRead read;

    /** The F&amp;O list for {@code TradeRakshakAdapter.getUniverse}. */
    @GetMapping("/universe")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> universe() {
        return ResponseEntity.ok(ApiResponse.ok(data.universe()));
    }

    /**
     * Candles for {@code TradeRakshakAdapter.getCandles}, for every F&amp;O stock at once (one request
     * instead of one per stock). Times are IST. Intervals other than 60 and 1440 have no stored data.
     */
    @GetMapping("/candles")
    public ResponseEntity<ApiResponse<Map<String, List<Object[]>>>> candles(@RequestParam int interval,
                                                                           @RequestParam(required = false) String to) {
        List<String> symbols = data.universe().stream().map(m -> (String) m.get("symbol")).toList();
        return ResponseEntity.ok(ApiResponse.ok(data.candles(symbols, interval, to)));
    }

    @GetMapping("/configs")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> configs(@AuthenticationPrincipal User u) {
        return ResponseEntity.ok(ApiResponse.ok(store.configs(u.getId())));
    }

    @PostMapping("/configs")
    public ResponseEntity<ApiResponse<Map<String, Object>>> create(@AuthenticationPrincipal User u, @RequestBody JsonNode b) {
        return ResponseEntity.ok(ApiResponse.ok(store.create(u.getId(), b.path("name").asText(""), b.path("cfg").toString())));
    }

    @PutMapping("/configs/{id}")
    public ResponseEntity<ApiResponse<Boolean>> update(@AuthenticationPrincipal User u, @PathVariable long id, @RequestBody JsonNode b) {
        boolean ok = store.update(u.getId(), id, b.path("name").asText("Untitled"), b.path("cfg").toString());
        return ok ? ResponseEntity.ok(ApiResponse.ok(true)) : notFound();
    }

    @DeleteMapping("/configs/{id}")
    public ResponseEntity<ApiResponse<Boolean>> deleteConfig(@AuthenticationPrincipal User u, @PathVariable long id) {
        return store.delete(u.getId(), id) ? ResponseEntity.ok(ApiResponse.ok(true)) : notFound();
    }

    @GetMapping("/draft")
    public ResponseEntity<ApiResponse<Map<String, Object>>> draft(@AuthenticationPrincipal User u) {
        return ResponseEntity.ok(ApiResponse.ok(store.draft(u.getId())));
    }

    @PutMapping("/draft")
    public ResponseEntity<ApiResponse<Boolean>> saveDraft(@AuthenticationPrincipal User u, @RequestBody JsonNode b) {
        Long id = idOf(b.path("id"));
        store.saveDraft(u.getId(), id, b.path("cfg").toString());
        return ResponseEntity.ok(ApiResponse.ok(true));
    }

    /** Starts a background run. Body: {name, configId, cfg, stocks:[{s,n,lot,from,to}]}. */
    @PostMapping("/runs")
    public ResponseEntity<ApiResponse<Map<String, Object>>> start(@AuthenticationPrincipal User u, @RequestBody JsonNode b) {
        try {
            Long cid = idOf(b.path("configId"));
            long id = jobs.start(u.getId(), cid, b.path("name").asText(""), b.get("cfg"), b.get("stocks"));
            return ResponseEntity.ok(ApiResponse.ok(Map.of("id", id)));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error("FNO_SBT_RUN", e.getMessage()));
        }
    }

    @GetMapping("/runs")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> runs(@AuthenticationPrincipal User u) {
        return ResponseEntity.ok(ApiResponse.ok(read.runs(u.getId())));
    }

    @GetMapping("/runs/{id}/status")
    public ResponseEntity<ApiResponse<Map<String, Object>>> status(@AuthenticationPrincipal User u, @PathVariable long id) {
        Map<String, Object> m = read.status(u.getId(), id);
        return m == null ? notFound() : ResponseEntity.ok(ApiResponse.ok(m));
    }

    @GetMapping("/runs/{id}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> run(@AuthenticationPrincipal User u, @PathVariable long id) {
        Map<String, Object> m = read.run(u.getId(), id);
        return m == null ? notFound() : ResponseEntity.ok(ApiResponse.ok(m));
    }

    @PostMapping("/runs/{id}/stop")
    public ResponseEntity<ApiResponse<Boolean>> stop(@AuthenticationPrincipal User u, @PathVariable long id) {
        return ResponseEntity.ok(ApiResponse.ok(jobs.stop(u.getId(), id)));
    }

    @DeleteMapping("/runs/{id}")
    public ResponseEntity<ApiResponse<Boolean>> deleteRun(@AuthenticationPrincipal User u, @PathVariable long id) {
        return read.delete(u.getId(), id) ? ResponseEntity.ok(ApiResponse.ok(true)) : notFound();
    }

    @GetMapping("/runs/{id}/results/{rid}/trades")
    public ResponseEntity<ApiResponse<List<List<Object>>>> trades(@AuthenticationPrincipal User u, @PathVariable long id, @PathVariable long rid) {
        List<List<Object>> t = read.trades(u.getId(), id, rid);
        return t == null ? notFound() : ResponseEntity.ok(ApiResponse.ok(t));
    }

    /** An id sent as a number or as text (the screen keeps ids as text); anything else is no id. */
    static Long idOf(JsonNode n) {
        if (n == null || n.isNull() || n.isMissingNode()) return null;
        if (n.isIntegralNumber()) return n.asLong();
        String t = n.asText("").trim();
        return t.matches("\\d{1,18}") ? Long.valueOf(t) : null;
    }

    private static <T> ResponseEntity<ApiResponse<T>> notFound() {
        return ResponseEntity.status(404).body(ApiResponse.error("NOT_FOUND", "Not found, or not yours."));
    }
}
