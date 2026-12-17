package com.traderakshak.service;

import com.traderakshak.entity.User;
import com.traderakshak.exception.TradeRakshakException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class StockSearchServiceTest {

    private SectorOpportunityService scanner;
    private EligibleStockQualificationService eligible;
    private MarketRegimeService regime;
    private StockTrackerService tracker;
    private JdbcTemplate jdbc;
    private StockSearchService service;
    private User user;

    @BeforeEach
    void setUp() {
        scanner = mock(SectorOpportunityService.class);
        eligible = mock(EligibleStockQualificationService.class);
        regime = mock(MarketRegimeService.class);
        tracker = mock(StockTrackerService.class);
        jdbc = mock(JdbcTemplate.class);
        when(tracker.normalizeSymbol(anyString())).thenAnswer(a -> ((String) a.getArgument(0)).trim().toUpperCase().replace(".NS", ""));
        service = new StockSearchService(scanner, eligible, regime, tracker, jdbc);
        user = new User();
        user.setId(1L);
        user.setInstitutionId(1L);
        when(scanner.scan()).thenReturn(Map.of("success", true,
            "stocks", List.of(Map.of("symbol", "TCS", "stock_name", "Tata Consultancy", "sector", "IT",
                "stock_health_score", 62.5, "last_updated", "2026-12-04")),
            "sectors", List.of(Map.of("sector", "IT", "sector_trend", "EARLY_WEAKNESS"))));
        when(regime.marketHealth()).thenReturn(Map.of("success", true, "market_health_score", 55.9, "as_of", "2026-12-04"));
    }

    @Test
    void putsTogetherScanEligibleAndMarketHealth() {
        when(eligible.isFno("TCS")).thenReturn(true);
        Map<String, Object> check = new HashMap<>(Map.of("eligible", true, "qualification_date", "2026-12-04",
            "message", "TCS meets all seven conditions", "rules", List.of(Map.of("rule", "x", "result", "PASS")),
            "stoch_k", 41.2, "stoch_d", 30.1));
        when(eligible.check(1L, 1L, "TCS", null)).thenReturn(check);

        Map<String, Object> r = service.search(user, " tcs.ns ");

        assertThat(r).containsEntry("symbol", "TCS").containsEntry("company_name", "Tata Consultancy")
            .containsEntry("sector", "IT").containsEntry("health", 62.5).containsEntry("phase", "Early weakness")
            .containsEntry("type", "F&O Stock").containsEntry("status", "QUALIFIED")
            .containsEntry("stoch_k", 41.2).containsEntry("stoch_d", 30.1).containsEntry("market_health_score", 55.9);
        verify(eligible, never()).stochOnStoredCloses(any());
    }

    @Test
    void stockOutsideTheScanUsesUploadedRowAndStoredCloses() {
        when(jdbc.queryForList(anyString(), eq(1L), eq("ABC"))).thenReturn(List.of(Map.of("company_name", "Abc Ltd", "sector", "IT")));
        when(eligible.check(1L, 1L, "ABC", null)).thenReturn(Map.of("eligible", false, "rules", List.of(),
            "message", "Daily prices are stored only up to 2026-12-04."));
        when(eligible.stochOnStoredCloses("ABC")).thenReturn(Map.of("as_of", "2026-12-04", "stoch_k", 80.0, "stoch_d", 70.0));

        Map<String, Object> r = service.search(user, "abc");

        assertThat(r.get("health")).isNull();
        assertThat((String) r.get("health_note")).contains("not in the Nifty 500 scan");
        assertThat(r).containsEntry("company_name", "Abc Ltd").containsEntry("phase", "Early weakness")
            .containsEntry("status", "NOT_TESTED").containsEntry("type", "Equity Stock")
            .containsEntry("stoch_k", 80.0).containsEntry("stoch_as_of", "2026-12-04");
    }

    @Test
    void refusesSomethingThatIsNotASymbol() {
        assertThatThrownBy(() -> service.search(user, "'; drop table users; --")).isInstanceOf(TradeRakshakException.class);
        assertThatThrownBy(() -> service.search(user, "  ")).isInstanceOf(TradeRakshakException.class);
        verifyNoInteractions(scanner);
    }

    @Test
    void scanIsReusedBetweenSearches() {
        when(eligible.check(anyLong(), anyLong(), anyString(), isNull())).thenReturn(Map.of("eligible", false, "rules", List.of()));
        when(eligible.stochOnStoredCloses(anyString())).thenReturn(Map.of());
        service.search(user, "TCS");
        service.search(user, "TCS");
        verify(scanner, times(1)).scan();
    }
}
