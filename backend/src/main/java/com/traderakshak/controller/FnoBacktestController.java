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
    private final FnoBtRunService runs;
    private final FnoBtResultService results;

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

    // ──────────────────────────────────────────────────────────────────── runs

    /** What a run would cost, before anything starts. */
    @PostMapping("/estimate")
    public ResponseEntity<ApiResponse<Map<String, Object>>> estimate(@AuthenticationPrincipal User user,
                                                                    @RequestBody Map<String, Object> body) {
        Request r = Request.of(body, configs, user);
        if (r.fault != null) return ResponseEntity.ok(ApiResponse.error("BAD_REQUEST", r.fault));
        return ResponseEntity.ok(ApiResponse.ok(runs.estimate(r.cfg, r.opens, r.closes)));
    }

    /** Starts a run. The work happens on a background thread; poll {@code /runs/{id}} for progress. */
    @PostMapping("/runs")
    public ResponseEntity<ApiResponse<Map<String, Object>>> startRun(@AuthenticationPrincipal User user,
                                                                    @RequestBody Map<String, Object> body) {
        Request r = Request.of(body, configs, user);
        if (r.fault != null) return ResponseEntity.ok(ApiResponse.error("BAD_REQUEST", r.fault));
        Map<String, Object> started = runs.start(user, r.name, r.cfg, r.opens, r.closes, r.configId);
        return ResponseEntity.ok(ApiResponse.ok(started));
    }

    @GetMapping("/runs")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> listRuns(@AuthenticationPrincipal User user,
                                                                          @RequestParam(defaultValue = "25") int limit) {
        return ResponseEntity.ok(ApiResponse.ok(runs.runs(user, limit)));
    }

    @GetMapping("/runs/{id}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> runStatus(@AuthenticationPrincipal User user,
                                                                      @PathVariable long id) {
        Map<String, Object> st = runs.status(user, id);
        return st == null ? notFound() : ResponseEntity.ok(ApiResponse.ok(st));
    }

    @PostMapping("/runs/{id}/stop")
    public ResponseEntity<ApiResponse<Map<String, Object>>> stopRun(@AuthenticationPrincipal User user,
                                                                    @PathVariable long id) {
        return ResponseEntity.ok(ApiResponse.ok(Map.of("stopping", runs.stop(user, id))));
    }

    // ───────────────────────────────────────────────────────────────── results

    @GetMapping("/runs/{id}/combinations")
    public ResponseEntity<ApiResponse<Map<String, Object>>> combinations(@AuthenticationPrincipal User user,
                                                                         @PathVariable long id,
                                                                         @RequestParam(defaultValue = "netProfit") String sortBy,
                                                                         @RequestParam(defaultValue = "0") int minTrades) {
        Map<String, Object> m = results.combinations(user, id, sortBy, minTrades);
        return m == null ? notFound() : ResponseEntity.ok(ApiResponse.ok(m));
    }

    @GetMapping("/runs/{id}/heatmap")
    public ResponseEntity<ApiResponse<Map<String, Object>>> heatmap(@AuthenticationPrincipal User user,
                                                                    @PathVariable long id,
                                                                    @RequestParam(defaultValue = "netProfit") String metric) {
        Map<String, Object> m = results.heatmap(user, id, metric);
        return m == null ? notFound() : ResponseEntity.ok(ApiResponse.ok(m));
    }

    @GetMapping("/runs/{id}/combinations/{cid}/trades")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> trades(@AuthenticationPrincipal User user,
                                                                         @PathVariable long id,
                                                                         @PathVariable long cid,
                                                                         @RequestParam(defaultValue = "5000") int limit) {
        List<Map<String, Object>> t = results.trades(user, id, cid, limit);
        return t == null
            ? ResponseEntity.ok(ApiResponse.error("NOT_FOUND", "No such run."))
            : ResponseEntity.ok(ApiResponse.ok(t));
    }

    @GetMapping("/runs/{id}/combinations/{cid}/curve")
    public ResponseEntity<ApiResponse<Map<String, Object>>> curve(@AuthenticationPrincipal User user,
                                                                  @PathVariable long id, @PathVariable long cid) {
        Map<String, Object> m = results.curve(user, id, cid);
        return m == null ? notFound() : ResponseEntity.ok(ApiResponse.ok(m));
    }

    @GetMapping("/runs/{id}/combinations/{cid}/by-stock")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> byStock(@AuthenticationPrincipal User user,
                                                                          @PathVariable long id, @PathVariable long cid) {
        List<Map<String, Object>> m = results.byStock(user, id, cid);
        return m == null
            ? ResponseEntity.ok(ApiResponse.error("NOT_FOUND", "No such run."))
            : ResponseEntity.ok(ApiResponse.ok(m));
    }

    /** The trade list as CSV. Excel opens it, and it is the same rows the screen shows. */
    @GetMapping(value = "/runs/{id}/combinations/{cid}/export.csv", produces = "text/csv")
    public ResponseEntity<String> exportCsv(@AuthenticationPrincipal User user,
                                            @PathVariable long id, @PathVariable long cid) {
        List<Map<String, Object>> rows = results.trades(user, id, cid, 20_000);
        if (rows == null) return ResponseEntity.notFound().build();
        String csv = FnoBtExport.csv(rows, universe.historicalEligibilityNote());
        return ResponseEntity.ok()
            .header("Content-Disposition", "attachment; filename=\"fno-study-" + id + "-" + cid + ".csv\"")
            .body(csv);
    }

    private static <T> ResponseEntity<ApiResponse<T>> notFound() {
        return ResponseEntity.ok(ApiResponse.error("NOT_FOUND", "No such run."));
    }

    /**
     * One request's worth of settings, whether it named a saved configuration or carried its own.
     *
     * <p>Rules come from the request, so a reader may tick a subset without saving first. Where the
     * request names a saved configuration its parameters are the base and the request's override
     * them, which is what lets the screen run an edited configuration before it is saved.
     */
    private static final class Request {
        FnoBtConfig cfg;
        List<FnoBtConfig.Rule> opens = List.of();
        List<FnoBtConfig.Rule> closes = List.of();
        String name;
        Long configId;
        String fault;

        @SuppressWarnings("unchecked")
        static Request of(Map<String, Object> body, FnoBtConfigService configs, User user) {
            Request r = new Request();
            if (body == null) { r.fault = "No settings were sent."; return r; }
            r.configId = body.get("configId") instanceof Number n ? n.longValue() : null;
            r.name = body.get("name") == null ? null : String.valueOf(body.get("name"));

            FnoBtConfig base = FnoBtConfig.withDefaults();
            if (r.configId != null) {
                Map<String, Object> saved = configs.read(user, r.configId);
                if (saved == null) { r.fault = "No such configuration."; return r; }
                base = configs.toEngineConfig(saved);
                if (r.name == null || r.name.isBlank()) r.name = String.valueOf(saved.get("name"));
            }
            final FnoBtConfig cfg = base;
            if (body.get("params") instanceof Map<?, ?> pm)
                pm.forEach((k, v) -> cfg.put(String.valueOf(k), v == null ? null : String.valueOf(v)));

            LocalDate from = parse(String.valueOf(body.get("from")));
            LocalDate to = parse(String.valueOf(body.get("to")));
            if (from == null || to == null) { r.fault = "Choose a from and a to date."; return r; }
            cfg.range(from, to);

            if (body.get("symbols") instanceof List<?> syms)
                cfg.symbols(syms.stream().map(String::valueOf).map(String::trim)
                    .filter(x -> !x.isEmpty()).map(String::toUpperCase).toList());

            r.opens = rules(body.get("openRules"), "OPEN");
            r.closes = rules(body.get("closeRules"), "CLOSE");
            if (body.get("screenRules") instanceof List<?>)
                rules(body.get("screenRules"), "SCREEN").forEach(cfg::addRule);

            r.cfg = cfg;
            return r;
        }

        static List<FnoBtConfig.Rule> rules(Object raw, String side) {
            if (!(raw instanceof List<?> list)) return List.of();
            List<FnoBtConfig.Rule> out = new java.util.ArrayList<>();
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> m)) continue;
                if (Boolean.FALSE.equals(m.get("enabled"))) continue;
                out.add(new FnoBtConfig.Rule(side,
                    str(m.get("left"), "K"), str(m.get("operator"), "CROSSES_BELOW"), str(m.get("right"), "LEVEL"),
                    dbl(m.get("level")), dbl(m.get("guard")),
                    m.get("group") instanceof Number n ? n.intValue() : 0,
                    Boolean.TRUE.equals(m.get("anyOf")), true,
                    m.get("label") == null ? null : String.valueOf(m.get("label"))));
            }
            return out;
        }

        static String str(Object o, String fallback) {
            String v = o == null ? "" : String.valueOf(o).trim();
            return v.isEmpty() ? fallback : v;
        }

        static Double dbl(Object o) {
            if (o == null) return null;
            if (o instanceof Number n) return n.doubleValue();
            try { return Double.parseDouble(String.valueOf(o).trim()); } catch (RuntimeException e) { return null; }
        }
    }
}
