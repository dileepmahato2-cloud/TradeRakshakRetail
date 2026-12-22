package com.traderakshak.service.mhc;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * The evening recalculation after data arrives: register new indices, support and resistance, Sector
 * Strength, the Health Score, then close due Stock Picks. Each step runs on its own, so one failing does
 * not stop the others; every run is a row of mh_job_runs.
 */
@Slf4j
@Service
public class MarketHealthPipeline {

    private final JdbcTemplate jdbc;
    private final IndexRegistryService registry;
    private final LevelsService levels;
    private final SectorService sectors;
    private final HealthScoreService health;
    private final StockPicksService picks;

    public MarketHealthPipeline(JdbcTemplate jdbc, IndexRegistryService registry, LevelsService levels, SectorService sectors,
                                HealthScoreService health, StockPicksService picks) {
        this.jdbc = jdbc; this.registry = registry; this.levels = levels; this.sectors = sectors; this.health = health; this.picks = picks;
    }

    /** @param reason shown on the run row; runs started by the daily job mark today's ranking LIVE. */
    public synchronized Map<String, Object> runAll(String reason) {
        String id = "CALC-" + DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(java.time.LocalDateTime.now(ZoneId.of("Asia/Kolkata")));
        jdbc.update("INSERT INTO mh_job_runs(run_id,job,scope,trade_date,state) VALUES (?,?,?,?,?)", id, "RECALCULATE", reason, LocalDate.now(ZoneId.of("Asia/Kolkata")), "COMPUTING");
        Map<String, Object> out = new LinkedHashMap<>();
        List<String> failed = new ArrayList<>();
        step(out, failed, "indices_added", registry::sync);
        boolean live = reason != null && reason.startsWith("daily");
        step(out, failed, "levels", () -> levels.runAll(!live));
        step(out, failed, "sectors", () -> sectors.run(false, live));
        step(out, failed, "health", () -> health.run(id));
        step(out, failed, "picks_closed", picks::updateOpen);
        String detail;
        try { detail = new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules().writeValueAsString(out); } catch (Exception e) { detail = "{}"; }
        jdbc.update("UPDATE mh_job_runs SET state=?, error=?, detail=CAST(? AS jsonb), finished_at=now() WHERE run_id=?",
            failed.isEmpty() ? "DONE" : "DONE_WITH_FAILURES", failed.isEmpty() ? null : String.join("\n", failed), detail, id);
        out.put("run_id", id);
        return out;
    }

    private void step(Map<String, Object> out, List<String> failed, String name, java.util.concurrent.Callable<?> c) {
        try { out.put(name, c.call()); }
        catch (Exception e) {
            log.warn("Market health step {} failed: {}", name, e.getMessage(), e);
            failed.add(name + ": " + e.getMessage());
            out.put(name, Map.of("status", "FAILED", "message", String.valueOf(e.getMessage())));
        }
    }
}
