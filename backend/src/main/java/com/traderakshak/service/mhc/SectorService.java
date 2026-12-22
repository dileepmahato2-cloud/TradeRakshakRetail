package com.traderakshak.service.mhc;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.*;

/**
 * Sector Strength runs (docs/04): reads the NSE delivery rows (broker_delivery_volumes, broker_name 'nse')
 * and the uploaded industry classification, and stores each day's ranked Industries, the published
 * snapshot, its forward results and the track record.
 *
 * <p>Days are processed in windows of {@link #CHUNK} target days plus the {@link #WARMUP} sessions their
 * signals need, so a five-year backfill never holds more than about 140 days of stock rows in memory.
 */
@Slf4j
@Service
public class SectorService {

    static final int WARMUP = 75, CHUNK = 60;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public SectorService(JdbcTemplate jdbc, PlatformTransactionManager tm) { this.jdbc = jdbc; this.tx = new TransactionTemplate(tm); }

    public List<String> tradingDays() {
        return jdbc.queryForList("SELECT DISTINCT trade_date FROM broker_delivery_volumes WHERE broker_name='nse' AND close_price>0 ORDER BY 1", String.class);
    }

    /** Industry in force per symbol: effective_from -> industry. */
    public Map<String, TreeMap<String, String>> classification() {
        Map<String, TreeMap<String, String>> m = new HashMap<>();
        jdbc.query("SELECT symbol, effective_from::text, industry FROM industry_classification WHERE industry IS NOT NULL AND industry<>''",
            rs -> { m.computeIfAbsent(rs.getString(1).toUpperCase(Locale.ROOT), k -> new TreeMap<>()).put(rs.getString(2), rs.getString(3)); });
        return m;
    }

    static String industryOf(Map<String, TreeMap<String, String>> cls, String symbol, String date) {
        TreeMap<String, String> t = cls.get(symbol.toUpperCase(Locale.ROOT));
        if (t == null) return null;
        Map.Entry<String, String> e = t.floorEntry(date);
        return e == null ? null : e.getValue();
    }

    List<SectorEngine.StockDay> load(String from, String to) {
        return jdbc.query("SELECT symbol, trade_date, series, close_price, coalesce(prev_close, close_price), coalesce(traded_value,0), delivery_pct "
                + "FROM broker_delivery_volumes WHERE broker_name='nse' AND trade_date BETWEEN ? AND ? AND close_price>0 AND series IN ('EQ','BE','BZ')",
            (rs, i) -> new SectorEngine.StockDay(rs.getString(1), rs.getString(2), rs.getString(3), rs.getDouble(4), rs.getDouble(5), rs.getDouble(6),
                rs.getObject(7) == null ? null : rs.getDouble(7)), from, to);
    }

    /**
     * Computes every stored day that has no ranking yet (or all, when {@code all}), fills forward results
     * that have come due, and refreshes the track record. Without a classification nothing can be ranked.
     */
    public Map<String, Object> run(boolean all, boolean live) {
        Map<String, TreeMap<String, String>> cls = classification();
        List<String> days = tradingDays();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("trading_days", days.size());
        out.put("classified_symbols", cls.size());
        if (cls.isEmpty()) { out.put("status", "NO_CLASSIFICATION"); out.put("message", "Upload the NSE industry classification first."); return out; }
        if (days.size() <= WARMUP) { out.put("status", "TOO_FEW_DAYS"); out.put("message", "Sector Strength needs more than " + WARMUP + " stored trading days of the NSE delivery file; " + days.size() + " are stored."); return out; }
        Set<String> done = all ? Set.of() : new HashSet<>(jdbc.queryForList("SELECT DISTINCT trade_date::text FROM sector_signal_daily", String.class));
        List<Integer> todo = new ArrayList<>();
        for (int i = WARMUP; i < days.size(); i++) if (!done.contains(days.get(i))) todo.add(i);
        // Forward results still open need their window recomputed too.
        Set<String> openFwd = new HashSet<>(jdbc.queryForList("SELECT trade_date::text FROM sector_outlook_snapshot WHERE fwd_20d_vs_mkt IS NULL", String.class));
        for (int i = WARMUP; i < days.size(); i++) if (openFwd.contains(days.get(i)) && !todo.contains(i)) todo.add(i);
        Collections.sort(todo);
        int ranked = 0;
        for (int c = 0; c < todo.size(); c += CHUNK) {
            int first = todo.get(c), last = todo.get(Math.min(todo.size(), c + CHUNK) - 1);
            int lo = Math.max(0, first - WARMUP), hi = Math.min(days.size() - 1, last + 20);
            List<String> win = days.subList(lo, hi + 1);
            var values = SectorEngine.stockValues(load(win.get(0), win.get(win.size() - 1)));
            var res = SectorEngine.run(values, win, (s, d) -> industryOf(cls, s, d));
            for (int k = first - lo; k <= last - lo; k++) {
                String d = win.get(k);
                List<SectorEngine.SectorDay> rows = res.get(d);
                if (rows == null) continue;
                Map<String, Double> f5 = SectorEngine.forward(values, win, k, 5, (s, x) -> industryOf(cls, s, x));
                Map<String, Double> f20 = SectorEngine.forward(values, win, k, 20, (s, x) -> industryOf(cls, s, x));
                save(d, rows, f5, f20, live && !done.contains(d));
                if (!rows.isEmpty()) ranked++;
            }
        }
        out.put("days_ranked", ranked);
        out.put("track_record", trackRecord());
        out.put("status", "OK");
        return out;
    }

