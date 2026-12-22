package com.traderakshak.service.fnosbt;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.traderakshak.service.AppConfigService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/**
 * Runs a Short Selling Strategy Backtest as a background job on the server.
 *
 * <p>The calculation is the owner's prototype engine, unchanged: {@code assets/fno-short-backtest/engine.js}
 * is the same file the screen loads, run here by Node through {@code fno-short-backtest/runner.js}. Java
 * only feeds it the stored candles and stores what it returns, so the server cannot compute anything the
 * prototype would not.
 *
 * <p>Progress is written to the run row as the engine reports it. Stop drops a flag file the engine checks
 * between steps; it then returns the strategies it finished, which are kept and marked STOPPED. A run whose
 * engine does not answer the stop within 30 seconds is ended.
 */
@Service
@RequiredArgsConstructor
public class FnoSbtJobs {

    private static final Logger log = LoggerFactory.getLogger(FnoSbtJobs.class);
    /** Runs kept per login, with their trades. The prototype kept the 12 most recent. */
    public static final int KEEP_RUNS = 12;

    private final JdbcTemplate jdbc;
    private final FnoSbtData data;
    private final AppConfigService settings;
    private final ObjectMapper mapper = new ObjectMapper();

    private final ExecutorService pool = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "fno-short-backtest");
        t.setDaemon(true);
        return t;
    });
    private final Map<Long, Path> stopFiles = new ConcurrentHashMap<>();
    private volatile Path dir;

    // ─────────────────────────────────────────────────────────────── starting

    /**
     * Starts a run. {@code stocks} is the screen's chosen list, each {@code {s, n, lot, from, to}}; the lot
     * is the one shown on screen, which the reader may have edited.
     */
    public long start(long owner, Long configId, String name, JsonNode cfg, JsonNode stocks) {
        if (cfg == null || !cfg.isObject()) throw new IllegalArgumentException("The settings are missing.");
        if (stocks == null || !stocks.isArray() || stocks.isEmpty())
            throw new IllegalArgumentException("Select at least one stock that has data.");
        Long cid = configId;
        if (cid != null && jdbc.queryForObject("SELECT count(*) FROM fno_sbt_config WHERE id=? AND owner_user_id=?",
                Integer.class, cid, owner) == 0) cid = null;
        Long running = jdbc.query("SELECT id FROM fno_sbt_run WHERE owner_user_id=? AND status='RUNNING' LIMIT 1",
            rs -> rs.next() ? rs.getLong(1) : null, owner);
        if (running != null) throw new IllegalStateException("A backtest is already running. Stop it or wait for it to finish.");

        long id = jdbc.queryForObject(
            "INSERT INTO fno_sbt_run(owner_user_id, config_id, name, cfg_json, n_stocks, progress_text) "
          + "VALUES (?,?,?,?,?, 'Waiting to start') RETURNING id",
            Long.class, owner, cid, name == null || name.isBlank() ? "Untitled" : name, cfg.toString(), stocks.size());
        pool.submit(() -> {
            try { execute(id, cfg, stocks); }
            catch (Throwable e) {
                log.error("Short selling backtest {} failed", id, e);
                finish(id, "FAILED", e.getMessage() == null ? "The backtest stopped unexpectedly." : e.getMessage());
            } finally {
                Path f = stopFiles.remove(id);
                if (f != null) try { Files.deleteIfExists(f); } catch (IOException ignored) { }
                prune(owner);
            }
        });
        return id;
    }

    /** Asks a running job to stop. */
    public boolean stop(long owner, long id) {
        int n = jdbc.update("UPDATE fno_sbt_run SET stop_requested=TRUE, progress_text='Stopping' "
            + "WHERE id=? AND owner_user_id=? AND status='RUNNING'", id, owner);
        Path f = stopFiles.get(id);
        if (n > 0 && f != null) try { Files.writeString(f, "stop"); } catch (IOException e) { log.warn("Stop flag not written", e); }
        return n > 0;
    }

    // ─────────────────────────────────────────────────────────────── the job

    void execute(long id, JsonNode cfg, JsonNode stocks) throws Exception {
        Set<Integer> tfs = new TreeSet<>();
        for (JsonNode t : cfg.path("tfs")) tfs.add(t.asInt());
        String to = cfg.path("to").asText("");
        List<String> symbols = new ArrayList<>();
        for (JsonNode s : stocks) symbols.add(s.path("s").asText());
        progress(id, 0, "Loading candles");
        // The two stored intervals the chosen timeframes need: hourly for intraday timeframes, daily for Daily.
        Map<String, List<Object[]>> daily = tfs.contains(1440) ? data.candles(symbols, 1440, to) : Map.of();
        Map<String, List<Object[]>> hourly = tfs.stream().anyMatch(t -> t < 1440) ? data.candles(symbols, 60, to) : Map.of();

        Path stopFile = dir().resolve("stop-" + id + ".flag");
        Files.deleteIfExists(stopFile);
        stopFiles.put(id, stopFile);
        if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT stop_requested FROM fno_sbt_run WHERE id=?", Boolean.class, id)))
            Files.writeString(stopFile, "stop");

        ObjectNode req = mapper.createObjectNode();
        req.set("cfg", cfg);
        req.put("stopFile", stopFile.toString());
        ArrayNode st = req.putArray("stocks");
        for (JsonNode s : stocks) {
            ObjectNode o = st.addObject();
            String sym = s.path("s").asText();
            o.put("s", sym);
            o.put("n", s.path("n").asText(sym));
            if (s.path("lot").isNumber()) o.put("lot", s.path("lot").asDouble());
            o.put("from", s.path("from").asText(""));
            o.put("to", s.path("to").asText(""));
            ObjectNode series = o.putObject("series");
            if (daily.containsKey(sym)) series.set("1440", mapper.valueToTree(daily.get(sym)));
            if (hourly.containsKey(sym)) series.set("60", mapper.valueToTree(hourly.get(sym)));
        }

        Process p = startNode();
        StringBuffer errors = new StringBuffer();
        Thread err = daemon(() -> {
            try (BufferedReader r = p.errorReader(StandardCharsets.UTF_8)) {
                for (String l; (l = r.readLine()) != null; ) if (errors.length() < 4000) errors.append(l).append('\n');
            } catch (IOException ignored) { }
        });
        Thread watch = daemon(() -> {
            long stopAt = 0;
            while (p.isAlive()) {
                try { Thread.sleep(1000); } catch (InterruptedException e) { return; }
                if (Files.exists(stopFile)) {
                    if (stopAt == 0) stopAt = System.currentTimeMillis();
                    else if (System.currentTimeMillis() - stopAt > 30_000) { p.destroyForcibly(); return; }
                }
            }
        });
        try (Writer w = p.outputWriter(StandardCharsets.UTF_8)) {
            mapper.writeValue(w, req);
        } catch (IOException e) {
            log.debug("Backtest engine stopped reading: {}", e.getMessage());
        }
        req.removeAll();

        String failure = null;
        boolean done = false, stopped = false;
        int combos = 0;
        try (BufferedReader in = p.inputReader(StandardCharsets.UTF_8)) {
            for (String line; (line = in.readLine()) != null; ) {
                JsonNode x = mapper.readTree(line);
                if (x.has("progress")) progress(id, x.get("progress").asDouble(), x.path("text").asText(""));
                else if (x.has("meta")) {
                    stopped = x.get("meta").path("stopped").asBoolean(false);
                    jdbc.update("UPDATE fno_sbt_run SET result_json=?, n_stocks=? WHERE id=?",
                        x.get("meta").toString(), x.get("meta").path("nStocks").asInt(0), id);
                    progress(id, 1, "Saving results");
                } else if (x.has("combo")) { storeCombo(id, x.get("combo")); combos++; }
                else if (x.has("done")) done = true;
                else if (x.has("error")) failure = x.get("error").asText();
            }
        }
        p.waitFor(10, TimeUnit.SECONDS);
        err.join(1000);
        watch.interrupt();
        if (done) {
            boolean asked = Files.exists(stopFile);
            if (stopped || asked) finish(id, "STOPPED", combos == 0 ? "Stopped before any strategy finished." : "You stopped this run early, so only the finished strategies are kept.");
            else finish(id, "DONE", null);
        } else if (Files.exists(stopFile)) {
            finish(id, "STOPPED", "Stopped before any strategy finished.");
        } else {
            if (errors.indexOf("heap out of memory") >= 0)
                failure = "The backtest needed more memory than it may use. Try fewer stocks, timeframes or combinations.";
            if (errors.length() > 0) log.warn("Short selling backtest {} engine output: {}", id, errors);
            finish(id, "FAILED", failure == null ? "The backtest stopped unexpectedly." : failure);
        }
    }

    /** One combination and all its trades, in one transaction-free batch. */
    void storeCombo(long runId, JsonNode c) {
        JsonNode all = c.path("all");
        Long rid = jdbc.queryForObject(
            "INSERT INTO fno_sbt_result(run_id, combo_key, timeframe_min, entry_json, exit_json, score, robust, few, "
          + "signals, skip_json, all_json, is_json, oos_json, trades, net_profit) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) RETURNING id",
            Long.class, runId, c.path("key").asText(), c.path("tf").asInt(), c.path("e").toString(), c.path("x").toString(),
            c.path("score").isNumber() ? c.get("score").asDouble() : null, c.path("robust").asBoolean(false),
            c.path("few").asBoolean(false), c.path("sigs").asInt(0), c.path("skip").toString(), all.toString(),
            c.path("is").toString(), c.path("oos").toString(), all.path("n").asInt(0),
            all.path("net").isNumber() ? all.get("net").asDouble() : 0.0);
        List<Object[]> batch = new ArrayList<>();
        for (JsonNode t : c.path("trades")) {
            batch.add(new Object[]{rid, t.get(0).asText(), t.get(1).asText(), t.get(2).asText(), t.get(3).asText(),
                t.get(4).asText(), num(t.get(5)), num(t.get(6)), num(t.get(7)), t.get(8).asText(), t.get(9).asText(),
                t.get(10).asText(), num(t.get(11)), num(t.get(12)), num(t.get(13)), t.get(14).asText(), t.get(15).asText(),
                t.get(16).asInt(), num(t.get(17)), num(t.get(18)), num(t.get(19)), t.get(20).asText(),
                t.get(21).asLong(), t.get(22).asLong()});
            if (batch.size() == 2000) { insertTrades(batch); batch.clear(); }
        }
        if (!batch.isEmpty()) insertTrades(batch);
    }

    private void insertTrades(List<Object[]> rows) {
        jdbc.batchUpdate("INSERT INTO fno_sbt_trade(result_id, symbol, stock_name, trading_date, entry_date, entry_time, "
          + "entry_price, entry_k, entry_d, entry_condition, exit_date, exit_time, exit_price, exit_k, exit_d, exit_condition, "
          + "holding, quantity, gross_pnl, charges, net_pnl, status, entry_ts, exit_ts) "
          + "VALUES (?,?,?,?::date,?::date,?,?,?,?,?,?::date,?,?,?,?,?,?,?,?,?,?,?,?,?)", rows);
    }

    private static Double num(JsonNode n) { return n == null || !n.isNumber() ? null : n.asDouble(); }

    private void progress(long id, double p, String text) {
        jdbc.update("UPDATE fno_sbt_run SET progress=?, progress_text=? WHERE id=? AND status='RUNNING'",
            Math.max(0, Math.min(1, p)), text, id);
    }

    private void finish(long id, String status, String message) {
        jdbc.update("UPDATE fno_sbt_run SET status=?, message=?, progress=CASE WHEN ?='DONE' THEN 1 ELSE progress END, "
            + "finished_at=NOW() WHERE id=? AND status='RUNNING'", status, message, status, id);
    }

    /** Keeps the newest {@link #KEEP_RUNS} finished runs of this login; older ones go with their trades. */
    void prune(long owner) {
        try {
            jdbc.update("DELETE FROM fno_sbt_run WHERE id IN (SELECT id FROM fno_sbt_run WHERE owner_user_id=? "
                + "AND status<>'RUNNING' ORDER BY started_at DESC OFFSET ?)", owner, KEEP_RUNS);
        } catch (RuntimeException e) {
            log.warn("Could not remove old backtests", e);
        }
    }

    /** A job in flight when the server stopped simply ended; say so instead of showing it running for ever. */
    @EventListener(ApplicationReadyEvent.class)
    public void failRunsLeftByARestart() {
        try {
            jdbc.update("UPDATE fno_sbt_run SET status='FAILED', finished_at=NOW(), message='The server restarted "
                + "while this backtest was running. Run it again.' WHERE status='RUNNING'");
        } catch (RuntimeException e) {
            log.debug("Short selling backtest: could not check for interrupted runs ({})", e.toString());
        }
    }

    // ─────────────────────────────────────────────────────────────── Node

    private synchronized Path dir() throws IOException {
        if (dir != null && Files.isDirectory(dir)) return dir;
        Path d = Files.createTempDirectory("traderakshak-fno-sbt-");
        d.toFile().deleteOnExit();
        copy("static/assets/fno-short-backtest/engine.js", d.resolve("engine.js"));
        copy("fno-short-backtest/runner.js", d.resolve("runner.js"));
        return dir = d;
    }

    /** The engine is the screen's own file. In a jar it sits under static/; in a source checkout under frontend/. */
    private static void copy(String resource, Path target) throws IOException {
        ClassPathResource r = new ClassPathResource(resource);
        if (r.exists()) {
            try (InputStream in = r.getInputStream()) { Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING); }
            return;
        }
        for (String base : List.of("../frontend/src/assets/", "frontend/src/assets/")) {
            Path f = Path.of(base + resource.substring(resource.indexOf("fno-short-backtest/")));
            if (resource.startsWith("static/") && Files.exists(f)) { Files.copy(f, target, StandardCopyOption.REPLACE_EXISTING); return; }
        }
        throw new FileNotFoundException("The backtest engine is missing from this build: " + resource);
    }

    private Process startNode() throws IOException {
        String node = settings.getString("sb.engine.node_path", "node");
        Path d = dir();
        ProcessBuilder b = new ProcessBuilder(List.of(node == null || node.isBlank() ? "node" : node.trim(),
            "--max-old-space-size=" + Math.max(256, settings.getInt("fnosbt.engine.memory_mb", 768)),
            d.resolve("runner.js").toString(), d.resolve("engine.js").toString()));
        Map<String, String> env = b.environment();
        env.keySet().removeIf(k -> !List.of("PATH", "SYSTEMROOT", "TEMP", "TMP", "HOME", "LANG").contains(k.toUpperCase()));
        try {
            return b.start();
        } catch (IOException e) {
            throw new IllegalStateException("The backtest engine is not available on this server: Node.js was not found.");
        }
    }

    private static Thread daemon(Runnable r) {
        Thread t = new Thread(r, "fno-short-backtest-io");
        t.setDaemon(true);
        t.start();
        return t;
    }
}
