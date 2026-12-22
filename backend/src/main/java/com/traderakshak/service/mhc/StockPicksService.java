package com.traderakshak.service.mhc;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.*;

/**
 * Stock Picks (docs/04): an uploaded pick is filled in once from the NSE delivery file of its run date and
 * the Sector Strength run of the session before it, held for 22 trading days and closed on the 22nd day's
 * close. Values saved at upload never change afterwards.
 */
@Service
public class StockPicksService {

    private final JdbcTemplate jdbc;
    private final SectorService sectors;

    public StockPicksService(JdbcTemplate jdbc, SectorService sectors) { this.jdbc = jdbc; this.sectors = sectors; }

    public record Rejected(int line, String symbol, String reason) {}

    /**
     * CSV with a header: Symbol and Run date are required; Strategy, Market cap and Volume prediction are
     * optional. Returns loaded and rejected rows with reasons; writes one upload_logs row.
     */
    public Map<String, Object> upload(String fileName, String csv, long userId) {
        NseFileParsers.requireNotHtml(csv);
        String[] lines = csv.replace("\uFEFF", "").split("\r?\n");
        if (lines.length < 2) throw new IllegalArgumentException("The file has no rows");
        Map<String, Integer> h = NseFileParsers.header(NseFileParsers.split(lines[0]));
        Integer cSym = first(h, "SYMBOL", "STOCK", "STOCKSYMBOL"), cDate = first(h, "RUNDATE", "DATE", "TRADEDATE");
        if (cSym == null || cDate == null) throw new IllegalArgumentException("The file needs the columns Symbol and Run date");
        Integer cStr = first(h, "STRATEGY"), cCap = first(h, "MARKETCAP"), cVp = first(h, "VOLUMEPREDICTION");
        List<String> days = sectors.tradingDays();
        int loaded = 0;
        List<Rejected> rejected = new ArrayList<>();
        Long uploadId = jdbc.queryForObject("INSERT INTO upload_logs(user_id,file_name,data_type,source,status,uploaded_at,created_at) "
            + "VALUES (?,?,'STOCK_PICKS','UPLOAD','PROCESSING',now()::text,now()::text) RETURNING id", Long.class, userId, fileName);
        for (int i = 1; i < lines.length; i++) {
            if (lines[i].isBlank()) continue;
            List<String> f = NseFileParsers.split(lines[i]);
            String sym = NseFileParsers.text(f, cSym);
            LocalDate run = NseFileParsers.date(NseFileParsers.text(f, cDate));
            if (sym == null) { rejected.add(new Rejected(i + 1, null, "No symbol")); continue; }
            sym = sym.toUpperCase(Locale.ROOT);
            if (run == null) { rejected.add(new Rejected(i + 1, sym, "Run date not readable")); continue; }
            String strategy = Optional.ofNullable(NseFileParsers.text(f, cStr)).orElse("RSI 45");
            try {
                String reason = addPick(sym, run, strategy, NseFileParsers.text(f, cCap), NseFileParsers.text(f, cVp), userId, uploadId, days);
                if (reason == null) loaded++; else rejected.add(new Rejected(i + 1, sym, reason));
            } catch (org.springframework.dao.DuplicateKeyException e) {
                rejected.add(new Rejected(i + 1, sym, "Already uploaded for this run date and strategy"));
            }
        }
        jdbc.update("UPDATE upload_logs SET status=?, total_records=?, imported_records=?, failed_records=? WHERE id=?",
            loaded > 0 ? "COMPLETED" : "FAILED", loaded + rejected.size(), loaded, rejected.size(), uploadId);
        updateOpen();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("upload_id", uploadId); out.put("loaded", loaded); out.put("rejected", rejected);
        return out;
    }

    private static Integer first(Map<String, Integer> h, String... keys) {
        for (String k : keys) if (h.containsKey(k)) return h.get(k);
        return null;
    }

