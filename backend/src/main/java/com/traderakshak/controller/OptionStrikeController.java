package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.service.OptionFirstTradeService;
import com.traderakshak.service.OptionStrikeFile;
import com.traderakshak.service.OptionStrikeService;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * Option Strike Price. The screen reads the daily store (/daily): the qualified far-month contracts of every F&O stock,
 * saved after each session. The older live-search addresses below are kept for the export and its tests.
 */
@RestController @RequestMapping("/option-strikes") @RequiredArgsConstructor
public class OptionStrikeController {

    private final OptionStrikeService service;
    private final OptionFirstTradeService firstTrades;
    private final com.traderakshak.service.OptionDailyTradeService daily;

    // ── Daily store (V109) ──────────────────────────────────────────────────

    @GetMapping("/daily/dates")
    public ResponseEntity<ApiResponse<Map<String, Object>>> dailyDates() {
        return ResponseEntity.ok(ApiResponse.ok(daily.dates()));
    }

    @GetMapping("/daily")
    public ResponseEntity<ApiResponse<Map<String, Object>>> daily(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return ResponseEntity.ok(ApiResponse.ok(daily.day(date)));
    }

    /** Super Admin: save today's session now instead of waiting for the next 10-minute check. */
    @PostMapping("/daily/run")
    public ResponseEntity<ApiResponse<Map<String, Object>>> dailyRun(@org.springframework.security.core.annotation.AuthenticationPrincipal com.traderakshak.entity.User u) {
        if (!"SUPER_ADMIN".equals(com.traderakshak.security.PermissionService.roleOf(u))) throw com.traderakshak.security.AccessGuard.denied();
        return ResponseEntity.ok(ApiResponse.ok("Saving today's contracts. Reload in a minute.", daily.runNow(u.getId())));
    }

    /** One stock, one expiry, the activity dates and which contracts. */
    public record Query(String symbol, @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate expiry,
                        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from, @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                        String type, Double strike, Double minOiChange, Double minVolume, Double minOi, Double minTurnover, String buildup) {}

    @GetMapping("/stocks")
    public ResponseEntity<ApiResponse<Map<String, Object>>> stocks() {
        return ResponseEntity.ok(ApiResponse.ok(service.stocks()));
    }

    @GetMapping("/expiries")
    public ResponseEntity<ApiResponse<Map<String, Object>>> expiries(@RequestParam String symbol) {
        return ResponseEntity.ok(ApiResponse.ok(service.expiries(symbol)));
    }

    /** With {@code start} the search begins; without it, its progress and then its result. */
    @GetMapping("/search")
    public ResponseEntity<ApiResponse<Map<String, Object>>> search(Query q, @RequestParam(defaultValue = "false") boolean start) {
        return ResponseEntity.ok(ApiResponse.ok(service.search(q.symbol(), q.expiry(), q.from(), q.to(), q.type(), q.strike(), start)));
    }

    /** The contracts of one expiry, over all F&O stocks, that traded for the first time on these dates. */
    @GetMapping("/first-trades")
    public ResponseEntity<ApiResponse<Map<String, Object>>> firstTrades(Query q, @RequestParam(defaultValue = "") String action, @RequestParam(required = false) Integer have) {
        return ResponseEntity.ok(ApiResponse.ok(firstTrades.find(q.expiry(), q.from(), q.to(), q.type(), action, have)));
    }

    @GetMapping("/first-trades/expiries")
    public ResponseEntity<ApiResponse<Map<String, Object>>> firstTradeExpiries() {
        return ResponseEntity.ok(ApiResponse.ok(firstTrades.expiries()));
    }

    @GetMapping("/export")
    public void export(Query q, @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) List<LocalDate> expiries, @RequestParam(defaultValue = "xlsx") String format, HttpServletResponse response) throws IOException {
        OptionStrikeFile file = service.export(q.symbol(), expiries, q.from(), q.to(), q.type(), q.strike(),
            q.minOiChange(), q.minVolume(), q.minOi(), q.minTurnover(), q.buildup());
        send(file, format, "options_" + q.symbol().replaceAll("[^A-Za-z0-9]", "") + (expiries.size() == 1 ? "_expiry_" + expiries.get(0) : "_" + expiries.size() + "_expiries")
            + "_" + q.from() + "_to_" + q.to(), response);
    }

    /** The first trades on the screen: of one stock, or of every F&O stock when none is named. */
    @GetMapping("/export/first-trades")
    public void exportFirstTrades(Query q, @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) List<LocalDate> expiries,
                                  @RequestParam(defaultValue = "xlsx") String format, HttpServletResponse response) throws IOException {
        boolean all = q.symbol() == null || q.symbol().isBlank();
        if (all && expiries.size() != 1) throw new IllegalArgumentException("One expiry at a time for all stocks.");
        OptionStrikeFile file = all ? firstTrades.export(expiries.get(0), q.from(), q.to(), q.type())
            : service.exportFirstTrades(q.symbol(), expiries, q.from(), q.to(), q.type(), q.strike());
        send(file, format, "first_trades_" + (all ? "all_stocks" : q.symbol().replaceAll("[^A-Za-z0-9]", "")) + (expiries.size() == 1 ? "_expiry_" + expiries.get(0) : "")
            + "_" + q.from() + "_to_" + q.to(), response);
    }

    private static void send(OptionStrikeFile file, String format, String name, HttpServletResponse response) throws IOException {
        boolean csv = "csv".equalsIgnoreCase(format);
        response.setContentType(csv ? "text/csv;charset=UTF-8" : "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(name + (csv ? ".csv" : ".xlsx")).build().toString());
        if (csv) file.csv(response.getOutputStream()); else file.excel(response.getOutputStream());
        response.flushBuffer();
    }

    @ExceptionHandler(OptionStrikeService.Refused.class)
    public ResponseEntity<ApiResponse<Void>> refused(OptionStrikeService.Refused e) {
        return ResponseEntity.badRequest().body(ApiResponse.error("OPTION-STRIKES", e.getMessage()));
    }
}
