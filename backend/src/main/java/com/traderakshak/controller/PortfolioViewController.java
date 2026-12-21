package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.service.portfolio.PortfolioViewService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * The Portfolio screens: how a reader's holdings are spread, and what each stock has returned.
 *
 * <p>Both read the signed-in reader's own holdings and nothing else. There is deliberately no
 * parameter for whose portfolio to show, so there is no address to change: a facilitator or an
 * institute admin who should see a student's holdings goes through the existing student screens,
 * which already carry that scope and its permission checks.
 */
@RestController
@RequestMapping("/portfolio")
@RequiredArgsConstructor
@Tag(name = "Portfolio", description = "Allocation and stock-wise return for the signed-in reader")
public class PortfolioViewController {

    private final PortfolioViewService portfolio;

    @GetMapping("/allocation")
    @Operation(summary = "How this reader's holdings are spread, by stock, sector, size and segment")
    public ResponseEntity<ApiResponse<Map<String, Object>>> allocation(@AuthenticationPrincipal User u) {
        return ResponseEntity.ok(ApiResponse.ok(portfolio.allocation(u)));
    }

    @GetMapping("/returns")
    @Operation(summary = "One row a stock: the return over each period and since it was bought")
    public ResponseEntity<ApiResponse<Map<String, Object>>> returns(@AuthenticationPrincipal User u,
                                                                    @RequestParam(required = false) String scope) {
        return ResponseEntity.ok(ApiResponse.ok(portfolio.returns(u, scope)));
    }
}
