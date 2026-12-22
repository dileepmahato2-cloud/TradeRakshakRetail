package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.security.AccessGuard;
import com.traderakshak.security.PermissionService;
import com.traderakshak.service.DataView;
import com.traderakshak.service.mhc.*;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDate;
import java.util.*;

/**
 * Prompt 4: Home's Market Health Checkup (Health Score, levels), Sector Strength, the Stock Outlook column,
 * Stock Picks, and Market Data Upload & Backfill. Every address is in access/endpoints.txt; the checks
 * below add what an address alone cannot say (action labels, STOCK_PICKS for Admins too).
 */
@RestController
@Tag(name = "Market Health", description = "Health Score, support and resistance, Sector Strength, Stock Picks, market data loads")
public class MarketHealthController {

    private final HealthScoreService health;
    private final LevelsService levels;
    private final IndexRegistryService registry;
    private final SectorService sectors;
    private final StockOutlookService outlook;
    private final StockPicksService picks;
    private final MarketDataLoader loader;
    private final MarketUploadService uploads;
    private final MarketHealthPipeline pipeline;
    private final PermissionService permissions;
    private final IndustryFetchService industryFetch;
    private final com.traderakshak.service.AuditLog audit;

    public MarketHealthController(HealthScoreService health, LevelsService levels, IndexRegistryService registry, SectorService sectors,
                                  StockOutlookService outlook, StockPicksService picks, MarketDataLoader loader, MarketUploadService uploads,
                                  MarketHealthPipeline pipeline, PermissionService permissions, IndustryFetchService industryFetch,
                                  com.traderakshak.service.AuditLog audit) {
        this.health = health; this.levels = levels; this.registry = registry; this.sectors = sectors; this.outlook = outlook;
        this.picks = picks; this.loader = loader; this.uploads = uploads; this.pipeline = pipeline; this.permissions = permissions; this.audit = audit;
        this.industryFetch = industryFetch;
    }

    static final String DISCLAIMER = "Sector Strength describes how an industry's stocks have moved against the market. It is not a buy or sell "
        + "recommendation, and past results do not promise future ones.";

    private boolean actions(User u) {
        String role = PermissionService.roleOf(u);
        return PermissionService.SUPER.equals(role) || PermissionService.ADMIN.equals(role) || permissions.can(u, "sector_labels.view");
    }

    private void requirePicks(User u) {
        // Admins too: Stock Picks is opened only by a grant (Prompt 4). The Super Admin holds every permission.
        if (!permissions.can(u, "stock_picks.view")) throw AccessGuard.denied();
    }

    private static <T> ResponseEntity<ApiResponse<T>> ok(T t) { return ResponseEntity.ok(ApiResponse.ok(t)); }

    private static ResponseEntity<ApiResponse<Object>> bad(String code, String msg) {
        return ResponseEntity.badRequest().body(ApiResponse.error(code, msg));
    }

    private static String date(String d) {
        if (d == null || d.isBlank()) return null;
        return LocalDate.parse(d).toString();     // 400 on a bad date, via the global handler
    }

    /** Institute logins read on or before their cut-off (DataViewInterceptor opened the view); everyone else as asked. */
    private static LocalDate cutOff() { return DataView.current().map(v -> v.cutoff().cutOff()).orElse(null); }

    private static String capped(String d) {
        String asked = date(d);
        LocalDate cut = cutOff();
        if (cut == null) return asked;
        return asked == null || LocalDate.parse(asked).isAfter(cut) ? cut.toString() : asked;
    }

    // ── Health Score ─────────────────────────────────────────────────────────────────────────

    @GetMapping("/v1/health-score/current")
    public ResponseEntity<ApiResponse<Map<String, Object>>> current(@RequestParam(required = false) String date) { return ok(health.current(capped(date))); }

    @GetMapping("/v1/health-score/week")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> week(@RequestParam(required = false) String anchor) { return ok(health.week(capped(anchor))); }

    @GetMapping("/v1/health-score/history")
    public ResponseEntity<ApiResponse<Map<String, Object>>> history(@RequestParam String from, @RequestParam String to) {
        return ok(health.history(date(from), capped(to)));
    }

