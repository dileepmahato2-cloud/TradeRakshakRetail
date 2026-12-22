package com.traderakshak.service.mhc;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.*;

/**
 * The Health Score runs (docs/04). Inputs are read from the master tables, never copied from another feed:
 * Nifty 500 and India VIX closes from index_data; FII index-futures long and short from participant_oi;
 * the skew from the F&O loader (hs_raw_inputs.skew); advances, declines, their volumes and the 52-week
 * strength over today's Nifty 500 members from the NSE delivery file; gold from the GOLDBEES gold ETF in
 * the same file (docs/04 names MCX gold, for which no source is configured: see {@code hs.gold.symbol}).
 * The day's assembled inputs are written to hs_raw_inputs so every published score can be traced.
 */
@Service
public class HealthScoreService {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    @Value("${hs.gold.symbol:GOLDBEES}") String goldSymbol;

    public HealthScoreService(JdbcTemplate jdbc, PlatformTransactionManager tm) { this.jdbc = jdbc; this.tx = new TransactionTemplate(tm); }

    /** All days on which Nifty 500 has a stored close, with whatever inputs exist for them. */
    public List<HealthScoreEngine.Inputs> inputs() {
        Map<String, Double[]> m = new TreeMap<>();     // date -> 12 inputs in Inputs order (after date)
        jdbc.query("SELECT trade_date, close FROM index_data WHERE symbol='NIFTY500' AND close>0", rs -> { slot(m, rs.getString(1))[4] = rs.getDouble(2); });
        jdbc.query("SELECT trade_date, close FROM index_data WHERE symbol='INDIAVIX' AND close>0", rs -> { if (m.containsKey(rs.getString(1))) m.get(rs.getString(1))[2] = rs.getDouble(2); });
        jdbc.query("SELECT trade_date::text, fut_index_long, fut_index_short FROM participant_oi WHERE client_type='FII'", rs -> {
            Double[] x = m.get(rs.getString(1)); if (x != null) { x[0] = rs.getDouble(2); x[1] = rs.getDouble(3); } });
        jdbc.query("SELECT trade_date::text, skew FROM hs_raw_inputs WHERE skew IS NOT NULL", rs -> { Double[] x = m.get(rs.getString(1)); if (x != null) x[3] = rs.getDouble(2); });
        jdbc.query("SELECT trade_date, close_price FROM broker_delivery_volumes WHERE broker_name='nse' AND symbol=? AND close_price>0",
            rs -> { Double[] x = m.get(rs.getString(1)); if (x != null) x[11] = rs.getDouble(2); }, goldSymbol);
        breadth(m);
        List<HealthScoreEngine.Inputs> out = new ArrayList<>();
        m.forEach((d, x) -> out.add(new HealthScoreEngine.Inputs(d, x[0], x[1], x[2], x[3], x[4], x[5], x[6], x[7], x[8], x[9], x[10], x[11])));
        return out;
    }

    private static Double[] slot(Map<String, Double[]> m, String d) { return m.computeIfAbsent(d, k -> new Double[12]); }

