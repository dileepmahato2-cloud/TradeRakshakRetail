package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.service.platform.PlatformConfigService;
import com.traderakshak.security.PermissionService;
import com.traderakshak.service.DataLagService;
import com.traderakshak.service.chart.ChartService;
import com.traderakshak.service.rules.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.*;
import java.util.function.Supplier;

/**
 * The shared Strategy Builder's rules: saved strategies, chart condition markers and their alerts, the
 * Scanner, and the per-role limits. The permission of each address is in endpoints.txt; who sees which
 * record is decided in the services from the account. A record this login may not see answers "not found".
 */
@RestController
@RequestMapping("/rules")
@RequiredArgsConstructor
public class RuleController {

    private final RuleEngine engine;
    private final PlatformConfigService platform;
    private final RuleLimits limits;
    private final RuleStrategyService strategies;
    private final ConditionMarkerService markers;
    private final ConditionAlertService alerts;
    private final RuleScanService scanner;
    private final ScanExportService scanExport;
    private final ScanAlertService scanAlerts;
    private final CandleQualityService dataQuality;
    private final TimeframeRegistryService timeframes;
    private final ChartService chart;
    private final DataLagService dataLag;
    private final PermissionService permissions;
    private final com.traderakshak.service.insights.WordsRejectionLog wordsLog;
    private final AmfiMarketCapService amfi;

    // ── AMFI market-cap list (administrators) ──

    /** The AMFI list in force: its date, size and how many NSE stocks it matches; or that none is loaded. */
    @GetMapping("/amfi")
    public ResponseEntity<ApiResponse<Object>> amfiStatus(@AuthenticationPrincipal User u) {
        return run(amfi::status);
    }

    /** Uploads AMFI's file (xlsx, xls or csv) with the date it is as on; it becomes the list in force. */
    @PostMapping(value = "/amfi", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<Object>> amfiUpload(@AuthenticationPrincipal User u,
                                                          @RequestParam("file") org.springframework.web.multipart.MultipartFile file,
                                                          @RequestParam("as_on") String asOn) {
        return run(() -> {
            byte[] bytes;
            try { bytes = file.getBytes(); } catch (java.io.IOException e) { throw new IllegalArgumentException("The file could not be read."); }
            return amfi.upload(u, bytes, file.getOriginalFilename(), asOn);
        });
    }

    /** The engine's catalogue (indicators, functions, comparators, library), this login's limits and switches, data source and lag. */
    @GetMapping("/meta")
    public ResponseEntity<ApiResponse<Object>> meta(@AuthenticationPrincipal User u) {
        return run(() -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("catalog", engine.catalog());
            m.put("limits", limits.of(u).toMap());
            m.put("can_build", permissions.can(u, ConditionMarkerService.BUILD));
            m.put("can_save", permissions.can(u, RuleStrategyService.SAVE));
            m.put("can_share", permissions.can(u, RuleStrategyService.SHARE));
            m.put("can_alert", permissions.can(u, ConditionMarkerService.ALERT));
            m.put("source", chart.sourceLabel());
            m.put("demo", chart.demoData());
            m.put("data_lag", dataLag.cutoffFor(u).toMap());
            m.put("timeframes", Map.of("CASH", timeframes.forUser(u, "CASH"), "FUTURES", timeframes.forUser(u, "FUTURES")));
            m.put("segments", RuleScanService.segmentsFor(limits.of(u), platform.enabledSegments()));
            m.put("is_super_admin", u != null && u.isSuperAdmin());
            m.put("universes", RuleScanService.UNIVERSES);
            return m;
        });
    }

    /** Checks a rule as the server would before saving: plain-English text and problems. */
    @PostMapping("/check")
    public ResponseEntity<ApiResponse<Object>> check(@AuthenticationPrincipal User u, @RequestBody Map<String, Object> body) {
        return run(() -> {
            var rule = engine.rule(body == null ? null : body.get("definition"));
            String tf = body == null || body.get("timeframe") == null ? null : RuleScanService.engineTf(body.get("timeframe").toString());
            List<String> ignore = new ArrayList<>();
            if (body != null && body.get("ignored_clauses") instanceof List<?> l) for (Object o : l) ignore.add(String.valueOf(o));
            RuleEngine.Check c = engine.check(rule, tf, limits.of(u), ignore);
            return Map.of("text", c.text(), "problems", c.problems(), "engine", c.engineRan());
        });
    }

