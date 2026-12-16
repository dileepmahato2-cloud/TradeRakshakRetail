package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.service.DataLagService;
import com.traderakshak.service.InstitutionalActivityService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

/**
 * FII / DII cash-market flows for the FII/DII screen. Reads the one master table (institutional_activity) through
 * its service, bounded by the Data Lag Service cut-off: institute logins see nothing newer than their cut-off.
 * Figures are published by NSE after the close, so even platform logins see yesterday's session at best.
 */
@RestController
@RequestMapping("/fii-dii")
@RequiredArgsConstructor
public class FiiDiiController {

    private final InstitutionalActivityService institutional;
    private final DataLagService lag;

    @GetMapping
    @SuppressWarnings("unchecked")
    public ResponseEntity<ApiResponse<Map<String, Object>>> flows(@RequestParam(defaultValue = "60") int days, @AuthenticationPrincipal User u) {
        DataLagService.Cutoff cut = lag.cutoffFor(u);
        int span = Math.max(5, Math.min(days, 365));
        // The latest sessions on record up to the cut-off, however far back they are (gaps happen).
        LocalDate to = cut.cutOff(), from = to.minusYears(3);
        // One call per category: the shared list query numbers its parameters ?1..?4 and fails when the
        // category is left out but the segment is given (reported; the shared service is left as it is).
        List<Map<String, Object>> all = new ArrayList<>();
        for (int category : List.of(InstitutionalActivityService.FII, InstitutionalActivityService.DII))
            all.addAll((List<Map<String, Object>>) institutional.list(from.toString(), to.toString(), category, InstitutionalActivityService.CASH, 1, 500).get("rows"));
        Map<String, Map<String, Object>> byDay = new TreeMap<>(Comparator.reverseOrder());
        for (Map<String, Object> r : all) {
            String day = String.valueOf(r.get("trade_date"));
            Map<String, Object> d = byDay.computeIfAbsent(day, k -> new LinkedHashMap<>(Map.of("trade_date", k)));
            String who = Objects.equals(num(r.get("institution_category")), 1L) ? "fii" : "dii";
            d.put(who + "_buy", r.get("gross_purchase"));
            d.put(who + "_sell", r.get("gross_sales"));
            d.put(who + "_net", r.get("net_investment"));
        }
        List<Map<String, Object>> rows = new ArrayList<>(byDay.values());
        if (rows.size() > span) rows = rows.subList(0, span);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("data", cut.toMap());
        out.put("rows", rows);
        out.put("latest", rows.isEmpty() ? null : rows.get(0));
        out.put("sum_5", sums(rows, 5));
        out.put("sum_20", sums(rows, 20));
        out.put("unit", "₹ crore");
        out.put("message", rows.isEmpty() ? "No FII/DII figures on or before " + to + ". An admin can upload them in the Market Data Hub." : null);
        return ResponseEntity.ok(ApiResponse.ok(out));
    }

    private static Map<String, Object> sums(List<Map<String, Object>> rows, int n) {
        BigDecimal fii = BigDecimal.ZERO, dii = BigDecimal.ZERO;
        int seen = 0;
        for (Map<String, Object> r : rows.subList(0, Math.min(n, rows.size()))) {
            if (r.get("fii_net") != null) fii = fii.add(new BigDecimal(String.valueOf(r.get("fii_net"))));
            if (r.get("dii_net") != null) dii = dii.add(new BigDecimal(String.valueOf(r.get("dii_net"))));
            seen++;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("sessions", seen);
        m.put("fii_net", seen == 0 ? null : fii);
        m.put("dii_net", seen == 0 ? null : dii);
        return m;
    }

    private static Long num(Object o) { return o instanceof Number n ? n.longValue() : null; }
}
