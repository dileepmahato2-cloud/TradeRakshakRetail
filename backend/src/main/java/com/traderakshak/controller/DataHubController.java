package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.security.PermissionService;
import com.traderakshak.service.DataHubService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.*;

/** Market Data Hub (design v5, section 9). Each action's permission is checked here as well as by endpoints.txt. */
@RestController
@RequestMapping("/data-hub")
@RequiredArgsConstructor
public class DataHubController {

    private final DataHubService hub;
    private final PermissionService permissions;
    private final com.traderakshak.service.MarketBackupService backups;

    @GetMapping
    public ResponseEntity<ApiResponse<Map<String, Object>>> overview(@AuthenticationPrincipal User u) {
        permissions.require(u, "data_hub.view", "GET", "/api/data-hub");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("templates", hub.templates());
        out.put("batches", hub.batches());
        out.put("tables", hub.tables());
        out.put("requests", hub.requests());
        out.put("page_size", DataHubService.PAGE);
        out.put("me", u.getId());
        out.put("can_create", permissions.can(u, "data_hub.create"));
        out.put("can_delete", permissions.can(u, "data_hub.delete"));
        out.put("can_approve", permissions.can(u, "data_hub.approve"));
        return ResponseEntity.ok(ApiResponse.ok(out));
    }

