package com.traderakshak.service.strategybuilder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.traderakshak.security.StrategyBuilderFlag;
import com.traderakshak.service.DhanHistoricalBackfillService;
import com.traderakshak.service.strategybuilder.SbMarketData.Series;
import com.traderakshak.service.strategybuilder.SbStrategies.Version;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The one worker that runs backtests, optimisations and paper sessions, oldest first, one engine process
 * at a time: the server has 2 GB. The queue is the rows with status QUEUED, so a restart loses nothing.
 */
@Service @RequiredArgsConstructor @Slf4j
public class SbWorker {

    private static final int MAX_ATTEMPTS = 2;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final SbJson json;
    private final SbStrategies strategies;
    private final SbMarketData market;
    private final SbEngine engine;
    private final SbPaper paper;
    private final StrategyBuilderFlag flag;

    private final ExecutorService thread = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "strategy-builder-worker"); t.setDaemon(true); return t; });
    private final AtomicBoolean waiting = new AtomicBoolean(), paperDue = new AtomicBoolean(), recovered = new AtomicBoolean();
    private volatile boolean stopping;

    // ── When to look ─────────────────────────────────────────────────────────

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() { paperDue.set(true); wake(); }

    @EventListener public void onQueueChanged(SbRuns.QueueChanged e) { paperDue.set(true); wake(); }
    @EventListener public void onDailyCandlesChanged(DhanHistoricalBackfillService.DailyCandlesChangedEvent e) { paperDue.set(true); wake(); }

    @Scheduled(fixedDelay = 5_000, initialDelay = 30_000)
    public void look() { wake(); }

    @Scheduled(fixedDelay = 10 * 60_000, initialDelay = 90_000)
    public void lookForCandles() { paperDue.set(true); wake(); }

    @PreDestroy
    void stop() { stopping = true; thread.shutdownNow(); }

    private void wake() {
        if (stopping || !flag.on() || !waiting.compareAndSet(false, true)) return;
        try { thread.execute(() -> { waiting.set(false); work(); }); } catch (RejectedExecutionException e) { waiting.set(false); }
    }

    /** Everything there is to do now, on the worker's own thread. */
    private void work() {
        try {
            if (!recovered.getAndSet(true)) recover();
            while (!stopping && next()) { /* the next one */ }
            if (paperDue.getAndSet(false)) paper.advanceAll(() -> stopping);
        } catch (Exception e) { log.error("[StrategyBuilder] Worker stopped early; it looks again in a few seconds", e); }
    }

    /** Jobs this server was running when it stopped: tried once more, then given up with the reason. */
    void recover() {
        for (String table : List.of("backtest_run", "optimization_job")) {
            jdbc.update("UPDATE " + table + " SET status='FAILED', finished_at=now(), error='Interrupted twice by a restart of the server. Start it again.' WHERE status='RUNNING' AND attempts>=" + MAX_ATTEMPTS);
            jdbc.update("UPDATE " + table + " SET status='QUEUED', progress=0 WHERE status='RUNNING'");
        }
    }

    // ── One job ──────────────────────────────────────────────────────────────

    private boolean next() {
        var first = jdbc.queryForList("SELECT * FROM (SELECT 'backtest_run' AS kind, id, created_at FROM backtest_run WHERE status='QUEUED' AND optimization_job_id IS NULL "
            + "UNION ALL SELECT 'optimization_job', id, created_at FROM optimization_job WHERE status='QUEUED') q ORDER BY created_at LIMIT 1");
        if (first.isEmpty()) return false;
        String table = (String) first.get(0).get("kind"), id = (String) first.get(0).get("id");
        // Claimed by changing its status, so a second worker or a cancel in the same moment cannot have it too.
        if (jdbc.update("UPDATE " + table + " SET status='RUNNING', progress=1, attempts=attempts+1, started_at=COALESCE(started_at,now()), heartbeat_at=now() WHERE id=? AND status='QUEUED'", id) == 1) run(table, id);
        return true;
    }

    private void run(String table, String id) {
        boolean optimize = table.equals("optimization_job");
        long[] lastLook = {0};
        boolean[] cancelled = {false};
        try {
            Map<String, Object> r = jdbc.queryForMap("SELECT user_id, strategy_version_id, settings_json::text AS settings, date_from, date_to, array_to_json(symbols)::text AS symbols, "
                + (optimize ? "param_grid_json::text AS grid, split_json::text AS split, results_json::text AS results" : "warnings_json::text AS warnings") + " FROM " + table + " WHERE id=?", id);
            Version v = strategies.version(((Number) r.get("user_id")).longValue(), (String) r.get("strategy_version_id"));
            JsonNode settings = json.read((String) r.get("settings"));
            LocalDate from = ((java.sql.Date) r.get("date_from")).toLocalDate(), to = ((java.sql.Date) r.get("date_to")).toLocalDate();
            List<String> symbols = new ArrayList<>();
            json.read((String) r.get("symbols")).forEach(x -> symbols.add(x.asText()));
            boolean adjusted = settings.path("adjusted").asBoolean(true);
            String tf = settings.path("timeframe").asText();
            int lookback = strategies.check(v.definition(), null, null, null).path("lookbackBars").asInt();
            Map<String, Series> prices = market.load(symbols, SbMarketData.warmUp(from, tf, lookback), to, adjusted);

            Map<String, Object> ask = new LinkedHashMap<>();
            ask.put("op", optimize ? "optimize" : "backtest");
            ask.put("definition", v.definition());
            ask.put("settings", settings);
            ask.put("versionNo", v.no());
            ask.put("from", from.toString());
            ask.put("to", to.toString());
            ask.put("sessions", market.engineCalendar());
            if (optimize) {
                ObjectNode config = (ObjectNode) json.read((String) r.get("split"));
                config.set("ranges", json.read((String) r.get("grid")));
                ask.put("config", config);
            }
            JsonNode out = engine.job(ask, w -> SbMarketData.write(w, prices),
                p -> jdbc.update("UPDATE " + table + " SET progress=?, heartbeat_at=now() WHERE id=? AND status='RUNNING'", Math.min(99, Math.max(1, p)), id),
                () -> {
                    if (stopping) return true;
                    if (System.currentTimeMillis() - lastLook[0] < 1000) return cancelled[0];
                    lastLook[0] = System.currentTimeMillis();
                    // Gone from the table, with its owner or its strategy, counts as cancelled too.
                    return cancelled[0] = jdbc.queryForList("SELECT cancel_requested FROM " + table + " WHERE id=?", Boolean.class, id).stream().findFirst().orElse(true);
                });
            // Named by the candles as they were read now; they may have been corrected since it was queued.
            String snapshot = SbMarketData.snapshot(tf, from, to, adjusted, prices);
            if (optimize) saveOptimization(id, json.read((String) r.get("results")), out, snapshot);
            else saveBacktest(id, v.strategyId(), json.read((String) r.get("warnings")), out, snapshot);
        } catch (SbEngine.Cancelled e) {
            if (!stopping) finish(table, id, "CANCELLED", "Cancelled by you.");       // at a stop it stays RUNNING and is picked up after the restart
        } catch (SbException e) {
            finish(table, id, "FAILED", e.getMessage());
        } catch (Exception e) {
            if (stopping) return;
            log.error("[StrategyBuilder] {} {} failed", table, id, e);
            finish(table, id, "FAILED", "The calculation failed unexpectedly. The details are in the server log.");
        }
    }

    private void finish(String table, String id, String status, String why) {
        jdbc.update("UPDATE " + table + " SET status=?, error=?, finished_at=now() WHERE id=? AND status='RUNNING'", status, why, id);
    }

    private void saveBacktest(String id, String strategyId, JsonNode before, JsonNode out, String snapshot) {
        ArrayNode warnings = json.array();
        before.forEach(warnings::add);
        out.get("warnings").forEach(warnings::add);
        tx.executeWithoutResult(t -> {
            int n = jdbc.update("UPDATE backtest_run SET status='COMPLETED', progress=100, finished_at=now(), heartbeat_at=now(), error=NULL, metrics_json=?::json, equity_json=?::json, warnings_json=?::json, "
                + "log_json=?::json, data_snapshot_id=?, engine_version=? WHERE id=? AND status='RUNNING'", out.get("metrics").toString(), out.get("equity").toString(), warnings.toString(),
                out.get("log").toString(), snapshot, engine.version(), id);
            if (n == 0) return;
            json.saveTrades("backtest_trade", "run_id", id, out.get("trades"));
            jdbc.update("UPDATE strategy SET status='BACKTESTED', updated_at=now() WHERE id=? AND status IN ('DRAFT','SAVED')", strategyId);
        });
    }

    private void saveOptimization(String id, JsonNode stored, JsonNode out, String snapshot) {
        ObjectNode x = stored.isObject() ? stored.deepCopy() : json.object();
        x.set("result", out);
        jdbc.update("UPDATE optimization_job SET status='COMPLETED', progress=100, finished_at=now(), heartbeat_at=now(), error=NULL, results_json=?::json, data_snapshot_id=?, engine_version=? "
            + "WHERE id=? AND status='RUNNING'", x.toString(), snapshot, engine.version(), id);
    }
}