    // ── Saved strategies ──

    @GetMapping("/strategies")
    public ResponseEntity<ApiResponse<Object>> strategyList(@AuthenticationPrincipal User u, @RequestParam(required = false) Long owner) {
        return run(() -> strategies.list(u, owner));
    }

    @PostMapping("/strategies")
    public ResponseEntity<ApiResponse<Object>> strategyCreate(@AuthenticationPrincipal User u, @RequestBody Map<String, Object> body) {
        return run(() -> strategies.create(u, body));
    }

    @PutMapping("/strategies/{id}")
    public ResponseEntity<ApiResponse<Object>> strategyUpdate(@AuthenticationPrincipal User u, @PathVariable long id, @RequestBody Map<String, Object> body) {
        return run(() -> strategies.update(u, id, body));
    }

    @DeleteMapping("/strategies/{id}")
    public ResponseEntity<ApiResponse<Object>> strategyDelete(@AuthenticationPrincipal User u, @PathVariable long id) {
        return run(() -> strategies.delete(u, id));
    }

    @PutMapping("/strategies/{id}/share")
    public ResponseEntity<ApiResponse<Object>> strategyShare(@AuthenticationPrincipal User u, @PathVariable long id, @RequestBody Map<String, Object> body) {
        return run(() -> strategies.share(u, id, body));
    }

    /** A heart on a shared scan; DELETE takes it back. */
    @PostMapping("/strategies/{id}/like")
    public ResponseEntity<ApiResponse<Object>> strategyLike(@AuthenticationPrincipal User u, @PathVariable long id) {
        return run(() -> strategies.like(u, id, true));
    }

    @DeleteMapping("/strategies/{id}/like")
    public ResponseEntity<ApiResponse<Object>> strategyUnlike(@AuthenticationPrincipal User u, @PathVariable long id) {
        return run(() -> strategies.like(u, id, false));
    }

    /**
     * Mark a scan's filters as the platform's own, or stop doing so (V135). Super Admin only - the
     * service checks that again, so the address cannot be reached by guessing it.
     */
    @PutMapping("/strategies/{id}/protected")
    public ResponseEntity<ApiResponse<Object>> strategyProtected(@AuthenticationPrincipal User u, @PathVariable long id,
                                                                 @RequestBody Map<String, Object> body) {
        return run(() -> strategies.setProtected(u, id, Boolean.parseBoolean(String.valueOf(body.get("protected")))));
    }

    /** Clone: a private copy, owned by this login, of a scan it may see. */
    @PostMapping("/strategies/{id}/clone")
    public ResponseEntity<ApiResponse<Object>> strategyClone(@AuthenticationPrincipal User u, @PathVariable long id) {
        return run(() -> strategies.copy(u, id));
    }

    // ── Scan alerts ──

    @GetMapping("/strategies/{id}/alert")
    public ResponseEntity<ApiResponse<Object>> scanAlert(@AuthenticationPrincipal User u, @PathVariable long id) {
        return run(() -> scanAlerts.get(u, id));
    }

    @PutMapping("/strategies/{id}/alert")
    public ResponseEntity<ApiResponse<Object>> scanAlertSave(@AuthenticationPrincipal User u, @PathVariable long id, @RequestBody Map<String, Object> body) {
        return run(() -> scanAlerts.save(u, id, body));
    }

    @DeleteMapping("/strategies/{id}/alert")
    public ResponseEntity<ApiResponse<Object>> scanAlertDelete(@AuthenticationPrincipal User u, @PathVariable long id) {
        return run(() -> scanAlerts.delete(u, id));
    }

    @GetMapping("/strategies/{id}/alert/history")
    public ResponseEntity<ApiResponse<Object>> scanAlertHistory(@AuthenticationPrincipal User u, @PathVariable long id) {
        return run(() -> scanAlerts.history(u, id));
    }

