package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.security.PermissionService;
import com.traderakshak.service.brand.BrandExtrasService;
import com.traderakshak.service.brand.BrandService;
import com.traderakshak.service.support.SupportException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Phase 7 white label. Scope (which institute a login may brand) is checked in BrandService for every call. */
@RestController
@RequestMapping("/brand")
@RequiredArgsConstructor
public class BrandController {

    private final BrandService brands;
    private final BrandExtrasService extras;
    private final PermissionService permissions;
    private final JdbcTemplate jdbc;

    @GetMapping("/public")
    public ResponseEntity<ApiResponse<Map<String, Object>>> forHost(HttpServletRequest req) {
        return ResponseEntity.ok(ApiResponse.ok(brands.forHost(req.getServerName())));
    }

    @GetMapping("/asset/{id}")
    public ResponseEntity<byte[]> asset(@PathVariable long id) {
        Map<String, Object> a = extras.asset(id);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(String.valueOf(a.get("mime"))))
            .cacheControl(CacheControl.maxAge(1, TimeUnit.DAYS)).header("X-Content-Type-Options", "nosniff").body((byte[]) a.get("bytes"));
    }

    @GetMapping("/mine")
    public ResponseEntity<ApiResponse<Map<String, Object>>> mine(@AuthenticationPrincipal User u) { return ResponseEntity.ok(ApiResponse.ok(brands.forUser(u))); }

    /** Institutes a login may brand: every one for a Super Admin, the assigned ones for brand staff, their own for an Institute Admin. */
    @GetMapping("/institutions")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> institutions(@AuthenticationPrincipal User u) {
        return ResponseEntity.ok(ApiResponse.ok(brands.editable(u)));
    }

    /** Super Admin: whether white label is included for an institute (design v5 11, "when the plan includes it"). */
    @PutMapping("/institutions/{inst}/allowed")
    public ResponseEntity<ApiResponse<Map<String, Object>>> allowed(@PathVariable long inst, @RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) {
        boolean on = Boolean.TRUE.equals(b.get("allowed"));
        brands.setAllowed(u, inst, on);
        return ResponseEntity.ok(ApiResponse.ok(on ? "White label is on for this institute." : "White label is off; its brand no longer shows.", Map.of("id", inst, "allowed", on)));
    }

    @GetMapping("/editor/{inst}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> editor(@PathVariable long inst, @AuthenticationPrincipal User u) { return ResponseEntity.ok(ApiResponse.ok(brands.editor(u, inst))); }

    @PutMapping("/editor/{inst}/draft")
    public ResponseEntity<ApiResponse<Map<String, Object>>> draft(@PathVariable long inst, @RequestBody Map<String, Object> body, @AuthenticationPrincipal User u) {
        return ResponseEntity.ok(ApiResponse.ok("Draft saved. Nothing changes for users until you publish.", brands.saveDraft(u, inst, body)));
    }

    @PostMapping("/editor/{inst}/publish")
    public ResponseEntity<ApiResponse<Map<String, Object>>> publish(@PathVariable long inst, @RequestBody(required = false) Map<String, Object> body, @AuthenticationPrincipal User u) {
        return ResponseEntity.ok(ApiResponse.ok("Published.", brands.publish(u, inst, body == null ? null : (String) body.get("note"))));
    }

    @PostMapping("/editor/{inst}/rollback/{version}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> rollback(@PathVariable long inst, @PathVariable int version, @AuthenticationPrincipal User u) {
        return ResponseEntity.ok(ApiResponse.ok("Version " + version + " is live again.", brands.rollback(u, inst, version)));
    }

    @PostMapping(value = "/editor/{inst}/asset/{kind}", consumes = "multipart/form-data")
    public ResponseEntity<ApiResponse<Map<String, Object>>> upload(@PathVariable long inst, @PathVariable String kind, @RequestParam("file") MultipartFile file,
                                                                  @AuthenticationPrincipal User u) throws java.io.IOException {
        if (file.getSize() > 210 * 1024) throw new SupportException(400, "BRAND-032", "The image must be under 200 KB.");
        return ResponseEntity.ok(ApiResponse.ok("Image checked and saved.", extras.upload(u, inst, kind, file.getBytes())));
    }

    @PostMapping("/editor/{inst}/subdomain")
    public ResponseEntity<ApiResponse<Map<String, Object>>> subdomain(@PathVariable long inst, @RequestBody Map<String, Object> body, @AuthenticationPrincipal User u) {
        extras.subdomain(u, inst, String.valueOf(body.getOrDefault("name", "")));
        return ResponseEntity.ok(ApiResponse.ok("Sub-domain is live.", brands.editor(u, inst)));
    }

    @PostMapping("/editor/{inst}/domains")
    public ResponseEntity<ApiResponse<Map<String, Object>>> requestDomain(@PathVariable long inst, @RequestBody Map<String, Object> body, @AuthenticationPrincipal User u) {
        extras.requestCustom(u, inst, String.valueOf(body.getOrDefault("host", "")));
        return ResponseEntity.ok(ApiResponse.ok("Create the two DNS records shown, then press Check DNS.", brands.editor(u, inst)));
    }

    @PostMapping("/editor/{inst}/domains/{id}/check")
    public ResponseEntity<ApiResponse<Map<String, Object>>> check(@PathVariable long inst, @PathVariable long id, @AuthenticationPrincipal User u) {
        Map<String, Object> r = extras.check(u, inst, id);
        return ResponseEntity.ok(ApiResponse.ok(String.valueOf(r.get("result")), brands.editor(u, inst)));
    }

    @DeleteMapping("/editor/{inst}/domains/{id}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> removeDomain(@PathVariable long inst, @PathVariable long id, @AuthenticationPrincipal User u) {
        extras.removeDomain(u, inst, id);
        return ResponseEntity.ok(ApiResponse.ok("Domain removed.", brands.editor(u, inst)));
    }

    @GetMapping("/editor/{inst}/export")
    public ResponseEntity<byte[]> export(@PathVariable long inst, @AuthenticationPrincipal User u) {
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"brand-" + inst + ".xml\"")
            .contentType(MediaType.APPLICATION_XML).body(extras.exportXml(u, inst).getBytes(StandardCharsets.UTF_8));
    }

    @PostMapping(value = "/editor/{inst}/import", consumes = "multipart/form-data")
    public ResponseEntity<ApiResponse<Map<String, Object>>> importXml(@PathVariable long inst, @RequestParam("file") MultipartFile file, @AuthenticationPrincipal User u) throws java.io.IOException {
        return ResponseEntity.ok(ApiResponse.ok("Imported as the draft. Check the preview, then publish.", extras.importXml(u, inst, file.getBytes())));
    }

    @ExceptionHandler(SupportException.class)
    public ResponseEntity<Map<String, Object>> refused(SupportException e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("success", false);
        m.put("errorCode", e.getCode());
        m.put("message", e.getMessage());
        return ResponseEntity.status(e.getStatus()).body(m);
    }
}
