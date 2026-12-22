package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.exception.TradeRakshakException;
import com.traderakshak.service.mcap.McapFiles;
import com.traderakshak.service.mcap.McapIntake;
import com.traderakshak.service.mcap.McapQuery;
import com.traderakshak.service.mcap.McapService;
import com.traderakshak.service.platform.PlatformConfigService;
import io.swagger.v3.oas.annotations.Operation;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.*;

/**
 * The segments (NSE cash, MCX commodity, ...) as one list, and their on/off switch. The switch is the
 * existing market_segment setting, the same one System Settings changes: there is no second copy.
 */
@RestController
@RequestMapping("/segments")
@RequiredArgsConstructor
public class SegmentController {

    private final McapQuery query;
    private final PlatformConfigService platform;
    private final McapService mcap;

    @GetMapping
    @Operation(summary = "Every segment, enabled or not, with its market-cap reader and last released day")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> list() {
        return ResponseEntity.ok(ApiResponse.ok(query.segments()));
    }

    @Data
    public static class Change { private Boolean enabled; private String reason; }

    @PatchMapping("/{code}")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @Operation(summary = "Switch a segment on or off. Super Admin; a reason is required and logged. Switching on needs a reader, a validation source and a passed test run.")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> change(@PathVariable String code, @RequestBody Change body,
                                                                        @AuthenticationPrincipal User actor) {
        if (body.getEnabled() == null) throw new TradeRakshakException("E400", "Say whether to switch the segment on or off.");
        String reason = body.getReason() == null ? "" : body.getReason().trim();
        if (reason.length() < 5) throw new TradeRakshakException("E400", "Give a reason (at least 5 characters); it is kept in the audit log.");
        String[] p = split(code);
        platform.setSegment(actor, p[0], p[1], body.getEnabled(), null, null, reason);
        return ResponseEntity.ok(ApiResponse.ok(body.getEnabled() ? "Switched on." : "Switched off.", query.segments()));
    }

    @Data
    public static class TestRun { private String date; private List<MarketCapController.FileBody> files; }

    @PostMapping("/{code}/test-run")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @Operation(summary = "Run every market-cap check on one day without releasing it. A pass is needed before the segment can be switched on.")
    public ResponseEntity<ApiResponse<McapService.Result>> testRun(@PathVariable String code, @RequestBody TestRun body,
                                                                  @AuthenticationPrincipal User actor) {
        if (body.getFiles() == null || body.getFiles().isEmpty())
            throw new McapService.Refused("E400", "Attach that day's NSE market-cap file (or PR zip) for the test run.");
        byte[] mcapCsv = null, bhav = null;
        for (MarketCapController.FileBody f : body.getFiles()) {
            byte[] b = Base64.getDecoder().decode(f.getBase64() == null ? "" : f.getBase64());
            switch (McapFiles.kindOf(f.getName())) {
                case PR_ZIP -> { mcapCsv = McapFiles.mcapFromPrZip(b); if (bhav == null) bhav = McapFiles.pricesFromPrZip(b); }
                case MCAP_CSV -> mcapCsv = b;
                case BHAV_CSV -> bhav = b;
                default -> throw new McapService.Refused("E102", f.getName() + " is not an NSE file this reads.");
            }
        }
        if (mcapCsv == null) throw new McapService.Refused("E400", "The test run needs the market-cap file (or PR zip).");
        LocalDate date = body.getDate() != null ? MarketCapController.isoDate(body.getDate()) : McapFiles.parseMcap(mcapCsv, null).tradeDate();
        return ResponseEntity.ok(ApiResponse.ok(mcap.process(code.toUpperCase(Locale.ROOT), date, mcapCsv, bhav, true, MarketCapController.id(actor))));
    }

    @ExceptionHandler(McapService.Refused.class)
    public ResponseEntity<ApiResponse<Object>> refused(McapService.Refused e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(ApiResponse.error(e.code, e.getMessage()));
    }

    @ExceptionHandler(McapFiles.FileError.class)
    public ResponseEntity<ApiResponse<Object>> fileError(McapFiles.FileError e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(ApiResponse.error(e.code, e.getMessage()));
    }

    static String[] split(String code) {
        int i = code == null ? -1 : code.indexOf('_');
        if (i <= 0) throw new TradeRakshakException("E400", "Segment codes look like NSE_CASH.");
        return new String[]{code.substring(0, i).toUpperCase(Locale.ROOT), code.substring(i + 1).toUpperCase(Locale.ROOT)};
    }
}
