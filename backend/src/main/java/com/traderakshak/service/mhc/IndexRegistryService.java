package com.traderakshak.service.mhc;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.regex.Pattern;

/**
 * Every NSE index seen in the daily index close file, registered once with its NSE name and a category
 * (Prompt 4, Part B). Prices stay in index_data; this table only says what the picker lists.
 */
@Service
public class IndexRegistryService {

    private final JdbcTemplate jdbc;

    public IndexRegistryService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    private static final Pattern FIXED = Pattern.compile("(?i)g-?sec|bond|rate index|\\bsdl\\b|t-bill|gilt");
    private static final Pattern SECTORAL = Pattern.compile("(?i)^nifty(500)? (auto|bank|financial services.*|fmcg|it|media|metal|pharma|private bank|psu bank|realty|"
        + "healthcare( index)?|consumer durables|oil & gas|chemicals|cement|capital markets|insurance|nbfc|hospitals|housing finance|telecommunications|retail|"
        + "construction|power|energy|capital goods|midsmall (financial services|healthcare|it & telecom))$");
    private static final Pattern STRATEGY = Pattern.compile("(?i)alpha|momentum|quality|value|volatility|equal|dividend|high beta|leverage|inverse|"
        + "arbitrage|futures|multifactor|growth|flexicap|liquid|\\bpr \\d|\\btr \\d|\\busd\\b");
    private static final Pattern BROAD = Pattern.compile("(?i)^(nifty (50|next 50|100|next 100|200|500|1000|midcap (50|100|150|select)|smallcap (50|100|250|500)|microcap 250|"
        + "largemidcap 250|midsmallcap 400|total market|sme emerge)|india vix|nifty500 multicap 50:25:25|nifty500 largemidsmall equal-cap weighted)$");

    /** NSE's four groups, plus FIXED_INCOME for bond and rate indices (hidden by default: no equity levels). */
    public static String categorize(String name) {
        String n = name == null ? "" : name.trim();
        if (FIXED.matcher(n).find()) return "FIXED_INCOME";
        if (BROAD.matcher(n).find()) return "BROAD";
        if (SECTORAL.matcher(n).find()) return "SECTORAL";
        if (STRATEGY.matcher(n).find()) return "STRATEGY";
        return "THEMATIC";
    }

    /** Registers every index in index_data not yet in the registry. Returns how many were added. */
    public int sync() {
        List<Map<String, Object>> fresh = jdbc.queryForList("SELECT d.symbol, max(d.index_name) AS name, min(d.trade_date) AS first_seen "
            + "FROM index_data d LEFT JOIN index_registry r ON r.code = d.symbol WHERE r.code IS NULL AND d.symbol IS NOT NULL GROUP BY d.symbol");
        for (Map<String, Object> f : fresh) {
            String name = String.valueOf(f.get("name")), cat = categorize(name);
            jdbc.update("INSERT INTO index_registry(code, display_name, category, first_seen, hidden, hidden_reason) VALUES (?,?,?,CAST(? AS date),?,?) "
                + "ON CONFLICT (code) DO NOTHING", f.get("symbol"), name, cat, f.get("first_seen"), cat.equals("FIXED_INCOME"),
                cat.equals("FIXED_INCOME") ? "Bond or rate index: hidden by default" : null);
        }
        return fresh.size();
    }

    public List<Map<String, Object>> list(boolean includeHidden) {
        return jdbc.queryForList("SELECT r.code, r.display_name AS name, r.grp AS \"group\", r.category, r.hidden, r.first_seen::text AS first_seen, "
            + "(SELECT count(*) FROM index_data d WHERE d.symbol=r.code AND d.high>0 AND d.low>0) AS bars "
            + "FROM index_registry r WHERE r.active " + (includeHidden ? "" : "AND NOT r.hidden ") + "ORDER BY r.category, r.display_name");
    }

    public int setHidden(String code, boolean hidden, Long by, String reason) {
        return jdbc.update("UPDATE index_registry SET hidden=?, hidden_by=?, hidden_at=CASE WHEN ? THEN now() END, hidden_reason=? WHERE code=?",
            hidden, by, hidden, hidden ? reason : null, code);
    }
}
