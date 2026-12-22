package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.service.mcap.McapFiles;
import com.traderakshak.service.mcap.McapIntake;
import com.traderakshak.service.mcap.McapQuery;
import com.traderakshak.service.mcap.McapService;
import io.swagger.v3.oas.annotations.Operation;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.*;

/**
 * Market capitalisation, section 11 of Data Warehouse. Reading needs Data Warehouse access; loading data
 * (fetch, upload, drop folder, recompute) is for administrators only and is checked here, on the server.
 * The browser never calls NSE or AMFI: every download happens in {@link McapIntake}.
 */
@RestController
@RequestMapping("/market-cap")
@RequiredArgsConstructor
public class MarketCapController {

    static final String ADMIN = "hasAnyRole('SUPER_ADMIN','ADMIN')";
    /** About 40 MB of files per upload request; more is split into several uploads by the screen. */
    static final int MAX_UPLOAD_BYTES = 40 * 1024 * 1024;

    private final McapQuery query;
    private final McapIntake intake;
    private final McapService mcap;

    @GetMapping
    @Operation(summary = "Released market caps for a segment and date, with server-side search, filter, sort and paging")
    public ResponseEntity<ApiResponse<Map<String, Object>>> list(
            @RequestParam(defaultValue = "NSE_CASH") String segment,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(required = false) String category,
            @RequestParam(defaultValue = "official") String categoryType,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "mcap,desc") String sort,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return ResponseEntity.ok(ApiResponse.ok(query.list(segment, date, category, categoryType, search, sort, page, size)));
    }

    @GetMapping("/backfill")
    @Operation(summary = "Each trading day of the period as Loaded, Missing or Failed, the files received and the running job")
    public ResponseEntity<ApiResponse<Map<String, Object>>> backfill(
            @RequestParam(defaultValue = "NSE_CASH") String segment,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "0") int filePage) {
        Map<String, Object> out = query.backfill(segment, from, to, filePage);
        out.put("dropFolder", intake.dropFolder(segment).toString());
        return ResponseEntity.ok(ApiResponse.ok(out));
    }

    @Data
    public static class Range { private String segment = "NSE_CASH"; private String from; private String to; }   // yyyy-MM-dd

    @PostMapping("/backfill/fetch")
    @PreAuthorize(ADMIN)
    @Operation(summary = "Fetch the missing days in a range from NSE's public archive, as a background job")
    public ResponseEntity<ApiResponse<Map<String, Object>>> fetch(@RequestBody Range r, @AuthenticationPrincipal User user) {
        if (r.getFrom() == null || r.getTo() == null) throw new McapService.Refused("E400", "Give both dates.");
        return ResponseEntity.ok(ApiResponse.ok("Started.", intake.startBackfill(r.getSegment(), isoDate(r.getFrom()), isoDate(r.getTo()), id(user))));
    }

    @PostMapping("/backfill/stop")
    @PreAuthorize(ADMIN)
    @Operation(summary = "Stop the running backfill after the day it is on; days already stored are kept")
    public ResponseEntity<ApiResponse<Map<String, Object>>> stop(@RequestBody Range r) {
        return ResponseEntity.ok(ApiResponse.ok("Stopping after the current day.", intake.stopBackfill(r.getSegment())));
    }

    @Data
    public static class Upload { private String segment = "NSE_CASH"; private List<FileBody> files; }

    @Data
    public static class FileBody { private String name; private String base64; }

    @PostMapping("/backfill/upload")
    @PreAuthorize(ADMIN)
    @Operation(summary = "Upload NSE files (PR zip, market-cap CSV, sec_bhavdata_full); each is checked before it is stored")
    public ResponseEntity<ApiResponse<List<McapIntake.FileOutcome>>> upload(@RequestBody Upload u, @AuthenticationPrincipal User user) {
        if (u.getFiles() == null || u.getFiles().isEmpty()) throw new McapService.Refused("E400", "Choose at least one file.");
        List<McapIntake.NamedFile> files = new ArrayList<>();
        long total = 0;
        for (FileBody f : u.getFiles()) {
            byte[] b;
            try { b = Base64.getDecoder().decode(f.getBase64() == null ? "" : f.getBase64()); }
            catch (IllegalArgumentException e) { throw new McapService.Refused("E400", f.getName() + " did not arrive whole; upload it again."); }
            total += b.length;
            if (total > MAX_UPLOAD_BYTES) throw new McapService.Refused("E400", "Too much in one upload; send fewer days at a time.");
            files.add(new McapIntake.NamedFile(f.getName(), b));
        }
        return ResponseEntity.ok(ApiResponse.ok(intake.ingest(u.getSegment(), files, "UPLOAD", id(user))));
    }

    @PostMapping("/backfill/scan-drop")
    @PreAuthorize(ADMIN)
    @Operation(summary = "Process the files waiting in the segment's drop folder now")
    public ResponseEntity<ApiResponse<List<McapIntake.FileOutcome>>> scanDrop(@RequestBody Range r, @AuthenticationPrincipal User user) {
        return ResponseEntity.ok(ApiResponse.ok(intake.scanDropFolder(r.getSegment(), id(user))));
    }

    @PostMapping("/recompute")
    @PreAuthorize(ADMIN)
    @Operation(summary = "Re-rank the newest released day with every released day of its half-year")
    public ResponseEntity<ApiResponse<McapService.RankSummary>> recompute(@RequestBody Range r) {
        return ResponseEntity.ok(ApiResponse.ok(mcap.recompute(r.getSegment())));
    }

    @GetMapping("/{symbol}")
    @Operation(summary = "One company: market cap, issued shares, six-month average, rank, both categories and its checks")
    public ResponseEntity<ApiResponse<Map<String, Object>>> detail(@PathVariable String symbol,
                                                                  @RequestParam(defaultValue = "NSE_CASH") String segment) {
        return ResponseEntity.ok(ApiResponse.ok(query.detail(segment, symbol)));
    }

    /** Dates in request bodies arrive as yyyy-MM-dd text (this app's JSON mapper has no java.time support). */
    static LocalDate isoDate(String s) {
        try { return LocalDate.parse(s.trim()); }
        catch (RuntimeException e) { throw new McapService.Refused("E400", "Dates are written yyyy-MM-dd, not '" + s + "'."); }
    }

    @ExceptionHandler(McapService.Refused.class)
    public ResponseEntity<ApiResponse<Object>> refused(McapService.Refused e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(ApiResponse.error(e.code, e.getMessage()));
    }

    @ExceptionHandler(McapFiles.FileError.class)
    public ResponseEntity<ApiResponse<Object>> fileError(McapFiles.FileError e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(ApiResponse.error(e.code, e.getMessage()));
    }

    static Long id(User u) { return u == null ? null : u.getId(); }
}
