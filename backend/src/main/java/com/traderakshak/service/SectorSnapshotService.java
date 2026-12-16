package com.traderakshak.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Sector history (design v5, 15.5): one row per sector per session in {@code sector_snapshot}, from the same
 * Nifty 500 sector scan the Opportunity Scanner shows.
 *
 * <p>The job runs after the close and again every hour into the night, and once the next morning, because a
 * machine that sleeps through one fixed time loses the day (it happened to an 08:10 job). Each run asks whether
 * the newest stored daily session already has its snapshot and scans only when it does not. A rerun for the same
 * session replaces that session's rows in one transaction, so a half-written day cannot block its own repair.
 */
@Slf4j
@Service
public class SectorSnapshotService {

    static final String UPSERT_SQL =
        "INSERT INTO sector_snapshot (trade_date, sector, stocks, sector_health_score, sector_trend, relative_strength, "
      + "sector_return_pct, pct_above_dma20, pct_above_dma50, avg_rsi_change, buy, hold, sell, early_bullish, early_bearish, "
      + "bearish_participation_pct, universe, computed_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?, now()) "
      + "ON CONFLICT (trade_date, sector) DO UPDATE SET stocks = EXCLUDED.stocks, "
      + "sector_health_score = EXCLUDED.sector_health_score, sector_trend = EXCLUDED.sector_trend, "
      + "relative_strength = EXCLUDED.relative_strength, sector_return_pct = EXCLUDED.sector_return_pct, "
      + "pct_above_dma20 = EXCLUDED.pct_above_dma20, pct_above_dma50 = EXCLUDED.pct_above_dma50, "
      + "avg_rsi_change = EXCLUDED.avg_rsi_change, buy = EXCLUDED.buy, hold = EXCLUDED.hold, sell = EXCLUDED.sell, "
      + "early_bullish = EXCLUDED.early_bullish, early_bearish = EXCLUDED.early_bearish, "
      + "bearish_participation_pct = EXCLUDED.bearish_participation_pct, universe = EXCLUDED.universe, computed_at = now()";

    private final SectorOpportunityService sectors;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public SectorSnapshotService(SectorOpportunityService sectors, JdbcTemplate jdbc, PlatformTransactionManager txManager) {
        this.sectors = sectors;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
    }

    /** After the close (16:15 to 23:15) and next morning at 08:15; scans only when the newest session is missing. */
    @Scheduled(cron = "0 15 8,16-23 * * MON-SAT", zone = "Asia/Kolkata")
    public void afterClose() {
        try {
            LocalDate newest = newestDailySession();
            if (newest == null) return;
            if (hasSnapshot(newest)) return;
            int n = snapshot();
            log.info("[SectorSnapshot] Stored {} sector rows (newest daily session {}).", n, newest);
        } catch (Exception e) {
            log.warn("[SectorSnapshot] Run failed: {}", e.getMessage());
        }
    }

    /** Scans now and stores the result under the session the candles describe. Returns the rows written. */
    @SuppressWarnings("unchecked")
    public int snapshot() {
        Map<String, Object> scan = sectors.scan();
        if (!Boolean.TRUE.equals(scan.get("success"))) return 0;
        LocalDate day = sessionOf((List<Map<String, Object>>) scan.get("stocks"));
        List<Map<String, Object>> rows = (List<Map<String, Object>>) scan.get("sectors");
        if (day == null || rows == null || rows.isEmpty()) return 0;
        String universe = String.valueOf(scan.getOrDefault("universe", "Nifty 500"));
        List<Object[]> args = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) {
            if (r.get("sector") == null || !(r.get("stocks") instanceof Number)) continue;
            args.add(new Object[]{ Date.valueOf(day), String.valueOf(r.get("sector")), ((Number) r.get("stocks")).intValue(),
                dbl(r.get("sector_health_score")), r.get("sector_trend") == null ? null : String.valueOf(r.get("sector_trend")),
                dbl(r.get("relative_strength")), dbl(r.get("sector_return_pct")), dbl(r.get("pct_above_dma20")),
                dbl(r.get("pct_above_dma50")), dbl(r.get("avg_rsi_change")), intg(r.get("buy")), intg(r.get("hold")),
                intg(r.get("sell")), intg(r.get("early_bullish")), intg(r.get("early_bearish")),
                dbl(r.get("bearish_participation_pct")), universe });
        }
        if (args.isEmpty()) return 0;
        tx.executeWithoutResult(s -> jdbc.batchUpdate(UPSERT_SQL, args));
        return args.size();
    }

    /** The newest session among the scanned stocks (their last daily candle). */
    static LocalDate sessionOf(List<Map<String, Object>> stocks) {
        if (stocks == null) return null;
        LocalDate best = null;
        for (Map<String, Object> s : stocks) {
            Object v = s.get("last_updated");
            if (v == null) continue;
            try {
                LocalDate d = LocalDate.parse(String.valueOf(v).substring(0, 10));
                if (best == null || d.isAfter(best)) best = d;
            } catch (Exception ignored) { /* not a date */ }
        }
        return best;
    }

    private LocalDate newestDailySession() {
        String d = jdbc.queryForObject(
            "SELECT MAX(trade_date)::text FROM broker_market_candles WHERE UPPER(COALESCE(candle_mode,'')) = ?",
            String.class, "DAILY");
        if (d == null || d.length() < 10) return null;
        return LocalDate.parse(d.substring(0, 10));
    }

    private boolean hasSnapshot(LocalDate day) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM sector_snapshot WHERE trade_date = ?", Integer.class, Date.valueOf(day));
        return n != null && n > 0;
    }

    private static Double dbl(Object o) { return o instanceof Number n ? n.doubleValue() : null; }
    private static Integer intg(Object o) { return o instanceof Number n ? n.intValue() : null; }
}
