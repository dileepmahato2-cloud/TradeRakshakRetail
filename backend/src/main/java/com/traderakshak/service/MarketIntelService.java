package com.traderakshak.service;

import com.traderakshak.entity.User;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Date;
import java.time.LocalDate;
import java.util.*;

/**
 * The Market Intelligence dashboard (design v5, section 15). One payload for all seven tabs.
 *
 * <p>Platform scope reads the market-health engine and the live sector scan. Institute scope (the SEBI 30-day
 * lag, 15.4) never touches either: it reads the stored {@code market_health_history} row for the latest session on
 * or before the cut-off, rebuilds the score breakdown from that row, and reads {@code sector_snapshot} on or before
 * the same day. Every history, alert, sparkline and index figure is bounded by the same date. The scope comes from
 * the account through {@link DataLagService}; nothing in the request can change it.
 */
@Slf4j
@Service
public class MarketIntelService {

    static final int HISTORY_SESSIONS = 180;
    static final int SPARK_SESSIONS = 20;
    static final int SECTOR_HISTORY_NEEDED = 30;
    static final int[] ROTATION_SESSIONS = {21, 63, 126};   // about 1, 3 and 6 months of sessions
    static final String INDEX_NAME = "Nifty 500";
    private static final long LIVE_SECTOR_TTL_MS = 10 * 60 * 1000L;

    static final String SECTOR_ROWS_SQL =
        "WITH d AS (SELECT DISTINCT trade_date FROM sector_snapshot WHERE trade_date <= ? ORDER BY trade_date DESC LIMIT ?), "
      + "r AS (SELECT trade_date, ROW_NUMBER() OVER (ORDER BY trade_date DESC) - 1 AS back FROM d) "
      + "SELECT s.trade_date::text AS trade_date, r.back, s.sector, s.stocks, s.sector_health_score, s.sector_trend, "
      + "s.relative_strength, s.sector_return_pct, s.pct_above_dma20, s.pct_above_dma50, s.avg_rsi_change, s.buy, s.hold, "
      + "s.sell, s.early_bullish, s.early_bearish, s.bearish_participation_pct "
      + "FROM sector_snapshot s JOIN r ON r.trade_date = s.trade_date ORDER BY r.back, s.sector";

    static final String INDEX_SQL =
        "SELECT trade_date, close FROM index_data WHERE index_name = ? AND trade_date >= ? AND trade_date <= ? "
      + "AND close > 0 ORDER BY trade_date";

    private final MarketRegimeService regime;
    private final SectorOpportunityService sectorScan;
    private final DataLagService dataLag;
    private final JdbcTemplate jdbc;

    private volatile List<Map<String, Object>> liveSectors;
    private volatile String liveSectorsAsOf;
    private volatile long liveSectorsAt;

    public MarketIntelService(MarketRegimeService regime, SectorOpportunityService sectorScan,
                              DataLagService dataLag, JdbcTemplate jdbc) {
        this.regime = regime;
        this.sectorScan = sectorScan;
        this.dataLag = dataLag;
        this.jdbc = jdbc;
    }

    /**
     * Since the market breadth blocks moved onto Home, every Home view asks for this. One
     * computation takes about 2.7 s (measured 2026-12-22 at 2 GB sizing) and depends only on the
     * caller's cut-off, so the result is shared for {@link #INTEL_TTL_MS} by everyone on the same
     * cut-off, and only one request computes it while the others wait for that result.
     */
    static final long INTEL_TTL_MS = 60_000L;
    private record Cached(long at, Map<String, Object> value) {}
    private final java.util.concurrent.ConcurrentHashMap<String, Cached> intelCache = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.ConcurrentHashMap<String, Object> intelLocks = new java.util.concurrent.ConcurrentHashMap<>();

    public Map<String, Object> intel(User user) {
        DataLagService.Cutoff c = dataLag.cutoffFor(user);
        String key = c.toMap().toString();
        Cached hit = intelCache.get(key);
        if (hit != null && System.currentTimeMillis() - hit.at() < INTEL_TTL_MS) return hit.value();
        synchronized (intelLocks.computeIfAbsent(key, k -> new Object())) {
            hit = intelCache.get(key);
            if (hit != null && System.currentTimeMillis() - hit.at() < INTEL_TTL_MS) return hit.value();
            Map<String, Object> value = Collections.unmodifiableMap(compute(c));
            long now = System.currentTimeMillis();
            intelCache.values().removeIf(e -> now - e.at() >= INTEL_TTL_MS);
            intelCache.put(key, new Cached(now, value));
            return value;
        }
    }

