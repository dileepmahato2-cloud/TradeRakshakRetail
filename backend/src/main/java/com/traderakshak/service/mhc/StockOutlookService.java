package com.traderakshak.service.mhc;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * Stock Outlook column of Eligible Stock 0-5% (docs/04 "Stock Outlook column"). Looked up after the
 * existing conditions have picked the stocks: it never changes the list, its order or its values.
 */
@Service
public class StockOutlookService {

    public static final List<String> STAGE_ORDER = List.of("LEADING", "WEAKENING", "EMERGING", "LAGGING", "NOT_RANKED");
    private final JdbcTemplate jdbc;
    private final SectorService sectors;

    public StockOutlookService(JdbcTemplate jdbc, SectorService sectors) { this.jdbc = jdbc; this.sectors = sectors; }

    /**
     * @param date the list's date; the latest completed run on or before it is used (header shows it)
     * @param withActions true for Admins and holders of SECTOR_ACTION_LABELS; others get neutral wording only
     */
    public Map<String, Object> lookup(Collection<String> symbols, String date, boolean withActions) {
        Map<String, Object> out = new LinkedHashMap<>();
        String run = sectors.latestRun(date);
        out.put("requested_date", date);
        out.put("run_date", run);
        out.put("previous_run", run != null && date != null && !run.equals(date));
        List<Map<String, Object>> rows = new ArrayList<>();
        if (run == null) {
            out.put("status", "NO_RUN");
            out.put("message", "No Sector Strength run is stored yet.");
            for (String s : symbols) rows.add(notRanked(s, null, "No Sector Strength run yet"));
            out.put("stocks", rows);
            return out;
        }
        Map<String, Map<String, Object>> bySector = new HashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT sector, stage, rank_week FROM sector_signal_daily WHERE trade_date=CAST(? AS date)", run))
            bySector.put((String) r.get("sector"), r);
        int total = bySector.size();
        out.put("ranked_industries", total);
        Map<String, TreeMap<String, String>> cls = sectors.classification();
        Map<String, Boolean> counted = sectors.counted(symbols, run);
        for (String sym : symbols) {
            String ind = SectorService.industryOf(cls, sym, run);
            Map<String, Object> sec = ind == null ? null : bySector.get(ind);
            if (sec == null) { rows.add(notRanked(sym, ind, ind == null ? "No NSE Industry for this stock" : "Industry has fewer than " + SectorEngine.MIN_LIQUID + " counted stocks")); continue; }
            String stage = (String) sec.get("stage");
            int rank = ((Number) sec.get("rank_week")).intValue();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("symbol", sym);
            m.put("industry", ind);
            m.put("stage", stage);
            m.put("rank_week", rank);
            m.put("total", total);
            m.put("text", label(stage) + " · #" + rank + " of " + total);
            m.put("ahead_of_market", stage.equals("LEADING") || stage.equals("WEAKENING"));
            m.put("stock_counted", Boolean.TRUE.equals(counted.get(sym.toUpperCase(Locale.ROOT))));
            m.put("neutral", SectorEngine.neutralLabel(stage));
            if (withActions) m.put("action", SectorEngine.actionLabel(stage, rank));
            rows.add(m);
        }
        out.put("status", "OK");
        out.put("stocks", rows);
        return out;
    }

    private static Map<String, Object> notRanked(String sym, String ind, String why) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("symbol", sym); m.put("industry", ind); m.put("stage", "NOT_RANKED"); m.put("rank_week", null);
        m.put("text", "Not ranked"); m.put("reason", why); m.put("ahead_of_market", false); m.put("neutral", SectorEngine.neutralLabel(null));
        return m;
    }

    public static String label(String stage) {
        return switch (stage) {
            case "LEADING" -> "Leading"; case "WEAKENING" -> "Weakening"; case "EMERGING" -> "Emerging"; case "LAGGING" -> "Lagging"; default -> "Not ranked";
        };
    }
}