    /**
     * Advances, declines and their traded quantities, and the share of members within 5% of their 52-week
     * high or low, over today's Nifty 500 members. The 52-week figures need 250 stored sessions before the
     * day, otherwise they stay empty for that day.
     */
    void breadth(Map<String, Double[]> m) {
        Integer members = jdbc.queryForObject("SELECT count(*) FROM stock_index_membership WHERE index_key='NIFTY_500' AND is_active=1", Integer.class);
        if (members == null || members == 0) return;
        List<String> days = jdbc.queryForList("SELECT DISTINCT trade_date FROM broker_delivery_volumes WHERE broker_name='nse' AND close_price>0 ORDER BY 1", String.class);
        Set<String> full = new HashSet<>(days.subList(Math.min(days.size(), LevelsEngine.FULL_BARS - 1), days.size()));
        jdbc.query("WITH mem AS (SELECT DISTINCT upper(symbol) AS symbol FROM stock_index_membership WHERE index_key='NIFTY_500' AND is_active=1), "
            + "b AS (SELECT b.trade_date, b.close_price c, b.prev_close p, b.traded_quantity q, "
            + "max(b.high_price) OVER w AS hi, min(b.low_price) OVER w AS lo FROM broker_delivery_volumes b JOIN mem ON mem.symbol=upper(b.symbol) "
            + "WHERE b.broker_name='nse' AND b.close_price>0 WINDOW w AS (PARTITION BY b.symbol ORDER BY b.trade_date ROWS BETWEEN 249 PRECEDING AND CURRENT ROW)) "
            + "SELECT trade_date, count(*) FILTER (WHERE c>p), count(*) FILTER (WHERE c<p), coalesce(sum(q) FILTER (WHERE c>p),0), coalesce(sum(q) FILTER (WHERE c<p),0), "
            + "100.0*count(*) FILTER (WHERE c>=0.95*hi)/count(*), 100.0*count(*) FILTER (WHERE c<=1.05*lo)/count(*) FROM b GROUP BY trade_date",
            rs -> {
                Double[] x = m.get(rs.getString(1));
                if (x == null) return;
                x[5] = rs.getDouble(2); x[6] = rs.getDouble(3); x[7] = rs.getDouble(4); x[8] = rs.getDouble(5);
                if (full.contains(rs.getString(1))) { x[9] = rs.getDouble(6); x[10] = rs.getDouble(7); }
            });
    }

    /** Recomputes every day, stores factors, scores and markers. */
    public Map<String, Object> run(String runId) {
        List<HealthScoreEngine.Inputs> in = inputs();
        List<HealthScoreEngine.ScoreDay> days = HealthScoreEngine.scoreDays(in);
        List<HealthScoreEngine.Marker> markers = HealthScoreEngine.markers(days, 5);
        String v = HealthScoreEngine.METHODOLOGY;
        tx.executeWithoutResult(s -> {
            for (HealthScoreEngine.Inputs x : in) {
                jdbc.update("INSERT INTO hs_raw_inputs(trade_date,fii_idx_fut_long,fii_idx_fut_short,india_vix,nifty500_close,advances,declines,adv_volume,dec_volume,"
                    + "pct_near_52w_high,pct_near_52w_low,gold_price,updated_at) VALUES (CAST(? AS date),?,?,?,?,?,?,?,?,?,?,?,now()) ON CONFLICT (trade_date) DO UPDATE SET "
                    + "fii_idx_fut_long=EXCLUDED.fii_idx_fut_long, fii_idx_fut_short=EXCLUDED.fii_idx_fut_short, india_vix=EXCLUDED.india_vix, "
                    + "nifty500_close=EXCLUDED.nifty500_close, advances=EXCLUDED.advances, declines=EXCLUDED.declines, adv_volume=EXCLUDED.adv_volume, "
                    + "dec_volume=EXCLUDED.dec_volume, pct_near_52w_high=EXCLUDED.pct_near_52w_high, pct_near_52w_low=EXCLUDED.pct_near_52w_low, "
                    + "gold_price=EXCLUDED.gold_price, updated_at=now()",
                    x.date(), lng(x.fiiLong()), lng(x.fiiShort()), x.vix(), x.nifty500(), intg(x.advances()), intg(x.declines()), lng(x.advVolume()),
                    lng(x.decVolume()), x.pctNearHigh(), x.pctNearLow(), x.gold());
            }
            jdbc.update("DELETE FROM hs_factor_daily WHERE methodology_version=?", v);
            jdbc.update("DELETE FROM hs_daily WHERE methodology_version=?", v);
            jdbc.update("DELETE FROM hs_markers WHERE methodology_version=?", v);
            List<String> zonesNewestFirst = new ArrayList<>();
            for (HealthScoreEngine.ScoreDay d : days) {
                for (var f : d.factors().values())
                    jdbc.update("INSERT INTO hs_factor_daily(trade_date,factor_code,methodology_version,raw_value,mean_45,sd_45,z,score) VALUES (CAST(? AS date),?,?,?,?,?,?,?)",
                        d.date(), f.code(), v, f.raw(), f.mean(), f.sd(), f.z(), f.score());
                String came = HealthScoreEngine.cameFrom(d.zone(), zonesNewestFirst);
                jdbc.update("INSERT INTO hs_daily(trade_date,methodology_version,score,zone,came_from_zone,trajectory_key,nifty500_close,factors_used,is_provisional,run_id,published_at) "
                    + "VALUES (CAST(? AS date),?,?,?,?,?,?,?,?,?,now())", d.date(), v, d.score(), d.zone(), came, HealthScoreEngine.trajectory(d.zone(), came),
                    d.nifty500(), d.factorsUsed(), d.provisional(), runId);
                zonesNewestFirst.add(0, d.zone());
            }
            for (var mk : markers)
                jdbc.update("INSERT INTO hs_markers(methodology_version,marker_type,episode_start,episode_end,marker_date,score,nifty500_close) VALUES (?,?,CAST(? AS date),CAST(? AS date),CAST(? AS date),?,?)",
                    v, mk.type(), mk.episodeStart(), mk.episodeEnd(), mk.markerDate(), mk.score(), mk.nifty500());
        });
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("input_days", in.size());
        out.put("scored_days", days.size());
        out.put("missing", missingInputs(in));
        return out;
    }

