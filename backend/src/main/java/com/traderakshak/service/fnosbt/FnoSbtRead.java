package com.traderakshak.service.fnosbt;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.*;

/** Reading back a login's backtests: the list, one run with every combination, and one combination's trades. */
@Service
@RequiredArgsConstructor
public class FnoSbtRead {

    private final JdbcTemplate jdbc;

    public List<Map<String, Object>> runs(long owner) {
        return jdbc.queryForList(
            "SELECT r.id, r.name, r.status, r.progress, r.progress_text AS \"progressText\", r.message, r.n_stocks AS \"nStocks\", "
          + "r.cfg_json AS cfg, (EXTRACT(EPOCH FROM r.started_at AT TIME ZONE current_setting('TimeZone')) * 1000)::bigint AS at, "
          + "(SELECT count(*) FROM fno_sbt_result x WHERE x.run_id = r.id) AS combos, "
          + "(SELECT count(*) FROM fno_sbt_result x WHERE x.run_id = r.id AND x.net_profit > 0) AS profitable, "
          + "(SELECT count(*) FROM fno_sbt_result x WHERE x.run_id = r.id AND x.robust) AS robust "
          + "FROM fno_sbt_run r WHERE r.owner_user_id = ? ORDER BY r.started_at DESC", owner);
    }

    /** Status only, for polling while a run is in progress. */
    public Map<String, Object> status(long owner, long id) {
        List<Map<String, Object>> r = jdbc.queryForList(
            "SELECT id, status, progress, progress_text AS \"progressText\", message FROM fno_sbt_run "
          + "WHERE id = ? AND owner_user_id = ?", id, owner);
        return r.isEmpty() ? null : r.get(0);
    }

    /** One run with every combination's figures, as the engine returned them. */
    public Map<String, Object> run(long owner, long id) {
        List<Map<String, Object>> r = jdbc.queryForList(
            "SELECT id, name, status, message, n_stocks AS \"nStocks\", cfg_json AS cfg, result_json AS result, "
          + "(EXTRACT(EPOCH FROM started_at AT TIME ZONE current_setting('TimeZone')) * 1000)::bigint AS at FROM fno_sbt_run WHERE id = ? AND owner_user_id = ?", id, owner);
        if (r.isEmpty()) return null;
        Map<String, Object> m = new LinkedHashMap<>(r.get(0));
        m.put("combos", jdbc.queryForList(
            "SELECT id AS rid, combo_key AS key, timeframe_min AS tf, entry_json AS e, exit_json AS x, score, robust, few, "
          + "signals AS sigs, skip_json AS skip, all_json AS \"all\", is_json AS \"is\", oos_json AS oos "
          + "FROM fno_sbt_result WHERE run_id = ? ORDER BY id", id));
        return m;
    }

    /** One combination's trades, in entry order, in the prototype's trade-report columns. */
    public List<List<Object>> trades(long owner, long runId, long resultId) {
        Integer ok = jdbc.queryForObject("SELECT count(*) FROM fno_sbt_result x JOIN fno_sbt_run r ON r.id = x.run_id "
            + "WHERE x.id = ? AND x.run_id = ? AND r.owner_user_id = ?", Integer.class, resultId, runId, owner);
        if (ok == null || ok == 0) return null;
        return jdbc.query(
            "SELECT symbol, stock_name, trading_date::text, entry_date::text, entry_time, entry_price, entry_k, entry_d, entry_condition, "
          + "exit_date::text, exit_time, exit_price, exit_k, exit_d, exit_condition, holding, quantity, gross_pnl, charges, net_pnl, "
          + "status, entry_ts, exit_ts FROM fno_sbt_trade WHERE result_id = ? ORDER BY entry_ts, id",
            (rs, i) -> {
                List<Object> row = new ArrayList<>(23);
                for (int c = 1; c <= 23; c++) row.add(rs.getObject(c));
                return row;
            }, resultId);
    }

    public boolean delete(long owner, long id) {
        return jdbc.update("DELETE FROM fno_sbt_run WHERE id = ? AND owner_user_id = ? AND status <> 'RUNNING'", id, owner) > 0;
    }
}