    /** Null when stored; otherwise why not. */
    String addPick(String sym, LocalDate run, String strategy, String cap, String vp, long userId, Long uploadId, List<String> days) {
        List<Map<String, Object>> hist = jdbc.queryForList("SELECT trade_date, close_price, traded_quantity, delivery_quantity FROM broker_delivery_volumes "
            + "WHERE broker_name='nse' AND upper(symbol)=? AND trade_date<=? AND close_price>0 ORDER BY trade_date DESC LIMIT 61", sym, run.toString());
        if (hist.isEmpty() || !run.toString().equals(hist.get(0).get("trade_date")))
            return "No close for " + sym + " on " + run + " in the NSE delivery file";
        Collections.reverse(hist);
        List<Double> closes = new ArrayList<>(), qty = new ArrayList<>();
        for (Map<String, Object> r : hist) { closes.add(((Number) r.get("close_price")).doubleValue()); qty.add(r.get("traded_quantity") == null ? 0.0 : ((Number) r.get("traded_quantity")).doubleValue()); }
        Object dq = hist.get(hist.size() - 1).get("delivery_quantity");
        StockPicksEngine.Entry e = StockPicksEngine.entry(closes, qty, dq == null ? null : ((Number) dq).doubleValue());
        // Stage and rank from the session before the run date; never updated afterwards.
        int idx = days.indexOf(run.toString());
        String before = idx > 0 ? days.get(idx - 1) : null;
        String industry = null, stage = null; Integer rank = null; String outlookDate = null;
        if (before != null) {
            Map<String, TreeMap<String, String>> cls = sectors.classification();
            industry = SectorService.industryOf(cls, sym, before);
            outlookDate = sectors.latestRun(before);
            if (outlookDate != null && outlookDate.equals(before) && industry != null) {
                List<Map<String, Object>> s = jdbc.queryForList("SELECT stage, rank_week FROM sector_signal_daily WHERE trade_date=CAST(? AS date) AND sector=?", before, industry);
                if (s.isEmpty()) stage = "NOT_RANKED";
                else { stage = (String) s.get(0).get("stage"); rank = ((Number) s.get(0).get("rank_week")).intValue(); }
            } else stage = industry == null ? "NOT_RANKED" : "UNKNOWN";
        } else stage = "UNKNOWN";
        jdbc.update("INSERT INTO stock_pick(symbol,run_date,strategy,market_cap,volume_prediction,entry_price,run_volume,run_delivery_pct,volume_ratio,rsi14,sma60,"
            + "sector,stage,rank_week,outlook_date,uploaded_by,upload_id) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,CAST(? AS date),?,?)",
            sym, run, strategy, cap, vp, e.entryPrice(), e.volume() == null ? null : e.volume().longValue(), e.deliveryPct(), e.volumeRatio(), e.rsi14(), e.sma60(),
            industry, stage, rank, outlookDate, userId, uploadId);
        return null;
    }

    /** Closes every open pick whose 22nd trading day is stored. Returns how many were closed. */
    public int updateOpen() {
        List<String> days = sectors.tradingDays();
        int closed = 0;
        for (Map<String, Object> p : jdbc.queryForList("SELECT pick_id, symbol, run_date::text AS run FROM stock_pick WHERE status='OPEN'")) {
            String exit = StockPicksEngine.exitDay(days, (String) p.get("run"));
            if (exit == null) continue;
            List<Double> c = jdbc.queryForList("SELECT close_price FROM broker_delivery_volumes WHERE broker_name='nse' AND upper(symbol)=? AND trade_date<=? "
                + "AND close_price>0 ORDER BY trade_date DESC LIMIT 1", Double.class, p.get("symbol"), exit);
            if (c.isEmpty()) continue;
            closed += jdbc.update("UPDATE stock_pick SET status='CLOSED', exit_date=CAST(? AS date), exit_price=? WHERE pick_id=? AND status='OPEN'", exit, c.get(0), p.get("pick_id"));
        }
        return closed;
    }

