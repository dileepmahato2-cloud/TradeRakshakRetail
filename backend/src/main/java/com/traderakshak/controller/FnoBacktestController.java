package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.service.fnobt.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * F&amp;O Volume, Backtesting study. The live scan is untouched and still answers on its own
 * addresses; this is a second screen beside it.
 *
 * <p>Every address here needs {@code fno_signals.view}, the key the live scan already uses, so no
 * role gains anything by this module existing. Records are filtered by owner inside the services.
 *
 * <p>Design and the measurements behind it:
 * {@code docs/enhancement/10-fno-short-backtest-design.md}.
 */
@RestController
@RequestMapping("/fno/backtest")
@RequiredArgsConstructor
public class FnoBacktestController {

    private final FnoBtCoverageService coverage;
    private final FnoBtConfigService configs;
    private final FnoBtUniverseService universe;

    /**
     * Everything the screen needs to render itself: the F&amp;O universe, which timeframes actually
     * have history, the parameter catalogue with its defaults, and the operator vocabularies.
     *
     * <p>The screen holds no defaults of its own. A parameter added to the catalogue appears here,
     * so the two cannot drift.
     */
    @GetMapping("/meta")
    public ResponseEntity<ApiResponse<Map<String, Object>>> meta(@AuthenticationPrincipal User user) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("universe", universe.current());
        m.put("universeNote", universe.historicalEligibilityNote());
        m.putAll(coverage.summary());
        m.put("params", FnoBtParams.all().stream().map(p -> {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("key", p.key());
            e.put("label", p.label());
            e.put("group", p.group());
            e.put("type", p.type());
            e.put("defaultValue", p.defaultValue());
            e.put("min", p.min());
            e.put("max", p.max());
            e.put("help", p.help());
            return e;
        }).toList());
        m.put("operators", FnoBtParams.operators());
        m.put("priceReferences", FnoBtParams.priceReferences());
        m.put("ruleOperands", FnoBtParams.ruleOperands());
        m.put("ruleOperators", FnoBtParams.ruleOperators());
        m.put("defaultOpenRules", FnoBtRuleDefaults.openRules());
        m.put("defaultCloseRules", FnoBtRuleDefaults.closeRules());
        return ResponseEntity.ok(ApiResponse.ok(m));
    }

    // ───────────────────────────────────────────────────────────── configurations

    @GetMapping("/configs")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> listConfigs(@AuthenticationPrincipal User user) {
        return ResponseEntity.ok(ApiResponse.ok(configs.list(user)));
    }

    @GetMapping("/configs/{id}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> readConfig(@AuthenticationPrincipal User user,
                                                                      @PathVariable long id) {
        Map<String, Object> cfg = configs.read(user, id);
        return cfg == null
            ? ResponseEntity.ok(ApiResponse.error("NOT_FOUND", "No such configuration."))
            : ResponseEntity.ok(ApiResponse.ok(cfg));
    }

    @PostMapping("/configs")
    @SuppressWarnings("unchecked")
    public ResponseEntity<ApiResponse<Map<String, Object>>> saveConfig(@AuthenticationPrincipal User user,
                                                                      @RequestBody Map<String, Object> body) {
        Long id = body.get("id") instanceof Number n ? n.longValue() : null;
        long saved = configs.save(user,
            id,
            String.valueOf(body.getOrDefault("name", "")),
            String.valueOf(body.getOrDefault("description", "")),
            (Map<String, String>) body.get("params"),
            (List<Map<String, Object>>) body.get("rules"));
        return saved < 0
            ? ResponseEntity.ok(ApiResponse.error("NOT_FOUND", "No such configuration."))
            : ResponseEntity.ok(ApiResponse.ok(Map.of("id", saved)));
    }

    @PostMapping("/configs/{id}/duplicate")
    public ResponseEntity<ApiResponse<Map<String, Object>>> duplicateConfig(@AuthenticationPrincipal User user,
                                                                           @PathVariable long id,
                                                                           @RequestBody(required = false) Map<String, Object> body) {
        long copy = configs.duplicate(user, id, body == null ? null : String.valueOf(body.getOrDefault("name", "")));
        return copy < 0
            ? ResponseEntity.ok(ApiResponse.error("NOT_FOUND", "No such configuration."))
            : ResponseEntity.ok(ApiResponse.ok(Map.of("id", copy)));
    }

    @DeleteMapping("/configs/{id}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> deleteConfig(@AuthenticationPrincipal User user,
                                                                        @PathVariable long id) {
        return configs.delete(user, id)
            ? ResponseEntity.ok(ApiResponse.ok(Map.of("deleted", true)))
            : ResponseEntity.ok(ApiResponse.error("NOT_FOUND", "No such configuration."));
    }

    /** Whether a range can be studied on a timeframe, answered before any work is started. */
    @GetMapping("/validate")
    public ResponseEntity<ApiResponse<Map<String, Object>>> validate(@AuthenticationPrincipal User user,
                                                                     @RequestParam String timeframe,
                                                                     @RequestParam String from,
                                                                     @RequestParam String to) {
        LocalDate f = parse(from), t = parse(to);
        String fault = coverage.rangeFault(timeframe, f, t);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", fault == null);
        m.put("fault", fault);
        m.put("sessions", fault != null ? 0 : coverage.sessionsInRange(timeframe, f, t));
        return ResponseEntity.ok(ApiResponse.ok(m));
    }

    private static LocalDate parse(String s) {
        try { return s == null || s.isBlank() ? null : LocalDate.parse(s.trim().substring(0, 10)); }
        catch (RuntimeException e) { return null; }
    }
}
