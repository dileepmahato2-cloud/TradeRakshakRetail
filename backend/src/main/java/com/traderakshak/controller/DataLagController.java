package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.security.AccessGuard;
import com.traderakshak.service.DataLagService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * The SEBI 30-day lag (design v5, 15.4 and 21.5). The scope always comes from the signed-in
 * account through {@link DataLagService}; nothing the browser sends can change it.
 */
@RestController
@RequiredArgsConstructor
public class DataLagController {

    private static final int MAX_EXPORT_DAYS = 366;

    private final DataLagService dataLag;

    /** For the top-bar chip: scope, lag, cut-off, as-of date and mode (DELAYED, LIVE or CLOSE). Any login. */
    @GetMapping("/tracker/data-lag")
    public ResponseEntity<ApiResponse<Map<String, Object>>> status(@AuthenticationPrincipal User user) {
        return ResponseEntity.ok(ApiResponse.ok(dataLag.cutoffFor(user).toMap()));
    }

    @GetMapping("/settings/data-lag")
    public ResponseEntity<ApiResponse<Map<String, Object>>> settings(@AuthenticationPrincipal User user) {
        AccessGuard.requireOperator(user);   // also while the permission check only watches
        Map<String, Object> out = new java.util.LinkedHashMap<>(dataLag.settings());
        // For the Data Lag screen: what each scope reads today, who may change it, and every change so far.
        out.put("institute_now", dataLag.cutoff(DataLagService.Scope.INSTITUTE).toMap());
        out.put("platform_now", dataLag.cutoff(DataLagService.Scope.PLATFORM).toMap());
        out.put("can_edit", user != null && user.isSuperAdmin());
        out.put("history", dataLag.history(HISTORY_ROWS));
        LocalDate today = LocalDate.now(com.traderakshak.util.DateUtil.IST);
        out.put("institute_reads_7d", dataLag.useLogCount(today.minusDays(6), today));
        return ResponseEntity.ok(ApiResponse.ok(out));
    }

    private static final int HISTORY_ROWS = 50;

    /** Super Admin only (checked in the service as well as by the permission); audited. */
    @PutMapping("/settings/data-lag")
    public ResponseEntity<ApiResponse<Map<String, Object>>> update(@RequestBody UpdateRequest req,
                                                                   @AuthenticationPrincipal User user,
                                                                   HttpServletRequest http) {
        try {
            Map<String, Object> result = dataLag.update(user, req.getInstituteLagDays(), req.getPlatformLagDays(),
                req.getReason(), http.getRemoteAddr());   // refuses any institute value: it is locked at 30
            return ResponseEntity.ok(ApiResponse.ok("Data lag updated.", result));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error("INVALID_DATA_LAG", e.getMessage()));
        }
    }

    /** Institute-scope reads between two dates (IST, inclusive) as CSV, for the exchange audit. */
    @GetMapping("/settings/data-lag/use-log")
    public ResponseEntity<?> useLog(@RequestParam("from") String from, @RequestParam("to") String to,
                                    @AuthenticationPrincipal User user) {
        AccessGuard.requireOperator(user);   // also while the permission check only watches
        LocalDate f, t;
        try {
            f = LocalDate.parse(from);
            t = LocalDate.parse(to);
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(ApiResponse.error("INVALID_DATE", "Dates must be yyyy-MM-dd."));
        }
        if (t.isBefore(f) || f.plusDays(MAX_EXPORT_DAYS).isBefore(t))
            return ResponseEntity.badRequest().body(ApiResponse.error("INVALID_RANGE", "Give a range of at most " + MAX_EXPORT_DAYS + " days, from before to."));
        List<Map<String, Object>> rows = dataLag.useLog(f, t);
        StringBuilder csv = new StringBuilder("id,read_at_ist,user_id,tr_user_id,institution_id,role_code,screen,lag_days,cut_off\n");
        for (Map<String, Object> r : rows) {
            csv.append(cell(r.get("id"))).append(',').append(cell(r.get("read_at_ist"))).append(',')
               .append(cell(r.get("user_id"))).append(',').append(cell(r.get("tr_user_id"))).append(',')
               .append(cell(r.get("institution_id"))).append(',').append(cell(r.get("role_code"))).append(',')
               .append(cell(r.get("screen"))).append(',').append(cell(r.get("lag_days"))).append(',')
               .append(cell(r.get("cut_off"))).append('\n');
        }
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"data-use-log_" + f + "_" + t + ".csv\"")
            .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
            .body(csv.toString());
    }

    /** Quoted when needed; a leading = + - @ is neutralised so a spreadsheet does not run it as a formula. */
    static String cell(Object v) {
        if (v == null) return "";
        String s = v.toString();
        if (!s.isEmpty() && "=+-@".indexOf(s.charAt(0)) >= 0) s = "'" + s;
        return s.matches(".*[,\"\\r\\n].*") ? "\"" + s.replace("\"", "\"\"") + "\"" : s;
    }

    @Data
    public static class UpdateRequest {
        private Integer instituteLagDays;
        private Integer platformLagDays;
        private String reason;
    }
}