    @GetMapping("/v1/meta")
    public ResponseEntity<ApiResponse<Map<String, Object>>> meta() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("zones", List.of(Map.of("code", "EXTREME_FEAR", "name", "Extreme Fear", "from", 0, "to", 30),
            Map.of("code", "FEAR", "name", "Fear", "from", 30, "to", 50), Map.of("code", "GREED", "name", "Greed", "from", 50, "to", 70),
            Map.of("code", "EXTREME_GREED", "name", "Extreme Greed", "from", 70, "to", 100)));
        m.put("disclaimers", Map.of(
            "health", "The Health Score summarises six market measures. It is not a buy or sell recommendation.",
            "levels", "Levels show where prices held in the past. Past holds do not promise future ones.",
            "sectors", DISCLAIMER));
        m.put("gold_source", "Gold demand uses the GOLDBEES gold ETF close from NSE's delivery file.");
        return ok(m);
    }

    // ── Support and resistance ───────────────────────────────────────────────────────────────

    @GetMapping("/v1/levels/instruments")
    public ResponseEntity<ApiResponse<Map<String, Object>>> instruments() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("NSE", registry.list(false));
        m.put("MCX", List.of());
        m.put("GLOBAL", List.of());
        m.put("notes", Map.of("MCX", "No data source configured yet", "GLOBAL", "No data source configured yet"));
        return ok(m);
    }

    @GetMapping("/v1/levels/{code}")
    public ResponseEntity<ApiResponse<Object>> levels(@PathVariable String code) {
        Map<String, Object> l = levels.levels(code.toUpperCase(Locale.ROOT), cutOff());
        if (l == null) return ResponseEntity.status(404).body(ApiResponse.error("NO_DATA", "Unknown index: " + code));
        return ok(l);
    }

    @GetMapping("/admin/levels/instruments")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> allInstruments() { return ok(registry.list(true)); }

    @PutMapping("/admin/levels/instruments/{code}/hidden")
    public ResponseEntity<ApiResponse<Object>> hide(@AuthenticationPrincipal User u, @PathVariable String code, @RequestBody Map<String, Object> body) {
        boolean hidden = Boolean.TRUE.equals(body.get("hidden"));
        String reason = Objects.toString(body.get("reason"), "").trim();
        if (hidden && reason.isEmpty()) return bad("REASON", "Give a reason for hiding this index.");
        int n = registry.setHidden(code, hidden, u.getId(), reason.isEmpty() ? null : reason);
        if (n == 0) return bad("NO_DATA", "Unknown index: " + code);
        audit.record(u, hidden ? "LEVELS_INDEX_HIDDEN" : "LEVELS_INDEX_SHOWN", "index", null, code, null, Map.of("reason", reason));
        return ok(Map.of("code", code, "hidden", hidden));
    }

    // ── Sector Strength ──────────────────────────────────────────────────────────────────────

    @GetMapping("/v1/sectors/outlook")
    public ResponseEntity<ApiResponse<Map<String, Object>>> sectorOutlook(@AuthenticationPrincipal User u, @RequestParam(required = false) String date) {
        String run = sectors.latestRun(capped(date));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("run_date", run);
        List<Map<String, Object>> rows = run == null ? List.of() : sectors.outlook(run);
        boolean act = actions(u);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> x = new LinkedHashMap<>(r);
            x.put("score_week_shown", SectorEngine.shown(((Number) r.get("score_week")).doubleValue()));
            x.put("score_month_shown", SectorEngine.shown(((Number) r.get("score_month")).doubleValue()));
            x.put("neutral", SectorEngine.neutralLabel((String) r.get("stage")));
            if (act) x.put("action", SectorEngine.actionLabel((String) r.get("stage"), ((Number) r.get("rank_week")).intValue()));
            out.add(x);
        }
        m.put("sectors", out);
        m.put("disclaimer", DISCLAIMER);
        if (run == null) {
            List<Map<String, Object>> missing = sectorsMissing();
            m.put("missing", missing);
            m.put("message", missing.isEmpty() ? "The data is stored, but Sector Strength has not been calculated since it was loaded."
                : "Sector Strength cannot run yet. This data is not available:");
        }
        return ok(m);
    }

    private List<Map<String, Object>> sectorsMissing() {
        List<Map<String, Object>> out = new ArrayList<>();
        if (sectors.classification().isEmpty())
            out.add(Map.of("name", "Industry of each stock", "file", "NSE industry classification", "stored", 0, "need", 1));
        int days = sectors.tradingDays().size();
        if (days <= 75) out.add(Map.of("name", "Daily prices", "file", "NSE delivery file", "stored", days, "need", 76));
        return out;
    }

    @GetMapping("/v1/sectors/track-record")
    public ResponseEntity<ApiResponse<Map<String, Object>>> track() {
        // The forward results run past an institute login's cut-off, so they are not shown on delayed data.
        if (cutOff() != null) return ok(Map.of("rows", List.of(), "message", "The track record is not shown on the 30-day delayed data that institute logins use."));
        return ok(Map.of("rows", sectors.trackRecord()));
    }

    @GetMapping("/v1/sectors/stock-outlook")
    public ResponseEntity<ApiResponse<Map<String, Object>>> stockOutlook(@AuthenticationPrincipal User u, @RequestParam String symbols,
                                                                         @RequestParam(required = false) String date) {
        List<String> syms = Arrays.stream(symbols.split(",")).map(String::trim).filter(s -> !s.isEmpty()).distinct().limit(500).toList();
        Map<String, Object> m = outlook.lookup(syms, capped(date), actions(u));
        m.put("disclaimer", DISCLAIMER);
        return ok(m);
    }

    @GetMapping("/v1/sectors/strategy-fit")
    public ResponseEntity<ApiResponse<Map<String, Object>>> fit(@AuthenticationPrincipal User u, @RequestParam(defaultValue = "RSI 45") String strategy) {
        requirePicks(u);
        return ok(picks.strategyFit(strategy));
    }

    @GetMapping("/v1/sectors/detail")
    public ResponseEntity<ApiResponse<Object>> sectorDetail(@AuthenticationPrincipal User u, @RequestParam String sector, @RequestParam(required = false) String date) {
        String run = sectors.latestRun(capped(date));
        if (run == null) return ResponseEntity.status(404).body(ApiResponse.error("NO_DATA", "No Sector Strength run is stored yet."));
        Optional<Map<String, Object>> row = sectors.outlook(run).stream().filter(r -> sector.equals(r.get("sector"))).findFirst();
        if (row.isEmpty()) return ResponseEntity.status(404).body(ApiResponse.error("NO_DATA", "Not ranked on " + run + ": " + sector));
        Map<String, Object> m = new LinkedHashMap<>(row.get());
        m.put("neutral", SectorEngine.neutralLabel((String) m.get("stage")));
        if (actions(u)) m.put("action", SectorEngine.actionLabel((String) m.get("stage"), ((Number) m.get("rank_week")).intValue()));
        m.put("stocks", sectors.stocksOf(sector, run));
        m.put("disclaimer", DISCLAIMER);
        return ok(m);
    }

    // ── Stock Picks ──────────────────────────────────────────────────────────────────────────

    @PostMapping("/stock-picks/upload")
    public ResponseEntity<ApiResponse<Object>> uploadPicks(@AuthenticationPrincipal User u, @RequestParam("file") MultipartFile file) throws Exception {
        requirePicks(u);
        if (file.isEmpty()) return bad("EMPTY", "The file is empty");
        try { return ok(picks.upload(file.getOriginalFilename(), new String(file.getBytes(), java.nio.charset.StandardCharsets.UTF_8), u.getId())); }
        catch (IllegalArgumentException e) { return bad("BAD_FILE", e.getMessage()); }
    }

    @GetMapping("/stock-picks")
    public ResponseEntity<ApiResponse<Map<String, Object>>> listPicks(@AuthenticationPrincipal User u, @RequestParam(required = false) String strategy,
                                                                     @RequestParam(required = false) String from, @RequestParam(required = false) String to,
                                                                     @RequestParam(required = false) String stage) {
        requirePicks(u);
        List<Map<String, Object>> l = picks.list(strategy, date(from), date(to), stage);
        return ok(Map.of("picks", l, "by_stage", picks.byStage(l)));
    }

    @GetMapping("/stock-picks/results")
    public ResponseEntity<ApiResponse<Map<String, Object>>> results(@AuthenticationPrincipal User u, @RequestParam(defaultValue = "RSI 45") String strategy) {
        requirePicks(u);
        return ok(picks.strategyFit(strategy));
    }

    // ── Market Data Upload & Backfill (Admins) ───────────────────────────────────────────────

    @GetMapping("/admin/market-data/coverage")
    public ResponseEntity<ApiResponse<Map<String, Object>>> coverage() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("datasets", loader.coverage());
        m.put("running", loader.runningId());
        m.put("runs", loader.runs());
        m.put("uploads", uploads.recentUploads());
        return ok(m);
    }

    @PostMapping("/admin/market-data/backfill")
    public ResponseEntity<ApiResponse<Object>> backfill(@AuthenticationPrincipal User u, @RequestBody Map<String, Object> body) {
        try {
            @SuppressWarnings("unchecked") List<String> ds = (List<String>) body.getOrDefault("datasets", List.of());
            String id = loader.startBackfill(LocalDate.parse(String.valueOf(body.get("from"))), LocalDate.parse(String.valueOf(body.get("to"))), ds,
                Boolean.TRUE.equals(body.get("force")), u.getId());
            return ok(Map.of("run_id", id));
        } catch (IllegalArgumentException | IllegalStateException | java.time.format.DateTimeParseException e) {
            return bad("BACKFILL", e.getMessage());
        }
    }

    @GetMapping("/admin/market-data/backfill/{id}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> backfillStatus(@PathVariable String id) { return ok(loader.status(id)); }

    @PostMapping("/admin/market-data/backfill/{id}/stop")
    public ResponseEntity<ApiResponse<Object>> stop(@PathVariable String id) {
        if (!id.equals(loader.runningId())) return bad("NOT_RUNNING", "This run is not running");
        loader.stop();
        return ok(Map.of("stopping", id));
    }

    @PostMapping("/admin/market-data/backfill/{id}/resume")
    public ResponseEntity<ApiResponse<Object>> resume(@PathVariable String id, @RequestParam(defaultValue = "false") boolean failedOnly) {
        try { loader.resume(id, failedOnly); return ok(Map.of("run_id", id)); }
        catch (IllegalStateException e) { return bad("BACKFILL", e.getMessage()); }
    }

    @PostMapping("/admin/uploads/delivery")
    public ResponseEntity<ApiResponse<Object>> uploadDelivery(@AuthenticationPrincipal User u, @RequestParam("files") List<MultipartFile> files) throws Exception {
        List<Map<String, Object>> out = new ArrayList<>();
        for (MultipartFile f : files) out.addAll(uploads.delivery(f.getOriginalFilename(), f.getBytes(), u.getId()));
        return ok(Map.of("files", out));
    }

    @PostMapping("/admin/uploads/industry-classification")
    public ResponseEntity<ApiResponse<Object>> uploadClassification(@AuthenticationPrincipal User u, @RequestParam("file") MultipartFile file,
                                                                    @RequestParam("effectiveFrom") String effectiveFrom) throws Exception {
        try { return ok(uploads.classification(file.getOriginalFilename(), file.getBytes(), LocalDate.parse(effectiveFrom), u.getId())); }
        catch (IllegalArgumentException | java.time.format.DateTimeParseException e) { return bad("BAD_FILE", e.getMessage()); }
    }

    @GetMapping("/admin/uploads/industry-classification/format")
    public ResponseEntity<byte[]> classificationFormat() throws Exception {
        return ResponseEntity.ok()
            .header("Content-Disposition", "attachment; filename=\"industry-format.xlsx\"")
            .contentType(org.springframework.http.MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
            .body(uploads.classificationFormat());
    }

    /** Fetches industries from NSE's public list in the background; onlyMissing keeps the stocks that already have one. */
    @PostMapping("/admin/uploads/industry-classification/fetch")
    public ResponseEntity<ApiResponse<Object>> fetchClassification(@AuthenticationPrincipal User u, @RequestParam(defaultValue = "true") boolean onlyMissing,
                                                                   @RequestParam(required = false) String effectiveFrom) {
        try { return ok(industryFetch.start(onlyMissing, effectiveFrom == null || effectiveFrom.isBlank() ? null : LocalDate.parse(effectiveFrom), u.getId())); }
        catch (IllegalStateException | java.time.format.DateTimeParseException e) { return bad("INDUSTRY_FETCH", e.getMessage()); }
    }

    @GetMapping("/admin/uploads/industry-classification/fetch")
    public ResponseEntity<ApiResponse<Object>> fetchClassificationStatus() { return ok(industryFetch.status()); }

    @PostMapping("/admin/sectors/recalculate")
    public ResponseEntity<ApiResponse<Map<String, Object>>> recalculate() { return ok(pipeline.runAll("manual")); }
}
