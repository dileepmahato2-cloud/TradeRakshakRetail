package com.traderakshak.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.entity.User;
import com.traderakshak.repository.UserRepository;
import com.traderakshak.security.PermissionService;
import com.traderakshak.service.scanner.ScannerService;
import com.traderakshak.util.DateUtil;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Date;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.*;

/**
 * Keeps, for its owner only, what a person's own strategy finds at 3:15 PM. Called by
 * {@link QualifiedStocksRecorder} after the platform's lists, so it can never delay those.
 *
 * <p>The strategy runs as its owner, who must still be active and still be allowed to use My Logic.
 * Each is stored on its own: one that fails does not stop the others. A failed one is tried again
 * until the evening, a stored one never changes.
 */
@Service @Slf4j
public class OwnLogicRecorder {

    @PersistenceContext private EntityManager em;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ScannerService scanner;
    private final UserRepository users;
    private final PermissionService permissions;
    private final ObjectMapper json;

    public OwnLogicRecorder(JdbcTemplate jdbc, PlatformTransactionManager tm, ScannerService scanner, UserRepository users,
                            PermissionService permissions, ObjectMapper json) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(tm);
        this.scanner = scanner;
        this.users = users;
        this.permissions = permissions;
        this.json = json;
    }

    void recordDay(LocalDateTime now) {
        LocalDate day = now.toLocalDate();
        List<Map<String, Object>> due = jdbc.queryForList("SELECT s.id,s.user_id FROM scanner_strategies s WHERE s.track_daily AND s.deleted_at IS NULL "
            + "AND NOT EXISTS (SELECT 1 FROM scanner_tracking_runs r WHERE r.strategy_id=s.id AND r.run_date=? AND r.status<>'FAILED') ORDER BY s.user_id,s.id", Date.valueOf(day));
        if (due.isEmpty()) return;
        String noPrices = pricesMissing(now);
        for (Map<String, Object> s : due) {
            long id = ((Number) s.get("id")).longValue(), owner = ((Number) s.get("user_id")).longValue();
            User u = users.findById(owner).orElse(null);
            if (u == null || !u.isEnabled() || !permissions.can(u, "my_logic.view")) continue;
            try {
                if (noPrices != null) failed(id, day, noPrices);
                else record(u, id, now);
            } catch (Exception e) {
                log.warn("[OwnLogic] Strategy {} for {}: {}", id, day, e.getMessage());
                failed(id, day, "The scan could not be finished.");
            }
        }
    }

    /** Why nothing can be scanned now, asked once instead of by every strategy. Null when prices of the day are there. */
    private String pricesMissing(LocalDateTime now) {
        LocalDate day = now.toLocalDate();
        Integer closes = jdbc.queryForObject("SELECT COUNT(*) FROM (SELECT 1 FROM broker_market_candles WHERE candle_mode='DAILY' AND exchange_segment='NSE_EQ' AND trade_date=? LIMIT 1) x",
            Integer.class, day.toString());
        if (closes != null && closes > 0) return null;
        String newest = jdbc.queryForObject("SELECT MAX(price_updated_at) FROM live_price_quotes", String.class);
        LocalTime needed = (now.toLocalTime().isAfter(QualifiedStocksRecorder.CLOSE) ? QualifiedStocksRecorder.CLOSE : now.toLocalTime())
            .minusMinutes(QualifiedStocksRecorder.MAX_QUOTE_AGE_MINUTES);
        return newest == null || newest.replace('T', ' ').compareTo(day + " " + needed.withNano(0)) < 0 ? "No live prices at that time." : null;
    }

    @SuppressWarnings("unchecked")
    private void record(User owner, long id, LocalDateTime now) {
        LocalDate day = now.toLocalDate();
        Map<String, Object> s = scanner.get(owner.getId(), id);
        if (s == null) return;
        Long watchlist = s.get("watchlist_id") instanceof Number n ? (Long) n.longValue() : null;
        Map<String, Object> r = scanner.scan(new ScannerService.ScanRequest((com.fasterxml.jackson.databind.JsonNode) s.get("definition"),
            String.valueOf(s.get("universe")), watchlist, true, null), owner.getId());
        if (r.containsKey("errors")) { failed(id, day, "The conditions are not complete."); return; }
        int evaluated = ((Number) r.get("evaluated")).intValue(), current = ((Number) r.get("as_of_count")).intValue();
        if (evaluated == 0) { failed(id, day, r.get("note") == null ? "No stock could be checked." : String.valueOf(r.get("note"))); return; }
        if (!day.toString().equals(r.get("as_of")) || current < evaluated * QualifiedStocksRecorder.MIN_QUOTE_COVERAGE) {
            failed(id, day, "Prices of the day were there for only " + (day.toString().equals(r.get("as_of")) ? current : 0) + " of " + evaluated + " stocks.");
            return;
        }
        // A stock without a price of the day was judged on an older one.
        List<Map<String, Object>> rows = ((List<Map<String, Object>>) r.get("rows")).stream().filter(x -> day.toString().equals(x.get("date"))).toList();
        LocalDateTime at = LocalDateTime.now(DateUtil.IST).withNano(0);
        boolean late = QualifiedStocksRecorder.isLate(now, day);
        Map<String, String> names = rows.isEmpty() ? Map.of() : EligibleStockQualificationService.stockNames(em, rows.stream().map(x -> String.valueOf(x.get("symbol"))).toList());
        Map<String, String> sectors = sectors(rows);
        tx.executeWithoutResult(t -> {
            int first = run(id, day, late ? "LATE" : "DONE", rows.size(), Boolean.TRUE.equals(r.get("truncated")) ? "Only the first " + rows.size() + " stocks were kept." : null);
            if (first == 0) return;
            int rank = 0;
            for (Map<String, Object> x : rows) {
                String symbol = String.valueOf(x.get("symbol"));
                jdbc.update("INSERT INTO qualified_stocks(qualified_date,qualified_at,symbol,stock_name,sector,source_type,logic_id,owner_user_id,institution_id,rank_no,"
                    + "price,change_pct,volume,admin_detail,origin) VALUES (?,?,?,?,?,'USER_LOGIC',?,?,?,?,?,?,?,CAST(? AS jsonb),?) ON CONFLICT DO NOTHING",
                    Date.valueOf(day), at.atZone(DateUtil.IST).toOffsetDateTime(), symbol, names.get(symbol), sectors.get(symbol), id, owner.getId(), owner.getInstitutionId(), ++rank,
                    x.get("close"), x.get("change_pct"), ((Number) x.get("volume")).doubleValue(), detail(String.valueOf(r.get("readable"))), late ? "LATE" : "LIVE");
            }
        });
    }

    private Map<String, String> sectors(List<Map<String, Object>> rows) {
        Map<String, String> out = new HashMap<>();
        if (rows.isEmpty()) return out;
        String[] symbols = rows.stream().map(x -> String.valueOf(x.get("symbol"))).toArray(String[]::new);
        jdbc.query(con -> {
            var ps = con.prepareStatement("SELECT DISTINCT ON (upper(trim(symbol))) upper(trim(symbol)),trim(sector) FROM tracked_stocks "
                + "WHERE upper(trim(symbol))=ANY(?) AND COALESCE(trim(sector),'')<>'' ORDER BY upper(trim(symbol)),id DESC");
            ps.setArray(1, con.createArrayOf("text", symbols));
            return ps;
        }, rs -> { out.put(rs.getString(1), rs.getString(2)); });
        return out;
    }

    /** The conditions as they were that day: the owner may change them later. */
    private String detail(String readable) {
        try { return json.writeValueAsString(Map.of("rule", readable)); } catch (Exception e) { return "{}"; }
    }

    private void failed(long id, LocalDate day, String why) { run(id, day, "FAILED", 0, why); }

    private int run(long id, LocalDate day, String status, int stored, String note) {
        return jdbc.update("INSERT INTO scanner_tracking_runs(strategy_id,run_date,status,stored_count,note) VALUES (?,?,?,?,?) "
            + "ON CONFLICT (strategy_id,run_date) DO UPDATE SET status=EXCLUDED.status,stored_count=EXCLUDED.stored_count,note=EXCLUDED.note,recorded_at=now() "
            + "WHERE scanner_tracking_runs.status='FAILED'", id, Date.valueOf(day), status, stored, note);
    }
}
