package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.service.distribution.DistributionService;
import com.traderakshak.service.support.SupportException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.*;

/** Phase 9 distributor network and income. Permissions are checked again in DistributionService. */
@RestController
@RequestMapping("/distribution")
@RequiredArgsConstructor
public class DistributionController {

    private final DistributionService svc;

    private static <T> ResponseEntity<ApiResponse<T>> ok(T body) { return ResponseEntity.ok(ApiResponse.ok(body)); }
    private static <T> ResponseEntity<ApiResponse<T>> ok(String msg, T body) { return ResponseEntity.ok(ApiResponse.ok(msg, body)); }
    private static String s(Map<String, Object> b, String k) { Object v = b.get(k); return v == null ? "" : String.valueOf(v); }

    // ── The distributor ──
    @GetMapping("/me") public ResponseEntity<ApiResponse<Map<String, Object>>> me(@AuthenticationPrincipal User u) { return ok(svc.me(u)); }
    @GetMapping("/me/statements/{id}") public ResponseEntity<ApiResponse<Map<String, Object>>> myStatement(@PathVariable long id, @AuthenticationPrincipal User u) { return ok(svc.myStatement(u, id)); }
    @PostMapping("/calculator") public ResponseEntity<ApiResponse<Map<String, Object>>> calculator(@RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) { return ok(svc.calculate(u, b)); }

    // ── Administration ──
    @GetMapping("/admin/overview") public ResponseEntity<ApiResponse<Map<String, Object>>> overview(@AuthenticationPrincipal User u) { return ok(svc.overview(u)); }
    @GetMapping("/admin/candidates") public ResponseEntity<ApiResponse<List<Map<String, Object>>>> candidates(@AuthenticationPrincipal User u) { return ok(svc.candidates(u)); }
    @PostMapping("/admin/nodes") public ResponseEntity<ApiResponse<Map<String, Object>>> addNode(@RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) { return ok("Added to the network.", svc.addNode(u, b)); }
    @PatchMapping("/admin/nodes/{id}") public ResponseEntity<ApiResponse<Map<String, Object>>> updateNode(@PathVariable long id, @RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) { return ok("Saved.", svc.updateNode(u, id, b)); }
    @PostMapping("/admin/rules") public ResponseEntity<ApiResponse<Map<String, Object>>> addRule(@RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) { return ok("Rule added.", svc.addRule(u, b)); }
    @PostMapping("/admin/rules/{id}/close") public ResponseEntity<ApiResponse<Map<String, Object>>> closeRule(@PathVariable long id, @RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) { return ok("Rule closed.", svc.closeRule(u, id, b.get("valid_to"))); }
    @PostMapping("/admin/tds-rules") public ResponseEntity<ApiResponse<Map<String, Object>>> addTds(@RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) { return ok("TDS rule added.", svc.addTdsRule(u, b)); }
    @PostMapping("/admin/tds-rules/{id}/close") public ResponseEntity<ApiResponse<Map<String, Object>>> closeTds(@PathVariable long id, @RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) { return ok("TDS rule closed.", svc.closeTdsRule(u, id, b.get("valid_to"))); }
    @PostMapping("/admin/sales") public ResponseEntity<ApiResponse<Map<String, Object>>> sale(@RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) { Map<String, Object> r = svc.recordSale(u, b); return ok(String.valueOf(r.get("note")), r); }
    @PostMapping("/admin/entries/{id}/reverse") public ResponseEntity<ApiResponse<Map<String, Object>>> reverse(@PathVariable long id, @RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) { return ok("Reversal added.", svc.reverse(u, id, s(b, "reason"))); }
    @PostMapping("/admin/other-income") public ResponseEntity<ApiResponse<Map<String, Object>>> other(@RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) { return ok("Sent for approval.", svc.requestOther(u, b)); }
    @PostMapping("/admin/other-income/{id}/approve") public ResponseEntity<ApiResponse<Map<String, Object>>> approve(@PathVariable long id, @RequestBody(required = false) Map<String, Object> b, @AuthenticationPrincipal User u) { return ok("Approved.", svc.decideOther(u, id, true, b == null ? "" : s(b, "note"))); }
    @PostMapping("/admin/other-income/{id}/reject") public ResponseEntity<ApiResponse<Map<String, Object>>> reject(@PathVariable long id, @RequestBody(required = false) Map<String, Object> b, @AuthenticationPrincipal User u) { return ok("Rejected.", svc.decideOther(u, id, false, b == null ? "" : s(b, "note"))); }
    @PostMapping("/admin/statements") public ResponseEntity<ApiResponse<Map<String, Object>>> issue(@RequestBody Map<String, Object> b, @AuthenticationPrincipal User u) { Map<String, Object> r = svc.issueStatement(u, b); return ok("Statement " + r.get("statement_no") + " issued.", r); }
    @GetMapping("/admin/statements/{id}") public ResponseEntity<ApiResponse<Map<String, Object>>> statement(@PathVariable long id, @AuthenticationPrincipal User u) { return ok(svc.adminStatement(u, id)); }

    @ExceptionHandler(SupportException.class)
    public ResponseEntity<Map<String, Object>> refused(SupportException e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("success", false);
        m.put("errorCode", e.getCode());
        m.put("message", e.getMessage());
        return ResponseEntity.status(e.getStatus()).body(m);
    }
}