    @GetMapping("/templates/{code}")
    public ResponseEntity<byte[]> template(@PathVariable String code, @AuthenticationPrincipal User u) {
        permissions.require(u, "data_hub.view", "GET", "/api/data-hub/templates/{code}");
        return ResponseEntity.ok().contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + code.replaceAll("[^A-Za-z0-9_]", "") + "-template.csv\"")
            .body(hub.templateCsv(code).getBytes(StandardCharsets.UTF_8));
    }

    @PostMapping("/uploads")
    public ResponseEntity<ApiResponse<Map<String, Object>>> upload(@RequestParam String template, @RequestParam("file") MultipartFile file,
                                                                   @AuthenticationPrincipal User u) throws Exception {
        permissions.require(u, "data_hub.create", "POST", "/api/data-hub/uploads");
        if (file.getSize() > 2_000_000) throw new com.traderakshak.exception.TradeRakshakException("HUB-005", "Files up to 2 MB.");
        String name = Optional.ofNullable(file.getOriginalFilename()).orElse("upload.csv");
        if (!name.toLowerCase(Locale.ROOT).endsWith(".csv"))
            throw new com.traderakshak.exception.TradeRakshakException("HUB-006", "Save the sheet as CSV first (File → Save as → CSV).");
        return ResponseEntity.ok(ApiResponse.ok("Checked. Review the preview, then commit.",
            hub.stage(u, template, name, new String(file.getBytes(), StandardCharsets.UTF_8))));
    }

    @GetMapping("/uploads/{id}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> preview(@PathVariable long id, @AuthenticationPrincipal User u) {
        permissions.require(u, "data_hub.view", "GET", "/api/data-hub/uploads/{id}");
        return ResponseEntity.ok(ApiResponse.ok(hub.preview(id)));
    }

    @PostMapping("/uploads/{id}/commit")
    public ResponseEntity<ApiResponse<Map<String, Object>>> commit(@PathVariable long id, @AuthenticationPrincipal User u) {
        permissions.require(u, "data_hub.create", "POST", "/api/data-hub/uploads/{id}/commit");
        Map<String, Object> r = hub.commit(u, id);
        return ResponseEntity.ok(ApiResponse.ok(r.get("inserted") + " new, " + r.get("revised") + " revised, " + r.get("unchanged") + " unchanged.", r));
    }

    @PostMapping("/uploads/{id}/rollback")
    public ResponseEntity<ApiResponse<Map<String, Object>>> rollback(@PathVariable long id, @AuthenticationPrincipal User u) {
        permissions.require(u, "data_hub.delete", "POST", "/api/data-hub/uploads/{id}/rollback");
        Map<String, Object> r = hub.rollback(u, id);
        return ResponseEntity.ok(ApiResponse.ok("Rolled back: " + r.get("removed") + " removed, " + r.get("restored") + " restored.", r));
    }

    @PostMapping("/uploads/{id}/discard")
    public ResponseEntity<ApiResponse<Map<String, Object>>> discard(@PathVariable long id, @AuthenticationPrincipal User u) {
        permissions.require(u, "data_hub.create", "POST", "/api/data-hub/uploads/{id}/discard");
        hub.discard(u, id);
        return ResponseEntity.ok(ApiResponse.ok("Discarded.", Map.of("id", id)));
    }

    @GetMapping("/quarantine")
    public ResponseEntity<ApiResponse<Map<String, Object>>> quarantine(@RequestParam(required = false) String status,
                                                                       @RequestParam(defaultValue = "1") int page, @AuthenticationPrincipal User u) {
        permissions.require(u, "data_hub.view", "GET", "/api/data-hub/quarantine");
        return ResponseEntity.ok(ApiResponse.ok(hub.quarantine(status, page)));
    }

    @PostMapping("/quarantine/{id}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> resolve(@PathVariable long id, @RequestBody Map<String, Object> body,
                                                                    @AuthenticationPrincipal User u) {
        permissions.require(u, "data_hub.create", "POST", "/api/data-hub/quarantine/{id}");
        Map<String, String> fixed = new LinkedHashMap<>();
        if (body.get("fixed") instanceof Map<?, ?> m) m.forEach((k, v) -> fixed.put(String.valueOf(k), v == null ? "" : String.valueOf(v)));
        Map<String, Object> r = hub.resolve(u, id, String.valueOf(body.get("action")), fixed);
        return ResponseEntity.ok(ApiResponse.ok("RELEASED".equals(r.get("status")) ? "Fixed row staged as a new upload; commit it from Uploads." : "Discarded.", r));
    }

    @GetMapping("/tables/{name}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> table(@PathVariable String name, @RequestParam(defaultValue = "1") int page,
                                                                  @AuthenticationPrincipal User u) {
        permissions.require(u, "data_hub.view", "GET", "/api/data-hub/tables/{name}");
        return ResponseEntity.ok(ApiResponse.ok(hub.table(name, page)));
    }

    @GetMapping("/cleanup/preview")
    public ResponseEntity<ApiResponse<Map<String, Object>>> cleanupPreview(@RequestParam String target, @RequestParam String from, @RequestParam String to,
                                                                           @AuthenticationPrincipal User u) {
        permissions.require(u, "data_hub.delete", "GET", "/api/data-hub/cleanup/preview");
        return ResponseEntity.ok(ApiResponse.ok(hub.cleanupPreview(target, from, to)));
    }

    @PostMapping("/requests")
    public ResponseEntity<ApiResponse<Map<String, Object>>> request(@RequestBody Map<String, String> body, @AuthenticationPrincipal User u) {
        permissions.require(u, "data_hub.delete", "POST", "/api/data-hub/requests");
        return ResponseEntity.ok(ApiResponse.ok("Requested. Another person with Data Hub approval must approve it.",
            hub.requestCleanup(u, body.get("target"), body.get("from"), body.get("to"), body.get("reason"))));
    }

    @PostMapping("/requests/{id}/decide")
    public ResponseEntity<ApiResponse<Map<String, Object>>> decide(@PathVariable long id, @RequestBody Map<String, Object> body,
                                                                   @AuthenticationPrincipal User u) {
        permissions.require(u, "data_hub.approve", "POST", "/api/data-hub/requests/{id}/decide");
        boolean approve = Boolean.TRUE.equals(body.get("approve"));
        Map<String, Object> r = hub.decide(u, id, approve, body.get("note") == null ? null : String.valueOf(body.get("note")));
        return ResponseEntity.ok(ApiResponse.ok(!approve ? "Rejected." : "APPROVED".equals(r.get("status"))
            ? "Approved. It is running now; the request shows Done or Failed when it ends." : "Approved and done: " + r.get("deleted") + " rows deleted.", r));
    }

    // ── Backup, restore, archive and clear (design v5 section 9) ─────────────────

    @GetMapping("/backups")
    public ResponseEntity<ApiResponse<Map<String, Object>>> backups(@AuthenticationPrincipal User u) {
        permissions.require(u, "data_hub.view", "GET", "/api/data-hub/backups");
        return ResponseEntity.ok(ApiResponse.ok(backups.overview()));
    }

    @PostMapping("/backups/preview")
    public ResponseEntity<ApiResponse<Map<String, Object>>> backupPreview(@RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) {
        permissions.require(u, "data_hub.view", "POST", "/api/data-hub/backups/preview");
        return ResponseEntity.ok(ApiResponse.ok(backups.preview(str(b.get("table")), b.get("from"), b.get("to"), b.get("symbol"), b.get("segment"), b.get("timeframe"))));
    }

    @PostMapping("/backups")
    public ResponseEntity<ApiResponse<Map<String, Object>>> backup(@RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) {
        permissions.require(u, "data_hub.create", "POST", "/api/data-hub/backups");
        Map<String, Object> r = backups.startBackup(u, str(b.get("table")), b.get("from"), b.get("to"), b.get("symbol"), b.get("segment"), b.get("timeframe"));
        return ResponseEntity.ok(ApiResponse.ok("Backup started: " + r.get("rows") + " rows. It is verified when it finishes.", r));
    }

    @PostMapping("/backups/{id}/verify")
    public ResponseEntity<ApiResponse<Map<String, Object>>> verifyBackup(@PathVariable long id, @AuthenticationPrincipal User u) throws Exception {
        permissions.require(u, "data_hub.create", "POST", "/api/data-hub/backups/{id}/verify");
        String problem = backups.verify(id);
        if (problem != null) return ResponseEntity.badRequest().body(ApiResponse.error("BACKUP-VERIFY", problem));
        return ResponseEntity.ok(ApiResponse.ok("Verified: the checksum and row count match.", Map.of("id", id)));
    }

    @GetMapping("/backups/{id}/download")
    public ResponseEntity<byte[]> downloadBackup(@PathVariable long id, @AuthenticationPrincipal User u) throws Exception {
        permissions.require(u, "data_hub.create", "GET", "/api/data-hub/backups/{id}/download");
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM)
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"backup-" + id + ".csv.gz\"")
            .body(backups.plainGzip(u, id));
    }

    @PostMapping("/backups/{id}/restore-preview")
    public ResponseEntity<ApiResponse<Map<String, Object>>> restorePreview(@PathVariable long id, @RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) {
        permissions.require(u, "data_hub.delete", "POST", "/api/data-hub/backups/{id}/restore-preview");
        return ResponseEntity.ok(ApiResponse.ok(backups.restoreDryRun(id, str(b.get("mode")))));
    }

    @PostMapping("/backups/{id}/restore")
    public ResponseEntity<ApiResponse<Map<String, Object>>> restore(@PathVariable long id, @RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) {
        permissions.require(u, "data_hub.delete", "POST", "/api/data-hub/backups/{id}/restore");
        return ResponseEntity.ok(ApiResponse.ok("Restore requested. Another person with Data Hub approval must approve it.",
            backups.requestRestore(u, id, str(b.get("mode")), str(b.get("reason")))));
    }

    @PostMapping("/archive-clear")
    public ResponseEntity<ApiResponse<Map<String, Object>>> archiveClear(@RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) {
        permissions.require(u, "data_hub.delete", "POST", "/api/data-hub/archive-clear");
        return ResponseEntity.ok(ApiResponse.ok("Archive and clear requested. On approval a backup is taken and verified first; only then are the rows deleted.",
            backups.requestArchiveClear(u, str(b.get("table")), b.get("from"), b.get("to"), b.get("symbol"), b.get("segment"), b.get("timeframe"), str(b.get("reason")))));
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }

    @PostMapping("/requests/{id}/cancel")
    public ResponseEntity<ApiResponse<Map<String, Object>>> cancel(@PathVariable long id, @AuthenticationPrincipal User u) {
        permissions.require(u, "data_hub.delete", "POST", "/api/data-hub/requests/{id}/cancel");
        hub.cancel(u, id);
        return ResponseEntity.ok(ApiResponse.ok("Cancelled.", Map.of("id", id)));
    }
}