    private static Long lng(Double d) { return d == null ? null : d.longValue(); }
    private static Integer intg(Double d) { return d == null ? null : d.intValue(); }

    /** For the newest input day: which of the six factors cannot be measured yet, and why. */
    public List<String> missingInputs(List<HealthScoreEngine.Inputs> in) {
        List<String> out = new ArrayList<>();
        if (in.isEmpty()) { out.add("Nifty 500 closes (index close file) are not stored"); return out; }
        int n = in.size();
        HealthScoreEngine.Inputs last = in.get(n - 1);
        if (n < HealthScoreEngine.WINDOW) out.add("Only " + n + " days of Nifty 500 closes are stored; every factor needs " + HealthScoreEngine.WINDOW + " days of its own values");
        if (n < HealthScoreEngine.EMA_SLOW + HealthScoreEngine.WINDOW) out.add("Momentum needs " + (HealthScoreEngine.EMA_SLOW + HealthScoreEngine.WINDOW) + " days of Nifty 500 closes (300 recommended)");
        if (last.fiiLong() == null) out.add("FII activity: participant-wise open interest is not stored for " + last.date());
        if (last.vix() == null) out.add("Volatility: India VIX close is not stored for " + last.date());
        if (last.skew() == null) out.add("Skew: the F&O bhavcopy is not loaded for " + last.date());
        if (last.advances() == null) out.add("Breadth: the NSE delivery file or the Nifty 500 member list is missing for " + last.date());
        if (last.pctNearHigh() == null) out.add("Price strength: needs 250 stored days of the NSE delivery file and the Nifty 500 member list");
        if (last.gold() == null) out.add("Gold: " + goldSymbol + " has no close in the NSE delivery file for " + last.date());
        return out;
    }

    // ── Reads for the screens ────────────────────────────────────────────────────────────────

    static final Map<String, String> NAMES = Map.of("FII", "FII activity", "VOL_SKEW", "Volatility and skew", "VIX", "India VIX", "SKEW", "Skew",
        "MOMENTUM", "Momentum", "BREADTH", "Market breadth", "PRICE_STRENGTH", "Price strength", "GOLD", "Gold demand");