    private Map<String, Object> compute(DataLagService.Cutoff c) {
        boolean institute = c.scope() == DataLagService.Scope.INSTITUTE;
        String bound = institute ? c.cutOff().toString() : null;
        List<Map<String, Object>> history = regime.history(HISTORY_SESSIONS, bound);   // newest first

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("scope", c.scope().name());
        out.put("data", c.toMap());
        out.put("source", institute ? "STORED" : "LIVE");

        Map<String, Object> reading = null;
        String asOf = null;
        if (institute) {
            if (!history.isEmpty()) {
                reading = fromStored(history.get(0));
                asOf = str(history.get(0).get("trade_date"));
            }
        } else {
            Map<String, Object> live = regime.marketHealth();
            if (live != null && Boolean.TRUE.equals(live.get("success"))) {
                reading = new LinkedHashMap<>(live);
                asOf = str(live.get("as_of"));
            } else if (live != null) {
                out.put("engine_reason", live.get("reason"));
                out.put("engine_message", live.get("message"));
            }
        }

        out.put("available", reading != null);
        if (reading == null) {
            out.put("message", institute
                ? "No stored market reading on or before " + c.cutOff() + ". Institute logins see the reading of the latest "
                  + "session on or before the 30-day cut-off, and none was kept for that period yet."
                : "The market-health engine has no reading right now" + (out.get("engine_message") == null ? "." : ": " + out.get("engine_message")));
        } else {
            out.put("as_of", asOf);
            out.put("overview", overview(reading, previous(history, asOf), !institute));
        }
        List<Map<String, Object>> ascending = new ArrayList<>(history);
        Collections.reverse(ascending);
        out.put("series", series(ascending));
        out.put("history", historyRows(ascending, bound));
        out.put("alerts", alerts(ascending));
        out.put("sectors", sectors(institute, institute ? c.cutOff() : c.today()));
        out.put("coverage", coverage(institute, reading));
        return out;
    }

    /** Daily status as CSV, bounded by the caller's cut-off for institute scope. */
    public byte[] exportCsv(User user) {
        DataLagService.Cutoff c = dataLag.cutoffFor(user);
        return regime.historyCsv(2000, c.scope() == DataLagService.Scope.INSTITUTE ? c.cutOff().toString() : null);
    }

