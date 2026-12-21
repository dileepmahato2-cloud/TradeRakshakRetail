package com.traderakshak.service.fnobt;

import com.traderakshak.entity.User;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reading a finished run: the ranked pairs, the heatmap, and one pair's trades.
 *
 * <p>Ranking never offers win rate alone. Every row carries its trade count and both halves of the
 * range, and {@link #combinations} reports the spread of the chosen metric across the whole grid
 * beside the best row - following the existing optimizer's reasoning that a top result far better
 * than its neighbours is usually the sample speaking rather than the setting.
 */
@Service
public class FnoBtResultService {

    /** Rows under this many trades are flagged, not hidden: the reader decides what is enough. */
    public static final int THIN_SAMPLE = 30;

    @PersistenceContext
    private EntityManager em;

    private boolean owns(User user, long runId) {
        Object n = em.createNativeQuery(
            "SELECT COUNT(*) FROM fno_bt_run WHERE id=:id AND owner_user_id=:uid")
            .setParameter("id", runId).setParameter("uid", user.getId()).getSingleResult();
        return ((Number) n).intValue() > 0;
    }

    /** Every pair of a run with its figures, ordered by the requested metric. Null when not owned. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> combinations(User user, long runId, String sortBy, int minTrades) {
        if (!owns(user, runId)) return null;
        String order = switch (sortBy == null ? "" : sortBy) {
            case "winRate"      -> "win_rate_pct DESC NULLS LAST";
            case "profitFactor" -> "profit_factor DESC NULLS LAST";
            case "drawdown"     -> "max_drawdown ASC";
            case "riskReward"   -> "risk_reward DESC NULLS LAST";
            case "trades"       -> "total_trades DESC";
            default             -> "net_profit DESC";
        };
        List<Object[]> rows = em.createNativeQuery(
            "SELECT id, open_rule, close_rule, total_trades, winning_trades, losing_trades, win_rate_pct, "
          + "gross_profit, gross_loss, net_profit, avg_profit_per_win, avg_loss_per_loss, profit_factor, "
          + "risk_reward, max_drawdown, avg_holding_bars, avg_holding_days, max_consec_wins, "
          + "max_consec_losses, total_charges, in_sample_net, in_sample_trades, out_sample_net, "
          + "out_sample_trades FROM fno_bt_combination WHERE run_id=:r AND total_trades >= :mt "
          + "ORDER BY " + order)
            .setParameter("r", runId).setParameter("mt", Math.max(0, minTrades)).getResultList();

        List<Map<String, Object>> list = new ArrayList<>();
        for (Object[] r : rows) list.add(row(r));

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("combinations", list);
        m.put("thinSampleBelow", THIN_SAMPLE);
        m.put("spread", spread(list, sortBy));
        return m;
    }

    /**
     * How far the best row stands above the rest of the grid on the chosen metric. A wide spread
     * with one outlier is the sample speaking; a flat grid means the setting barely matters, which
     * is the more robust finding and the one a single "best parameters" line would hide.
     */
    static Map<String, Object> spread(List<Map<String, Object>> rows, String sortBy) {
        String field = switch (sortBy == null ? "" : sortBy) {
            case "winRate"      -> "winRatePct";
            case "profitFactor" -> "profitFactor";
            case "drawdown"     -> "maxDrawdown";
            case "riskReward"   -> "riskReward";
            default             -> "netProfit";
        };
        List<Double> vals = rows.stream()
            .map(r -> r.get(field))
            .filter(v -> v instanceof Number)
            .map(v -> ((Number) v).doubleValue())
            .sorted()
            .toList();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("metric", field);
        if (vals.isEmpty()) { m.put("count", 0); return m; }
        double best = vals.get(vals.size() - 1), worst = vals.get(0);
        double median = vals.get(vals.size() / 2);
        m.put("count", vals.size());
        m.put("best", best);
        m.put("worst", worst);
        m.put("median", median);
        m.put("bestOverMedian", median == 0 ? null : Math.round((best - median) * 100.0) / 100.0);
        return m;
    }

    /** The heatmap grid: opening level down, closing level across, one metric per cell. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> heatmap(User user, long runId, String metric) {
        if (!owns(user, runId)) return null;
        String col = switch (metric == null ? "" : metric) {
            case "winRate"      -> "win_rate_pct";
            case "profitFactor" -> "profit_factor";
            case "drawdown"     -> "max_drawdown";
            default             -> "net_profit";
        };
        List<Object[]> rows = em.createNativeQuery(
            "SELECT open_rule, close_rule, " + col + ", total_trades, id "
          + "FROM fno_bt_combination WHERE run_id=:r ORDER BY open_rule, close_rule")
            .setParameter("r", runId).getResultList();

        List<String> opens = new ArrayList<>(), closes = new ArrayList<>();
        List<Map<String, Object>> cells = new ArrayList<>();
        for (Object[] r : rows) {
            String o = String.valueOf(r[0]), c = String.valueOf(r[1]);
            if (!opens.contains(o)) opens.add(o);
            if (!closes.contains(c)) closes.add(c);
            Map<String, Object> cell = new LinkedHashMap<>();
            cell.put("open", o);
            cell.put("close", c);
            cell.put("value", r[2] == null ? null : ((Number) r[2]).doubleValue());
            cell.put("trades", ((Number) r[3]).intValue());
            cell.put("combinationId", ((Number) r[4]).longValue());
            cells.add(cell);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("metric", metric == null ? "netProfit" : metric);
        m.put("openRules", opens);
        m.put("closeRules", closes);
        m.put("cells", cells);
        m.put("thinSampleBelow", THIN_SAMPLE);
        return m;
    }

    /** One pair's trades, newest first. Null when the run is not this login's. */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> trades(User user, long runId, long combinationId, int limit) {
        if (!owns(user, runId)) return null;
        List<Object[]> rows = em.createNativeQuery(
            "SELECT t.symbol, t.qualifying_date, t.open_date, t.open_time, t.open_price, t.open_k, t.open_d, "
          + "t.close_date, t.close_time, t.close_price, t.close_k, t.close_d, t.close_rule, "
          + "t.holding_bars, t.holding_days, t.quantity, t.gross_pnl, t.charges, t.net_pnl, t.outcome "
          + "FROM fno_bt_trade t JOIN fno_bt_combination c ON c.id = t.combination_id "
          + "WHERE c.run_id = :r AND t.combination_id = :c ORDER BY t.open_date, t.symbol LIMIT :lim")
            .setParameter("r", runId).setParameter("c", combinationId)
            .setParameter("lim", Math.max(1, Math.min(limit, 20_000))).getResultList();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object[] r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("symbol", s(r[0]));
            m.put("qualifyingDate", s(r[1]));
            m.put("openDate", s(r[2]));
            m.put("openTime", s(r[3]));
            m.put("openPrice", d(r[4]));
            m.put("openK", d(r[5]));
            m.put("openD", d(r[6]));
            m.put("closeDate", s(r[7]));
            m.put("closeTime", s(r[8]));
            m.put("closePrice", d(r[9]));
            m.put("closeK", d(r[10]));
            m.put("closeD", d(r[11]));
            m.put("closeRule", s(r[12]));
            m.put("holdingBars", i(r[13]));
            m.put("holdingDays", i(r[14]));
            m.put("quantity", i(r[15]));
            m.put("grossPnl", d(r[16]));
            m.put("charges", d(r[17]));
            m.put("netPnl", d(r[18]));
            m.put("outcome", s(r[19]));
            out.add(m);
        }
        return out;
    }

    /** The equity curve and monthly figures for one pair, built from its trades in closing order. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> curve(User user, long runId, long combinationId) {
        if (!owns(user, runId)) return null;
        List<Object[]> rows = em.createNativeQuery(
            "SELECT COALESCE(t.close_date, t.open_date), t.net_pnl FROM fno_bt_trade t "
          + "JOIN fno_bt_combination c ON c.id = t.combination_id "
          + "WHERE c.run_id=:r AND t.combination_id=:c ORDER BY COALESCE(t.close_date, t.open_date), t.id")
            .setParameter("r", runId).setParameter("c", combinationId).getResultList();

        List<Map<String, Object>> points = new ArrayList<>();
        Map<String, Double> monthly = new LinkedHashMap<>();
        double equity = 0, peak = 0;
        for (Object[] r : rows) {
            String date = s(r[0]);
            double net = d(r[1]) == null ? 0 : d(r[1]);
            equity += net;
            peak = Math.max(peak, equity);
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("date", date);
            p.put("equity", Math.round(equity * 100.0) / 100.0);
            p.put("drawdown", Math.round((equity - peak) * 100.0) / 100.0);
            points.add(p);
            if (date != null && date.length() >= 7)
                monthly.merge(date.substring(0, 7), net, Double::sum);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("points", points);
        m.put("monthly", monthly.entrySet().stream().map(e -> Map.<String, Object>of(
            "month", e.getKey(), "net", Math.round(e.getValue() * 100.0) / 100.0)).toList());
        return m;
    }

    /** Per-stock figures across one pair, so a result resting on two names shows it. */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> byStock(User user, long runId, long combinationId) {
        if (!owns(user, runId)) return null;
        List<Object[]> rows = em.createNativeQuery(
            "SELECT t.symbol, COUNT(*), SUM(t.net_pnl), "
          + "SUM(CASE WHEN t.net_pnl > 0 THEN 1 ELSE 0 END) "
          + "FROM fno_bt_trade t JOIN fno_bt_combination c ON c.id = t.combination_id "
          + "WHERE c.run_id=:r AND t.combination_id=:c GROUP BY t.symbol ORDER BY SUM(t.net_pnl) DESC")
            .setParameter("r", runId).setParameter("c", combinationId).getResultList();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object[] r : rows) {
            int trades = ((Number) r[1]).intValue();
            int wins = ((Number) r[3]).intValue();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("symbol", s(r[0]));
            m.put("trades", trades);
            m.put("netProfit", Math.round(((Number) r[2]).doubleValue() * 100.0) / 100.0);
            m.put("winRatePct", trades == 0 ? null : Math.round(1000.0 * wins / trades) / 10.0);
            out.add(m);
        }
        return out;
    }

    /**
     * Prunes trades of all but the newest {@code keepRuns} runs of an owner. Metrics are kept for
     * every run, because they are small and they are what a comparison reads; the trade rows behind
     * an old run are the bulk and are rebuildable by running it again.
     */
    @Transactional
    public int pruneTrades(long ownerUserId, int keepRuns) {
        return em.createNativeQuery(
            "DELETE FROM fno_bt_trade WHERE combination_id IN ("
          + "  SELECT c.id FROM fno_bt_combination c WHERE c.run_id IN ("
          + "    SELECT id FROM fno_bt_run WHERE owner_user_id = :uid "
          + "    ORDER BY started_at DESC OFFSET :keep))")
            .setParameter("uid", ownerUserId).setParameter("keep", Math.max(0, keepRuns))
            .executeUpdate();
    }

    static Map<String, Object> row(Object[] r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("combinationId", ((Number) r[0]).longValue());
        m.put("openRule", s(r[1]));
        m.put("closeRule", s(r[2]));
        m.put("totalTrades", i(r[3]));
        m.put("winningTrades", i(r[4]));
        m.put("losingTrades", i(r[5]));
        m.put("winRatePct", d(r[6]));
        m.put("grossProfit", d(r[7]));
        m.put("grossLoss", d(r[8]));
        m.put("netProfit", d(r[9]));
        m.put("avgProfitPerWin", d(r[10]));
        m.put("avgLossPerLoss", d(r[11]));
        m.put("profitFactor", d(r[12]));
        m.put("riskReward", d(r[13]));
        m.put("maxDrawdown", d(r[14]));
        m.put("avgHoldingBars", d(r[15]));
        m.put("avgHoldingDays", d(r[16]));
        m.put("maxConsecWins", i(r[17]));
        m.put("maxConsecLosses", i(r[18]));
        m.put("totalCharges", d(r[19]));
        m.put("inSampleNet", d(r[20]));
        m.put("inSampleTrades", i(r[21]));
        m.put("outSampleNet", d(r[22]));
        m.put("outSampleTrades", i(r[23]));
        return m;
    }

    static String s(Object o) { return o == null ? null : String.valueOf(o); }
    static Double d(Object o) { return o == null ? null : ((Number) o).doubleValue(); }
    static Integer i(Object o) { return o == null ? null : ((Number) o).intValue(); }
}
