package com.traderakshak.service;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Search Stock suggestions: what may be typed, and how the answer is shaped. The ranking itself is SQL. */
class StockSearchSuggestTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final StockSearchService svc = new StockSearchService(null, null, null, null, jdbc);

    @Test
    void wildcardsAndOneLetterAreNotLookedUp() {
        for (String q : new String[]{"%", "P%", "A_B", "x", "", null, "DROP;TABLE"})
            assertThat(svc.suggest(q)).as(String.valueOf(q)).isEmpty();
        verifyNoInteractions(jdbc);
    }

    @Test
    void nameWithSpacesIsLookedUpAndTheExactSymbolIsMarked() {
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of(
            Map.of("symbol", "PIDILITIND", "name", "Pidilite Industries")));
        List<Map<String, Object>> r = svc.suggest("  pidilite   industries ");
        assertThat(r).hasSize(1);
        assertThat(r.get(0)).containsEntry("symbol", "PIDILITIND").containsEntry("exact", false);
        // Parameters, never typed text inside the SQL: name pattern keeps the space, symbol pattern drops it.
        verify(jdbc).queryForList(argThat((String sql) -> !sql.contains("PIDILITE")),
            eq("%PIDILITEINDUSTRIES%"), eq("%PIDILITE INDUSTRIES%"), eq("PIDILITEINDUSTRIES"), eq("PIDILITEINDUSTRIES%"), eq("PIDILITE INDUSTRIES%"));

        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of(
            Map.of("symbol", "M&M", "name", "Mahindra & Mahindra"), Map.of("symbol", "M&MFIN", "name", "M&M Financial Services")));
        assertThat(svc.suggest("m&m").get(0)).containsEntry("exact", true);
    }
}