    /** Sector snapshots as CSV, bounded the same way. */
    public byte[] sectorCsv(User user) {
        DataLagService.Cutoff c = dataLag.cutoffFor(user);
        LocalDate bound = c.scope() == DataLagService.Scope.INSTITUTE ? c.cutOff() : c.today();
        List<Map<String, Object>> rows = sectorRows(bound, 260);
        StringBuilder csv = new StringBuilder("TradeRakshak - Sector snapshots (Nifty 500 sectors)\n");
        csv.append("For educational purposes only. Not SEBI investment advice.\n\n");
        csv.append("Trade Date,Sector,Stocks,Health Score,Phase,Relative Strength,Return %,% Above 20 DMA,% Above 50 DMA,Buy,Hold,Sell\n");
        for (Map<String, Object> r : rows) {
            csv.append(cell(r.get("trade_date"))).append(',').append(cell(r.get("sector"))).append(',')
               .append(cell(r.get("stocks"))).append(',').append(cell(r.get("sector_health_score"))).append(',')
               .append(cell(r.get("sector_trend"))).append(',').append(cell(r.get("relative_strength"))).append(',')
               .append(cell(r.get("sector_return_pct"))).append(',').append(cell(r.get("pct_above_dma20"))).append(',')
               .append(cell(r.get("pct_above_dma50"))).append(',').append(cell(r.get("buy"))).append(',')
               .append(cell(r.get("hold"))).append(',').append(cell(r.get("sell"))).append('\n');
        }
        if (rows.isEmpty()) csv.append("No sector snapshot stored yet. One is written after each close.\n");
        return csv.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    // ── Reading ──────────────────────────────────────────────────────────────

    /** A stored history row as an engine-shaped reading, with the breakdown rebuilt by the engine's own formulas. */
    static Map<String, Object> fromStored(Map<String, Object> row) {
        Map<String, Object> m = new LinkedHashMap<>(row);
        Integer adv = intg(row.get("advancing")), dec = intg(row.get("declining"));
        boolean unbounded = row.get("advance_decline_ratio") == null && adv != null && adv > 0 && dec != null && dec == 0;
        m.put("score_breakdown", MarketRegimeService.scoreBreakdown(num(row.get("pct_above_20dma")), num(row.get("pct_above_50dma")),
            num(row.get("pct_above_200dma")), num(row.get("advance_decline_ratio")), unbounded,
            num(row.get("volume_participation_pct")), str(row.get("composite_trend")), str(row.get("composite_rsi_state"))));
        m.put("unchanged", null);   // not stored; never guessed
        m.put("generated_at", row.get("computed_at"));
        return m;
    }

    static Map<String, Object> previous(List<Map<String, Object>> newestFirst, String asOf) {
        if (asOf == null) return null;
        for (Map<String, Object> r : newestFirst) {
            String d = str(r.get("trade_date"));
            if (d != null && d.compareTo(asOf) < 0) return r;
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> overview(Map<String, Object> r, Map<String, Object> prev, boolean showSizeGuide) {
        Map<String, Object> o = new LinkedHashMap<>();
        Condition cond = Condition.of(str(r.get("market_status")));
        Double score = num(r.get("market_health_score"));
        Double prevScore = prev == null ? null : num(prev.get("market_health_score"));
        o.put("condition", cond == null ? null : cond.name());
        o.put("condition_label", cond == null ? "Unknown" : cond.label);
        o.put("action", cond == null ? "No condition could be read." : cond.action);
        o.put("tone", cond == null ? "flat" : cond.tone);
        o.put("score", score);
        o.put("score_change", score != null && prevScore != null ? round1(score - prevScore) : null);
        o.put("previous_date", prev == null ? null : prev.get("trade_date"));
        o.put("previous_condition", prev == null ? null : Optional.ofNullable(Condition.of(str(prev.get("market_status")))).map(x -> x.label).orElse(null));
        if (showSizeGuide && cond != null) {
            o.put("size_guide", Map.of("multiple", cond.size, "label", "Illustrative size guide, not advice"));
        }
        o.put("strong_buy_blocked_by", r.get("strong_buy_blocked_by"));

        List<Map<String, Object>> ladder = new ArrayList<>();
        for (int d : new int[]{20, 50, 100, 200}) {
            String k = "pct_above_" + d + "dma";
            Double v = num(r.get(k)), p = prev == null ? null : num(prev.get(k));
            ladder.add(row("days", d, "pct", v, "change", v != null && p != null ? round1(v - p) : null));
        }
        o.put("ladder", ladder);

        Map<String, Object> bd = r.get("score_breakdown") instanceof Map<?, ?> b ? (Map<String, Object>) b : Map.of();
        List<Map<String, Object>> parts = new ArrayList<>();
        for (String[] p : PARTS) {
            Map<String, Object> e = bd.get(p[0]) instanceof Map<?, ?> x ? (Map<String, Object>) x : null;
            parts.add(row("key", p[0], "label", p[1], "rule", p[2],
                "earned", e == null ? null : e.get("earned"), "max", e == null ? null : e.get("max")));
        }
        o.put("breakdown", parts);
        o.put("conflicts", conflicts(r, prev));

        Map<String, Object> breadth = new LinkedHashMap<>();
        breadth.put("advancing", r.get("advancing"));
        breadth.put("declining", r.get("declining"));
        breadth.put("unchanged", r.get("unchanged"));
        breadth.put("advance_decline_ratio", r.get("advance_decline_ratio"));
        breadth.put("new_highs", r.get("new_highs"));
        breadth.put("new_lows", r.get("new_lows"));
        breadth.put("nh_nl_ratio", r.get("nh_nl_ratio"));
        // Zero highs AND zero lows across the whole universe is far more likely a gap in the candles than a market
        // that set no 52-week extreme at all, so it is shown as "no data", not as a red zero.
        Integer nh = intg(r.get("new_highs")), nl = intg(r.get("new_lows"));
        breadth.put("highs_lows_status", nh == null || nl == null ? "NO_DATA" : nh == 0 && nl == 0 ? "NO_DATA" : "OK");
        Integer adv = intg(r.get("advancing")), dec = intg(r.get("declining"));
        breadth.put("advance_decline_status", adv == null || dec == null || adv + dec == 0 ? "NO_DATA" : "OK");
        breadth.put("volume_participation_pct", r.get("volume_participation_pct"));
        breadth.put("stocks_above_avg_volume", r.get("stocks_above_avg_volume"));
        breadth.put("composite_rsi", r.get("composite_rsi"));
        breadth.put("composite_rsi_state", r.get("composite_rsi_state"));
        breadth.put("composite_trend", r.get("composite_trend"));
        breadth.put("total_stocks", r.get("total_stocks"));
        o.put("breadth", breadth);
        o.put("computed_at", r.get("generated_at") != null ? r.get("generated_at") : r.get("computed_at"));
        o.put("age_seconds", r.get("cache_age_seconds"));
        return o;
    }

    static final String[][] PARTS = {
        {"above_20dma", "Above 20-day average", "15 points times the share of stocks above their 20-day average"},
        {"above_50dma", "Above 50-day average", "25 points times the share above the 50-day average"},
        {"above_200dma", "Above 200-day average", "25 points times the share above the 200-day average"},
        {"advance_decline", "Advance / decline", "15 points; a ratio of 1 earns half, 2 or more earns all"},
        {"volume_participation", "Volume participation", "10 points times the share trading above their 20-day average volume"},
        {"composite_trend", "Composite trend", "5 if the equal-weight index is above its 50-day and the 50 above the 200; 2.5 if mixed"},
        {"composite_rsi", "Composite RSI", "5 if the index RSI(14) is above 60, 2.5 between 40 and 60, 0 below 40"},
    };

    /** Signals that disagree on the current reading; each says which two disagree and by how much. */
    static List<Map<String, Object>> conflicts(Map<String, Object> r, Map<String, Object> prev) {
        List<Map<String, Object>> out = new ArrayList<>();
        Double p20 = num(r.get("pct_above_20dma")), p50 = num(r.get("pct_above_50dma")), p200 = num(r.get("pct_above_200dma"));
        Double adr = num(r.get("advance_decline_ratio")), score = num(r.get("market_health_score"));
        Integer nh = intg(r.get("new_highs")), nl = intg(r.get("new_lows"));
        String trend = str(r.get("composite_trend")), rsi = str(r.get("composite_rsi_state"));
        if ("BULLISH".equals(trend) && p50 != null && p50 < 50)
            out.add(row("code", "TREND_VS_BREADTH", "text", "The composite index is in an uptrend, but only " + p50 + "% of stocks are above their 50-day average."));
        if ("BEARISH".equals(trend) && p50 != null && p50 > 50)
            out.add(row("code", "TREND_VS_BREADTH", "text", "The composite index is in a downtrend, yet " + p50 + "% of stocks are above their 50-day average."));
        if (adr != null && adr > 1 && nh != null && nl != null && nl > nh)
            out.add(row("code", "AD_VS_HIGHS_LOWS", "text", "More stocks rose than fell (A/D " + adr + "), but new 52-week lows (" + nl + ") outnumber new highs (" + nh + ")."));
        if (adr != null && adr < 1 && nh != null && nl != null && nh > nl && nh > 0)
            out.add(row("code", "AD_VS_HIGHS_LOWS", "text", "More stocks fell than rose (A/D " + adr + "), but new highs (" + nh + ") outnumber new lows (" + nl + ")."));
        if (p20 != null && p200 != null && Math.abs(p20 - p200) >= 30)
            out.add(row("code", "SHORT_VS_LONG", "text", "Short-term breadth (" + p20 + "% above the 20-day) and long-term breadth (" + p200 + "% above the 200-day) are far apart."));
        if ("BULLISH".equals(rsi) && score != null && score < 40)
            out.add(row("code", "RSI_VS_SCORE", "text", "The composite RSI is strong while the health score is weak (" + score + ")."));
        if ("BEARISH".equals(rsi) && score != null && score >= 60)
            out.add(row("code", "RSI_VS_SCORE", "text", "The composite RSI is weak while the health score is strong (" + score + ")."));
        if (prev != null) {
            Double ps = num(prev.get("market_health_score")), pp200 = num(prev.get("pct_above_200dma"));
            if (score != null && ps != null && p200 != null && pp200 != null && score - ps >= 3 && pp200 - p200 >= 2)
                out.add(row("code", "SCORE_VS_LONG_TERM", "text", "The score rose " + round1(score - ps) + " points since " + prev.get("trade_date")
                    + ", while the share above the 200-day average fell " + round1(pp200 - p200) + " points."));
        }
        return out;
    }

    // ── History, sparklines and alerts ───────────────────────────────────────

    static Map<String, Object> series(List<Map<String, Object>> ascending) {
        List<Map<String, Object>> tail = ascending.subList(Math.max(0, ascending.size() - SPARK_SESSIONS), ascending.size());
        Map<String, Object> s = new LinkedHashMap<>();
        for (String k : new String[]{"trade_date", "market_health_score", "pct_above_20dma", "pct_above_50dma", "pct_above_100dma",
                "pct_above_200dma", "advance_decline_ratio", "new_highs", "new_lows", "volume_participation_pct", "composite_rsi"}) {
            List<Object> v = new ArrayList<>(tail.size());
            for (Map<String, Object> r : tail) v.add(r.get(k));
            s.put(k, v);
        }
        return s;
    }

    private List<Map<String, Object>> historyRows(List<Map<String, Object>> ascending, String bound) {
        Map<String, Double> index = new HashMap<>();
        if (!ascending.isEmpty() && jdbc != null) {
            String from = str(ascending.get(0).get("trade_date")), to = str(ascending.get(ascending.size() - 1).get("trade_date"));
            if (bound != null && to != null && to.compareTo(bound) > 0) to = bound;   // never past the cut-off
            try {
                for (Map<String, Object> r : jdbc.queryForList(INDEX_SQL, INDEX_NAME, from, to))
                    { Double cl = num(r.get("close")); index.put(str(r.get("trade_date")), cl == null ? null : Math.round(cl * 100.0) / 100.0); }
            } catch (Exception e) {
                log.debug("Index closes unavailable: {}", e.getMessage());
            }
        }
        List<Map<String, Object>> out = new ArrayList<>(ascending.size());
        for (Map<String, Object> r : ascending) {
            Condition c = Condition.of(str(r.get("market_status")));
            out.add(row("trade_date", r.get("trade_date"), "score", r.get("market_health_score"),
                "condition", c == null ? null : c.name(), "condition_label", c == null ? null : c.label,
                "pct_above_50dma", r.get("pct_above_50dma"), "pct_above_200dma", r.get("pct_above_200dma"),
                "advance_decline_ratio", r.get("advance_decline_ratio"), "new_highs", r.get("new_highs"), "new_lows", r.get("new_lows"),
                "index_close", index.get(str(r.get("trade_date")))));
        }
        return out;
    }

    /** Condition changes and divergences across the stored sessions, newest first. */
    static List<Map<String, Object>> alerts(List<Map<String, Object>> ascending) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 1; i < ascending.size(); i++) {
            Map<String, Object> p = ascending.get(i - 1), r = ascending.get(i);
            Condition a = Condition.of(str(p.get("market_status"))), b = Condition.of(str(r.get("market_status")));
            if (a != null && b != null && a != b) {
                boolean up = b.ordinal() < a.ordinal();
                out.add(row("trade_date", r.get("trade_date"), "kind", "CONDITION_CHANGE", "direction", up ? "UP" : "DOWN",
                    "title", (up ? "Improved: " : "Weakened: ") + a.label + " to " + b.label,
                    "text", "Score " + p.get("market_health_score") + " to " + r.get("market_health_score") + "."));
            }
            for (Map<String, Object> c : conflicts(r, p)) {
                out.add(row("trade_date", r.get("trade_date"), "kind", "DIVERGENCE", "direction", "MIXED",
                    "title", "Signals disagree", "text", c.get("text"), "code", c.get("code")));
            }
        }
        Collections.reverse(out);
        return out.size() > 60 ? new ArrayList<>(out.subList(0, 60)) : out;
    }

    // ── Sectors ──────────────────────────────────────────────────────────────

    private List<Map<String, Object>> sectorRows(LocalDate onOrBefore, int sessions) {
        if (jdbc == null) return List.of();
        try {
            return jdbc.queryForList(SECTOR_ROWS_SQL, Date.valueOf(onOrBefore), sessions);
        } catch (Exception e) {
            log.debug("Sector snapshots unavailable: {}", e.getMessage());
            return List.of();
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> sectors(boolean institute, LocalDate bound) {
        List<Map<String, Object>> stored = sectorRows(bound, ROTATION_SESSIONS[ROTATION_SESSIONS.length - 1] + 1);
        Set<String> days = new TreeSet<>();
        for (Map<String, Object> r : stored) days.add(str(r.get("trade_date")));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("history_days", days.size());
        out.put("history_needed", SECTOR_HISTORY_NEEDED);
        out.put("history_building", days.size() < SECTOR_HISTORY_NEEDED);

        List<Map<String, Object>> current;
        String source, asOf;
        if (!institute && liveSectorsFresh()) {
            current = liveSectors; asOf = liveSectorsAsOf; source = "LIVE";
        } else if (!institute) {
            Map<String, Object> scan = null;
            try { scan = sectorScan.scan(); } catch (Exception e) { log.warn("Sector scan failed: {}", e.getMessage()); }
            if (scan != null && Boolean.TRUE.equals(scan.get("success"))) {
                List<Map<String, Object>> rows = new ArrayList<>();
                for (Map<String, Object> s : (List<Map<String, Object>>) scan.get("sectors")) rows.add(new LinkedHashMap<>(s));
                LocalDate d = SectorSnapshotService.sessionOf((List<Map<String, Object>>) scan.get("stocks"));
                liveSectors = rows; liveSectorsAsOf = d == null ? null : d.toString(); liveSectorsAt = System.currentTimeMillis();
                current = rows; asOf = liveSectorsAsOf; source = "LIVE";
            } else {
                current = latest(stored); asOf = current.isEmpty() ? null : str(current.get(0).get("trade_date")); source = "SNAPSHOT";
            }
        } else {
            current = latest(stored); asOf = current.isEmpty() ? null : str(current.get(0).get("trade_date")); source = "SNAPSHOT";
        }
        out.put("source", source);
        out.put("as_of", asOf);

        // Per sector: the health score N sessions back, and the last 30 sessions for the drawer's trail.
        Map<String, Map<Integer, Double>> back = new HashMap<>();
        Map<String, List<Double>> trail = new HashMap<>();
        for (Map<String, Object> r : stored) {
            String s = str(r.get("sector"));
            int b = ((Number) r.get("back")).intValue();
            back.computeIfAbsent(s, k -> new HashMap<>()).put(b, num(r.get("sector_health_score")));
            if (b < SECTOR_HISTORY_NEEDED) trail.computeIfAbsent(s, k -> new ArrayList<>()).add(0, num(r.get("sector_health_score")));
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> c : current) {
            Map<String, Object> m = new LinkedHashMap<>(c);
            m.remove("back");
            String s = str(c.get("sector"));
            Double now = num(c.get("sector_health_score"));
            Map<String, Object> rot = new LinkedHashMap<>();
            String[] names = {"m1", "m3", "m6"};
            for (int i = 0; i < ROTATION_SESSIONS.length; i++) {
                Double then = back.getOrDefault(s, Map.of()).get(ROTATION_SESSIONS[i]);
                rot.put(names[i], days.size() >= SECTOR_HISTORY_NEEDED && now != null && then != null ? round1(now - then) : null);
            }
            m.put("rotation", rot);
            m.put("trail", trail.getOrDefault(s, List.of()));
            rows.add(m);
        }
        rows.sort(Comparator.comparing((Map<String, Object> m) -> num(m.get("sector_health_score")), Comparator.nullsLast(Comparator.reverseOrder())));
        out.put("rows", rows);
        out.put("best", rows.subList(0, Math.min(3, rows.size())));
        List<Map<String, Object>> worst = new ArrayList<>(rows.subList(Math.max(0, rows.size() - 3), rows.size()));
        Collections.reverse(worst);
        out.put("worst", rows.size() > 3 ? worst : List.of());
        return out;
    }

    private boolean liveSectorsFresh() {
        return liveSectors != null && System.currentTimeMillis() - liveSectorsAt < LIVE_SECTOR_TTL_MS;
    }

    private static List<Map<String, Object>> latest(List<Map<String, Object>> stored) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : stored) if (((Number) r.get("back")).intValue() == 0) out.add(r);
        return out;
    }

    // ── Coverage ─────────────────────────────────────────────────────────────

    @SuppressWarnings("unchecked")
    private Map<String, Object> coverage(boolean institute, Map<String, Object> reading) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total_stocks", reading == null ? null : reading.get("total_stocks"));
        out.put("universe", reading == null ? null : reading.get("universe"));
        out.put("computed_at", reading == null ? null : (reading.get("generated_at") != null ? reading.get("generated_at") : reading.get("computed_at")));
        if (institute) {
            out.put("detail", false);
            out.put("note", "The 30-day view shows the stored reading only; the stock-by-stock coverage list is for platform logins.");
            return out;
        }
        out.put("detail", true);
        try {
            Map<String, Object> cov = regime.nifty500Coverage();
            for (String k : new String[]{"members", "required_sessions", "membership_loaded", "full_history", "short_history_count",
                    "no_data_count", "stale_count", "coverage_pct", "newest_session"}) out.put(k, cov.get(k));
            out.put("short_history", head((List<Object>) cov.get("short_history"), 100));
            out.put("no_data", head((List<Object>) cov.get("no_data"), 100));
            out.put("stale", head((List<Object>) cov.get("stale"), 100));
        } catch (Exception e) {
            out.put("error", "Coverage could not be read.");
        }
        if (reading != null) out.put("universe_warning", reading.get("universe_warning"));
        return out;
    }