    @PostMapping("/strategies/{id}/alert/check")
    public ResponseEntity<ApiResponse<Object>> scanAlertCheck(@AuthenticationPrincipal User u, @PathVariable long id) {
        return run(() -> scanAlerts.checkNow(u, id));
    }

    // ── Condition markers ──

    @GetMapping("/markers")
    public ResponseEntity<ApiResponse<Object>> markerList(@AuthenticationPrincipal User u, @RequestParam(required = false) Long owner) {
        return run(() -> markers.list(u, owner));
    }

    @PostMapping("/markers")
    public ResponseEntity<ApiResponse<Object>> markerCreate(@AuthenticationPrincipal User u, @RequestBody Map<String, Object> body) {
        return run(() -> markers.create(u, body));
    }

    @PutMapping("/markers/order")
    public ResponseEntity<ApiResponse<Object>> markerOrder(@AuthenticationPrincipal User u, @RequestBody Map<String, Object> body) {
        return run(() -> markers.reorder(u, body));
    }

    @PutMapping("/markers/{id}")
    public ResponseEntity<ApiResponse<Object>> markerUpdate(@AuthenticationPrincipal User u, @PathVariable long id, @RequestBody Map<String, Object> body) {
        return run(() -> markers.update(u, id, body));
    }

    @DeleteMapping("/markers/{id}")
    public ResponseEntity<ApiResponse<Object>> markerDelete(@AuthenticationPrincipal User u, @PathVariable long id) {
        return run(() -> markers.delete(u, id));
    }

    @PostMapping("/markers/{id}/copy")
    public ResponseEntity<ApiResponse<Object>> markerCopy(@AuthenticationPrincipal User u, @PathVariable long id) {
        return run(() -> markers.copy(u, id));
    }

    @PutMapping("/markers/{id}/share")
    public ResponseEntity<ApiResponse<Object>> markerShare(@AuthenticationPrincipal User u, @PathVariable long id, @RequestBody Map<String, Object> body) {
        return run(() -> markers.share(u, id, body));
    }

    @PutMapping("/markers/{id}/alert")
    public ResponseEntity<ApiResponse<Object>> markerAlert(@AuthenticationPrincipal User u, @PathVariable long id, @RequestBody Map<String, Object> body) {
        return run(() -> markers.setAlert(u, id, body));
    }

    @GetMapping("/markers/{id}/alerts")
    public ResponseEntity<ApiResponse<Object>> markerAlertHistory(@AuthenticationPrincipal User u, @PathVariable long id) {
        return run(() -> markers.history(u, id));
    }

    @GetMapping("/markers/{id}/alert/preview")
    public ResponseEntity<ApiResponse<Object>> markerAlertPreview(@AuthenticationPrincipal User u, @PathVariable long id) {
        return run(() -> alerts.preview(u, id));
    }

    @PostMapping("/markers/{id}/alert/check")
    public ResponseEntity<ApiResponse<Object>> markerAlertCheck(@AuthenticationPrincipal User u, @PathVariable long id) {
        return run(() -> alerts.checkNow(u, id));
    }

    // ── Scanner ──

    @PostMapping("/scan")
    public ResponseEntity<ApiResponse<Object>> scan(@AuthenticationPrincipal User u, @RequestBody Map<String, Object> body) {
        return run(() -> scanner.scan(u, body));
    }

