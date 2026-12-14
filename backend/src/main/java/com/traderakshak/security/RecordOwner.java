package com.traderakshak.security;

import com.traderakshak.entity.User;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * "Is this record mine?" for endpoints that take an id in the address.
 *
 * <p>Many of them looked the record up by id alone, so any login could read or change anyone's by
 * counting through the numbers. A record that does not exist gets the same refusal as one that
 * belongs to somebody else.
 */
@Component
public class RecordOwner {

    /** Each finds (owner user id, 1 when shared with everyone) for one id. */
    public enum Kind {
        STRATEGY("SELECT user_id, CASE WHEN is_public=1 AND status='active' THEN 1 ELSE 0 END FROM strategies WHERE id=:id"),
        BACKTEST("SELECT COALESCE(b.user_id, s.user_id), 0 FROM backtests b LEFT JOIN strategies s ON s.id=b.strategy_id WHERE b.id=:id"),
        LIVE_ALERT("SELECT user_id, 0 FROM live_alerts WHERE id=:id"),
        SCANNER("SELECT user_id, CASE WHEN is_template=1 OR is_public=1 THEN 1 ELSE 0 END FROM scanners WHERE id=:id"),
        RANKING_RUN("SELECT user_id, 0 FROM stock_ranking_runs WHERE run_id=:id"),
        CHECKLIST("SELECT user_id, 0 FROM trading_checklist_templates WHERE id=:id"),
        TRADE_BATCH("SELECT user_id, 0 FROM top10_trade_batches WHERE batch_id=:id"),
        UPLOAD_JOB("SELECT user_id, 0 FROM processing_jobs WHERE job_id=:id");

        private final String sql;
        Kind(String sql) { this.sql = sql; }
    }

    @PersistenceContext private EntityManager em;

    /** To change it, or to open something private: the owner, or an operator. */
    public void requireMine(User user, Kind kind, Object id) { check(user, kind, id, false); }

    /** To look at it or use it: also when its owner shared it. */
    public void requireVisible(User user, Kind kind, Object id) { check(user, kind, id, true); }

    private void check(User user, Kind kind, Object id, boolean sharedIsEnough) {
        @SuppressWarnings("unchecked")
        List<Object[]> rows = id == null ? List.of() : em.createNativeQuery(kind.sql).setParameter("id", id).getResultList();
        if (rows.isEmpty()) throw AccessGuard.denied();
        Object[] r = rows.get(0);
        if (sharedIsEnough && r[1] instanceof Number n && n.intValue() == 1) return;
        AccessGuard.requireOwner(user, r[0]);
    }
}