    // ── Conditions ───────────────────────────────────────────────────────────

    /** The engine's five bands (DECISION 14) with the design's action text, tone and illustrative size. */
    enum Condition {
        STRONG_BUY("Strong Buy", "Conditions favour long set-ups", "up", 1.0),
        BUY("Buy", "Conditions are supportive", "up", 0.75),
        NO_TRADE("No Trade", "Reduce size by 50% or wait", "warn", 0.5),
        SELL("Sell", "Conditions are weak", "down", 0.25),
        STRONG_SELL("Strong Sell", "Conditions are hostile", "down", 0.0);

        final String label, action, tone;
        final double size;

        Condition(String label, String action, String tone, double size) {
            this.label = label; this.action = action; this.tone = tone; this.size = size;
        }

        static Condition of(String marketStatus) {
            if (marketStatus == null) return null;
            String s = marketStatus.toUpperCase(Locale.ROOT).replace(" MARKET", "").trim().replace(' ', '_');
            try { return valueOf(s); } catch (IllegalArgumentException e) { return null; }
        }
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private static Map<String, Object> row(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(String.valueOf(kv[i]), kv[i + 1]);
        return m;
    }

    private static List<Object> head(List<Object> l, int n) { return l == null ? List.of() : l.subList(0, Math.min(n, l.size())); }
    static Double num(Object o) { return o instanceof Number n ? n.doubleValue() : null; }
    static Integer intg(Object o) { return o instanceof Number n ? n.intValue() : null; }
    static String str(Object o) { return o == null ? null : String.valueOf(o); }
    private static Double round1(double v) { return Math.round(v * 10.0) / 10.0; }

    private static String cell(Object v) {
        if (v == null) return "";
        String s = v.toString();
        if (!s.isEmpty() && "=+-@".indexOf(s.charAt(0)) >= 0 && !s.matches("-?[0-9.]+")) s = "'" + s;
        return s.matches(".*[,\"\\r\\n].*") ? "\"" + s.replace("\"", "\"\"") + "\"" : s;
    }
}