    /** Picks with their latest return, days held and status text. */
    public List<Map<String, Object>> list(String strategy, String from, String to, String stage) {
        List<String> days = sectors.tradingDays();
        String today = days.isEmpty() ? null : days.get(days.size() - 1);
        StringBuilder sql = new StringBuilder("SELECT p.*, p.run_date::text AS run, p.exit_date::text AS exit, (SELECT close_price FROM broker_delivery_volumes b "
            + "WHERE b.broker_name='nse' AND upper(b.symbol)=p.symbol AND b.close_price>0 ORDER BY b.trade_date DESC LIMIT 1) AS latest FROM stock_pick p WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (strategy != null && !strategy.isBlank()) { sql.append(" AND p.strategy=?"); args.add(strategy); }
        if (from != null && !from.isBlank()) { sql.append(" AND p.run_date>=CAST(? AS date)"); args.add(from); }
        if (to != null && !to.isBlank()) { sql.append(" AND p.run_date<=CAST(? AS date)"); args.add(to); }
        if (stage != null && !stage.isBlank()) { sql.append(" AND p.stage=?"); args.add(stage); }
        sql.append(" ORDER BY p.run_date DESC, p.symbol");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> p : jdbc.queryForList(sql.toString(), args.toArray())) {
            Map<String, Object> m = new LinkedHashMap<>(p);
            double entry = ((Number) p.get("entry_price")).doubleValue();
            boolean closed = "CLOSED".equals(p.get("status"));
            Object px = closed ? p.get("exit_price") : p.get("latest");
            Double ret = px == null ? null : StockPicksEngine.returnPct(entry, ((Number) px).doubleValue());
            int held = closed ? StockPicksEngine.HOLD_DAYS : today == null ? 0 : StockPicksEngine.daysHeld(days, (String) p.get("run"), today);
            m.put("return_pct", ret == null ? null : LevelsService.round(ret, 2));
            m.put("days_held", held);
            m.put("status_text", StockPicksEngine.statusText(held, closed, ret));
            m.remove("latest");
            out.add(m);
        }
        return out;
    }

    /** "Since run date, by sector stage": picks, average return and how many are at 0% or above. */
    public List<Map<String, Object>> byStage(List<Map<String, Object>> picks) {
        Map<String, List<Double>> g = new LinkedHashMap<>();
        for (String s : List.of("LEADING", "WEAKENING", "EMERGING", "LAGGING", "NOT_RANKED", "UNKNOWN")) g.put(s, new ArrayList<>());
        for (Map<String, Object> p : picks) if (p.get("return_pct") != null) g.computeIfAbsent(String.valueOf(p.get("stage")), k -> new ArrayList<>()).add(((Number) p.get("return_pct")).doubleValue());
        List<Map<String, Object>> out = new ArrayList<>();
        g.forEach((s, r) -> {
            if (r.isEmpty()) return;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("stage", s); m.put("picks", r.size());
            m.put("avg_return", LevelsService.round(r.stream().mapToDouble(Double::doubleValue).average().orElse(0), 2));
            m.put("up", r.stream().filter(StockPicksEngine::win).count());
            out.add(m);
        });
        return out;
    }

    /** Strategy fit: closed picks of one strategy by stage, ahead/behind the market, and Week rank band. */
    public Map<String, Object> strategyFit(String strategy) {
        List<Map<String, Object>> closed = jdbc.queryForList("SELECT stage, rank_week, (exit_price/entry_price - 1)*100 AS r FROM stock_pick WHERE status='CLOSED' AND strategy=? "
            + "AND stage IN ('LEADING','WEAKENING','EMERGING','LAGGING')", strategy);
        Map<String, List<Double>> st = new LinkedHashMap<>(), ab = new LinkedHashMap<>(), rk = new LinkedHashMap<>();
        for (String s : List.of("LEADING", "WEAKENING", "EMERGING", "LAGGING")) st.put(s, new ArrayList<>());
        ab.put("AHEAD", new ArrayList<>()); ab.put("BEHIND", new ArrayList<>());
        for (String b : List.of("1-10", "11-25", "26+")) rk.put(b, new ArrayList<>());
        for (Map<String, Object> c : closed) {
            double r = ((Number) c.get("r")).doubleValue();
            String s = (String) c.get("stage");
            st.get(s).add(r);
            ab.get(s.equals("LEADING") || s.equals("WEAKENING") ? "AHEAD" : "BEHIND").add(r);
            String band = StockPicksEngine.rankBand(c.get("rank_week") == null ? null : ((Number) c.get("rank_week")).intValue());
            if (band != null) rk.get(band).add(r);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("strategy", strategy);
        out.put("closed_picks", closed.size());
        out.put("by_stage", st.entrySet().stream().map(e -> StockPicksEngine.group(e.getKey(), e.getValue())).toList());
        out.put("ahead_behind", ab.entrySet().stream().map(e -> StockPicksEngine.group(e.getKey(), e.getValue())).toList());
        out.put("by_rank", rk.entrySet().stream().map(e -> StockPicksEngine.group(e.getKey(), e.getValue())).toList());
        return out;
    }
}