    void save(String d, List<SectorEngine.SectorDay> rows, Map<String, Double> f5, Map<String, Double> f20, boolean live) {
        LocalDate day = LocalDate.parse(d);
        tx.executeWithoutResult(s -> {
            jdbc.update("DELETE FROM sector_signal_daily WHERE trade_date=?", day);
            for (var r : rows) {
                Map<String, Double> rk = r.ranks();
                jdbc.update("INSERT INTO sector_signal_daily(trade_date,sector,liquid_stocks,ret_1m_vs_mkt,ret_3m_vs_mkt,strength,momentum,breadth_pct,breadth_chg,"
                    + "volume_ratio,delivery_chg,rank_strength,rank_momentum,rank_breadth,rank_breadth_chg,rank_volume,rank_delivery,score_week,score_month,"
                    + "rank_week,rank_month,stage) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    day, r.sector(), r.liquidStocks(), r.r1mVsMkt(), r.r3mVsMkt(), r.strength(), r.momentum(), r.breadth(), r.breadthChg(), r.volume(),
                    r.delivery(), rk.get("strength"), rk.get("momentum"), rk.get("breadth"), rk.get("breadth_chg"), rk.get("volume"), rk.get("delivery"),
                    r.scoreWeek(), r.scoreMonth(), r.rankWeek(), r.rankMonth(), r.stage());
            }
            // The snapshot keeps its first source, so a live row stays live when it is graded later.
            for (var r : rows) {
                jdbc.update("INSERT INTO sector_outlook_snapshot(trade_date,sector,stage,rank_week,rank_month,fwd_5d_vs_mkt,fwd_20d_vs_mkt,source) "
                    + "VALUES (?,?,?,?,?,?,?,?) ON CONFLICT (trade_date,sector) DO UPDATE SET "
                    + "fwd_5d_vs_mkt=EXCLUDED.fwd_5d_vs_mkt, fwd_20d_vs_mkt=EXCLUDED.fwd_20d_vs_mkt",
                    day, r.sector(), r.stage(), r.rankWeek(), r.rankMonth(), f5 == null ? null : f5.get(r.sector()), f20 == null ? null : f20.get(r.sector()),
                    live ? "LIVE" : "BACKTEST");
            }
        });
    }

