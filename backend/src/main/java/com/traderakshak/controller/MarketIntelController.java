package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.service.MarketIntelService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Market Intelligence dashboard (design v5, section 15). Platform logins get the live engine; institute logins
 * get the stored reading on or before the 30-day cut-off. The scope comes from the account, never the request.
 */
@RestController
@RequestMapping("/tracker/intel")
@RequiredArgsConstructor
public class MarketIntelController {

    private final MarketIntelService intel;

    @GetMapping
    public ResponseEntity<ApiResponse<Map<String, Object>>> intel(@AuthenticationPrincipal User user) {
        return ResponseEntity.ok(ApiResponse.ok(intel.intel(user)));
    }

    /** what=status (daily market status, default) or what=sectors (sector snapshots). CSV, bounded by the cut-off. */
    @GetMapping("/export")
    public ResponseEntity<byte[]> export(@RequestParam(defaultValue = "status") String what, @AuthenticationPrincipal User user) {
        boolean sectors = "sectors".equalsIgnoreCase(what);
        byte[] body = sectors ? intel.sectorCsv(user) : intel.exportCsv(user);
        String name = sectors ? "TradeRakshak_Sector_Snapshots.csv" : "TradeRakshak_Daily_Market_Status.csv";
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_TYPE, "text/csv; charset=UTF-8")
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + "\"")
            .body(body);
    }
}