    public Map<String, Object> current(String date) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT trade_date::text AS d, score, zone, came_from_zone, trajectory_key, factors_used, is_provisional "
            + "FROM hs_daily WHERE methodology_version=? " + (date == null ? "" : "AND trade_date <= CAST(? AS date) ") + "ORDER BY trade_date DESC LIMIT 2",
            date == null ? new Object[]{HealthScoreEngine.METHODOLOGY} : new Object[]{HealthScoreEngine.METHODOLOGY, date});
        Map<String, Object> out = new LinkedHashMap<>();
        if (rows.isEmpty()) {
            out.put("status", "NO_DATA");
            out.put("missing", missingInputs(inputs()));
            return out;
        }
        Map<String, Object> t = rows.get(0);
        double score = ((Number) t.get("score")).doubleValue();
        out.put("status", "OK");
        out.put("tradeDate", t.get("d"));
        out.put("score", HealthScoreEngine.round1(score));
        out.put("zone", t.get("zone"));
        out.put("trajectory", t.get("trajectory_key"));
        out.put("cameFrom", t.get("came_from_zone"));
        out.put("factorsUsed", t.get("factors_used"));
        out.put("provisional", t.get("is_provisional"));
        out.put("needleAngle", HealthScoreEngine.needleAngle(score));
        if (rows.size() > 1) {
            Map<String, Object> p = rows.get(1);
            double ps = ((Number) p.get("score")).doubleValue();
            out.put("change", HealthScoreEngine.round1(HealthScoreEngine.round1(score) - HealthScoreEngine.round1(ps)));
            out.put("previous", Map.of("tradeDate", p.get("d"), "score", HealthScoreEngine.round1(ps), "zone", p.get("zone")));
        }
        List<Map<String, Object>> comps = new ArrayList<>();
        for (String code : List.of("FII", "VOL_SKEW", "MOMENTUM", "BREADTH", "PRICE_STRENGTH", "GOLD", "VIX", "SKEW")) {
            List<Map<String, Object>> f = jdbc.queryForList("SELECT raw_value, score FROM hs_factor_daily WHERE trade_date=CAST(? AS date) AND factor_code=? AND methodology_version=?",
                t.get("d"), code, HealthScoreEngine.METHODOLOGY);
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("code", code); c.put("name", NAMES.get(code));
            Object sc = f.isEmpty() ? null : f.get(0).get("score"), raw = f.isEmpty() ? null : f.get(0).get("raw_value");
            c.put("score", sc == null ? null : HealthScoreEngine.round1(((Number) sc).doubleValue()));
            c.put("points", sc == null || code.equals("VIX") || code.equals("SKEW") ? null : HealthScoreEngine.round1(((Number) sc).doubleValue() / 6));
            c.put("raw", raw == null ? null : LevelsService.round(((Number) raw).doubleValue(), 2));
            c.put("zone", sc == null ? null : HealthScoreEngine.zoneOf(((Number) sc).doubleValue()));
            c.put("series", jdbc.queryForList("SELECT trade_date::text AS d, score FROM hs_factor_daily WHERE factor_code=? AND methodology_version=? "
                + "AND trade_date <= CAST(? AS date) AND score IS NOT NULL ORDER BY trade_date DESC LIMIT 20", code, HealthScoreEngine.METHODOLOGY, t.get("d")));
            comps.add(c);
        }
        out.put("components", comps);
        return out;
    }

    public List<Map<String, Object>> week(String anchor) {
        return jdbc.queryForList("SELECT trade_date::text AS date, round(score::numeric,1) AS score, zone, is_provisional AS provisional FROM hs_daily "
            + "WHERE methodology_version=? " + (anchor == null ? "" : "AND trade_date <= CAST(? AS date) ") + "ORDER BY trade_date DESC LIMIT 5",
            anchor == null ? new Object[]{HealthScoreEngine.METHODOLOGY} : new Object[]{HealthScoreEngine.METHODOLOGY, anchor});
    }

    public Map<String, Object> history(String from, String to) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("days", jdbc.queryForList("SELECT trade_date::text AS date, round(score::numeric,1) AS score, zone, nifty500_close FROM hs_daily "
            + "WHERE methodology_version=? AND trade_date BETWEEN CAST(? AS date) AND CAST(? AS date) ORDER BY trade_date", HealthScoreEngine.METHODOLOGY, from, to));
        out.put("markers", jdbc.queryForList("SELECT marker_type AS type, episode_start::text, episode_end::text, marker_date::text, round(score::numeric,1) AS score, nifty500_close "
            + "FROM hs_markers WHERE methodology_version=? AND marker_date BETWEEN CAST(? AS date) AND CAST(? AS date) ORDER BY marker_date", HealthScoreEngine.METHODOLOGY, from, to));
        return out;
    }

    /** For tests: a sample used to pin the date range. */
}