    /**
     * Track record by SQL over the graded snapshots: LIVE = ranked by the evening run of its own day;
     * BACKTEST = ranked later from history. Forward results are fractions; the averages
     * are returned in %.
     */
    public List<Map<String, Object>> trackRecord() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (String src : List.of("BACKTEST", "LIVE")) for (int h : new int[]{5, 20}) {
            String fwd = h == 5 ? "fwd_5d_vs_mkt" : "fwd_20d_vs_mkt", rank = h == 5 ? "rank_week" : "rank_month";
            String where = fwd + " IS NOT NULL AND source = '" + src + "'";
            Map<String, Object> r = jdbc.queryForMap("WITH g AS (SELECT trade_date, sector, stage, " + fwd + " AS f, " + rank + " AS rk, "
                + "count(*) OVER (PARTITION BY trade_date) AS n FROM sector_outlook_snapshot WHERE " + where + ") "
                + "SELECT count(DISTINCT trade_date) FILTER (WHERE n >= 6) AS days, "
                + "avg(CASE WHEN f>0 THEN 1.0 ELSE 0 END) FILTER (WHERE rk<=3 AND n>=6) AS top3_hit, "
                + "avg(CASE WHEN f>0 THEN 1.0 ELSE 0 END) FILTER (WHERE n>=6) AS chance, "
                + "100*avg(f) FILTER (WHERE rk<=3 AND n>=6) AS top3_avg, 100*avg(f) FILTER (WHERE rk>n-3 AND n>=6) AS bottom3_avg, "
                + "avg(CASE WHEN f>0 THEN 1.0 ELSE 0 END) FILTER (WHERE stage='EMERGING' AND n>=6) AS emerging_hit FROM g");
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("source", src); m.put("horizon", h);
            m.put("days_tested", r.get("days")); m.put("top3_hit_rate", r.get("top3_hit")); m.put("chance_rate", r.get("chance"));
            m.put("top3_avg_vs_mkt", r.get("top3_avg")); m.put("bottom3_avg_vs_mkt", r.get("bottom3_avg")); m.put("emerging_hit_rate", r.get("emerging_hit"));
            out.add(m);
            jdbc.update("INSERT INTO sector_track_record(as_of_date,horizon,source,top3_hit_rate,chance_rate,top3_avg_vs_mkt,bottom3_avg_vs_mkt,emerging_hit_rate,days_tested) "
                + "VALUES (current_date,?,?,?,?,?,?,?,?) ON CONFLICT (as_of_date,horizon,source) DO UPDATE SET top3_hit_rate=EXCLUDED.top3_hit_rate, "
                + "chance_rate=EXCLUDED.chance_rate, top3_avg_vs_mkt=EXCLUDED.top3_avg_vs_mkt, bottom3_avg_vs_mkt=EXCLUDED.bottom3_avg_vs_mkt, "
                + "emerging_hit_rate=EXCLUDED.emerging_hit_rate, days_tested=EXCLUDED.days_tested",
                h, src, r.get("top3_hit"), r.get("chance"), r.get("top3_avg"), r.get("bottom3_avg"), r.get("emerging_hit"),
                r.get("days") == null ? 0 : ((Number) r.get("days")).intValue());
        }
        return out;
    }

    /**
     * Leak check: each stock's daily returns are shuffled across days (seeded), prices rebuilt, and the
     * back-test re-run over the latest window. The top-3 rate must then be close to the chance rate.
     */
    public Map<String, Object> leakCheck(long seed) {
        Map<String, TreeMap<String, String>> cls = classification();
        List<String> days = tradingDays();
        if (cls.isEmpty() || days.size() <= WARMUP + 25) return Map.of("status", "NOT_ENOUGH_DATA");
        List<String> win = days.subList(Math.max(0, days.size() - (WARMUP + CHUNK + 20)), days.size());
        List<SectorEngine.StockDay> rows = load(win.get(0), win.get(win.size() - 1));
        Map<String, List<SectorEngine.StockDay>> by = new HashMap<>();
        for (var r : rows) by.computeIfAbsent(r.symbol(), k -> new ArrayList<>()).add(r);
        Random rnd = new Random(seed);
        List<SectorEngine.StockDay> shuffled = new ArrayList<>();
        by.values().forEach(l -> {
            l.sort(Comparator.comparing(SectorEngine.StockDay::date));
            List<Double> ratios = new ArrayList<>();
            for (int i = 1; i < l.size(); i++) ratios.add(l.get(i).prevClose() > 0 ? l.get(i).close() / l.get(i).prevClose() : 1.0);
            Collections.shuffle(ratios, rnd);
            double c = l.get(0).close();
            shuffled.add(l.get(0));
            for (int i = 1; i < l.size(); i++) {
                double prev = c; c = prev * ratios.get(i - 1);
                var o = l.get(i);
                shuffled.add(new SectorEngine.StockDay(o.symbol(), o.date(), o.series(), c, prev, o.tradedValue(), o.delivPct()));
            }
        });
        var values = SectorEngine.stockValues(shuffled);
        var res = SectorEngine.run(values, win, (s, d) -> industryOf(cls, s, d));
        List<Map.Entry<List<SectorEngine.SectorDay>, Map<String, Double>>> graded = new ArrayList<>();
        for (int k = WARMUP; k < win.size(); k++) {
            var r = res.get(win.get(k));
            if (r == null || r.isEmpty()) continue;
            graded.add(Map.entry(r, SectorEngine.forward(values, win, k, 5, (s, x) -> industryOf(cls, s, x))));
        }
        SectorEngine.TrackRecord t = SectorEngine.track(5, graded);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "OK"); out.put("days_tested", t.daysTested()); out.put("top3_hit_rate", t.top3HitRate()); out.put("chance_rate", t.chanceRate());
        return out;
    }

    // ── Reads for the screens ────────────────────────────────────────────────────────────────

    public String latestRun(String onOrBefore) {
        return jdbc.queryForObject("SELECT max(trade_date)::text FROM sector_signal_daily" + (onOrBefore == null ? "" : " WHERE trade_date <= CAST(? AS date)"),
            String.class, onOrBefore == null ? new Object[0] : new Object[]{onOrBefore});
    }

    public List<Map<String, Object>> outlook(String date) {
        return jdbc.queryForList("SELECT * FROM sector_signal_daily WHERE trade_date = CAST(? AS date) ORDER BY rank_week", date);
    }

    /** The Industry's stocks on a run date with their 1-month return and whether they are counted. */
    public List<Map<String, Object>> stocksOf(String industry, String run) {
        Map<String, TreeMap<String, String>> cls = classification();
        List<String> syms = new ArrayList<>();
        cls.forEach((sym, t) -> { if (industry.equals(industryOf(cls, sym, run))) syms.add(sym); });
        Map<String, Boolean> counted = counted(syms, run);
        List<Map<String, Object>> out = new ArrayList<>();
        if (syms.isEmpty()) return out;
        String in = String.join(",", Collections.nCopies(syms.size(), "?"));
        List<Object> args = new ArrayList<>(); args.add(run); args.addAll(syms);
        for (Map<String, Object> r : jdbc.queryForList("SELECT upper(symbol) AS symbol, close_price AS close, traded_value, delivery_pct FROM broker_delivery_volumes "
                + "WHERE broker_name='nse' AND trade_date=? AND upper(symbol) IN (" + in + ") ORDER BY traded_value DESC NULLS LAST", args.toArray())) {
            Map<String, Object> m = new LinkedHashMap<>(r);
            m.put("counted", Boolean.TRUE.equals(counted.get((String) r.get("symbol"))));
            out.add(m);
        }
        return out;
    }

    /** Liquid/counted flag for symbols on a date: same rules as the engine (series, Rs 10, Rs 50 lakh 20-day average). */
    public Map<String, Boolean> counted(Collection<String> symbols, String date) {
        Map<String, Boolean> out = new HashMap<>();
        if (symbols.isEmpty()) return out;
        String in = String.join(",", Collections.nCopies(symbols.size(), "?"));
        List<Object> args = new ArrayList<>(symbols.stream().map(s -> s.toUpperCase(Locale.ROOT)).toList());
        args.add(date); args.add(date);
        jdbc.query("WITH d AS (SELECT DISTINCT trade_date FROM broker_delivery_volumes WHERE broker_name='nse' AND trade_date <= ? ORDER BY trade_date DESC LIMIT 20) "
 + "SELECT upper(b.symbol), avg(coalesce(b.traded_value,0)) AS tv, count(*) AS n, "
                + "max(CASE WHEN b.trade_date=? THEN b.close_price END) AS c, bool_or(b.series IN ('EQ','BE','BZ')) AS s "
                + "FROM broker_delivery_volumes b JOIN d ON d.trade_date=b.trade_date WHERE b.broker_name='nse' AND upper(b.symbol) IN (" + in + ") GROUP BY 1",
            rs -> { out.put(rs.getString(1), rs.getInt(3) >= 20 && rs.getDouble(2) >= SectorEngine.MIN_TRADED_VALUE && rs.getDouble(4) >= SectorEngine.MIN_PRICE && rs.getBoolean(5)); },
            reorder(args));
        return out;
    }

    /** SQL above takes date, date, then the symbols. */
    private static Object[] reorder(List<Object> args) {
        List<Object> out = new ArrayList<>();
        out.add(args.get(args.size() - 2)); out.add(args.get(args.size() - 1));
        out.addAll(args.subList(0, args.size() - 2));
        return out.toArray();
    }
}
