package com.traderakshak.service.rules;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

/**
 * A stock's sector for the Strategy Builder's results: NSE's own industry label, from the index membership
 * files NSE publishes (stock_index_membership.industry). Only stocks in a loaded NSE index have one: on
 * 2026-12-22 that is 754 stocks, while stock_master's sector reads "Unknown" for every row. A stock without
 * one is left out of the map and the screen shows "–"; nothing is guessed.
 */
@Service
@RequiredArgsConstructor
public class SectorLookup {

    private final JdbcTemplate jdbc;

    public Map<String, String> sectors(Collection<String> symbols) {
        Map<String, String> out = new HashMap<>();
        if (symbols == null || symbols.isEmpty()) return out;
        jdbc.query("SELECT DISTINCT ON (symbol) symbol, industry FROM stock_index_membership "
                + "WHERE symbol = ANY(?::text[]) AND COALESCE(is_active, 1) = 1 AND NULLIF(TRIM(industry), '') IS NOT NULL "
                + "ORDER BY symbol, updated_at DESC NULLS LAST",
            rs -> { out.put(rs.getString(1), rs.getString(2).trim()); }, (Object) symbols.toArray(String[]::new));
        return out;
    }
}