    /**
     * The stocks table as an .xlsx file: the columns the person chose, in the order they arranged them.
     *
     * <p>The rows are the ones the screen is showing, so the file and the table always agree; see
     * {@link ScanExportService}. Scanning again here could answer differently and name stocks the
     * person never saw.
     */
    @PostMapping("/scan/excel")
    public ResponseEntity<byte[]> scanExcel(@AuthenticationPrincipal User u, @RequestBody Map<String, Object> body) {
        try {
            String title = scanExport.text(body, "title");
            byte[] file = scanExport.workbook(title, scanExport.text(body, "as_of"),
                scanExport.headersOf(body.get("headers")), scanExport.rowsOf(body.get("rows")));
            return ResponseEntity.ok()
                .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION,
                    "attachment; filename=\"" + ScanExportService.fileName(title) + "\"")
                .contentType(org.springframework.http.MediaType.parseMediaType(
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(file);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().build();
        }
    }

    /** Backtest by date: which stocks met the scan on each past closed candle. Nothing about profit or loss. */
    @PostMapping("/backtest")
    public ResponseEntity<ApiResponse<Object>> backtest(@AuthenticationPrincipal User u, @RequestBody Map<String, Object> body) {
        return run(() -> scanner.backtest(u, body));
    }

    // ── Timeframe registry ──

    /** Timeframes of a segment with data behind them; Super Admin also sees the others, marked "No data loaded yet". */
    @GetMapping("/timeframes")
    public ResponseEntity<ApiResponse<Object>> timeframes(@AuthenticationPrincipal User u, @RequestParam(defaultValue = "CASH") String segment) {
        return run(() -> {
            // The segments a scan may be saved with are configuration (market_segment, V134).
            if (!platform.segmentCodes().contains(segment))
                throw new IllegalArgumentException("Choose one of: " + String.join(", ", platform.segmentCodes()).toLowerCase() + ".");
            return timeframes.forUser(u, segment);
        });
    }

    /** "Refresh timeframes": measures the stored candles now (Super Admin). */
    @PostMapping("/timeframes/refresh")
    public ResponseEntity<ApiResponse<Object>> refreshTimeframes(@AuthenticationPrincipal User u) {
        return run(() -> {
            Map<String, Object> r = new LinkedHashMap<>(timeframes.refreshBy(u));
            r.put("CASH", timeframes.forUser(u, "CASH"));
            r.put("FUTURES", timeframes.forUser(u, "FUTURES"));
            return r;
        });
    }

    /** Switches a timeframe on or off for the platform (Super Admin). Body: enabled. */
    @PutMapping("/timeframes/{segment}/{code}")
    public ResponseEntity<ApiResponse<Object>> setTimeframe(@AuthenticationPrincipal User u, @PathVariable String segment,
                                                            @PathVariable String code, @RequestBody Map<String, Object> body) {
        return run(() -> {
            timeframes.setEnabled(u, segment, code, body != null && Boolean.TRUE.equals(body.get("enabled")));
            return timeframes.forUser(u, segment);
        });
    }

    // ── Limits (Super Admin) ──

    @GetMapping("/limits")
    public ResponseEntity<ApiResponse<Object>> limitList(@AuthenticationPrincipal User u) {
        return run(() -> limits.all(u));
    }

    @PutMapping("/limits/{role}")
    public ResponseEntity<ApiResponse<Object>> limitSet(@AuthenticationPrincipal User u, @PathVariable String role, @RequestBody Map<String, Object> body) {
        return run(() -> limits.set(u, role, body));
    }

    /** Data quality of one stored timeframe over recent days (Super Admin, read only, kept ten minutes unless fresh=true). */
    @GetMapping("/data-quality")
    public ResponseEntity<ApiResponse<Object>> dataQuality(@AuthenticationPrincipal User u, @RequestParam(defaultValue = "CASH") String segment,
                                                           @RequestParam String timeframe, @RequestParam(required = false) Integer days,
                                                           @RequestParam(defaultValue = "false") boolean fresh) {
        return run(() -> dataQuality.check(u, segment, timeframe, days, fresh));
    }

    private ResponseEntity<ApiResponse<Object>> run(Supplier<Object> body) {
        try {
            return ResponseEntity.ok(ApiResponse.ok(body.get()));
        } catch (RuleEngine.Busy e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ApiResponse.error("RU-503", e.getMessage()));
        } catch (AccessDeniedException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error("RU-404", "Not found."));
        } catch (SecurityException e) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(ApiResponse.error("RU-403", e.getMessage()));
        } catch (IllegalArgumentException | IllegalStateException e) {
            wordsLog.note(e, "Rules");
            return ResponseEntity.badRequest().body(ApiResponse.error("RU-001", e.getMessage()));
        }
    }
}
