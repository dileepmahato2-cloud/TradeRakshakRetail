package com.traderakshak.service.strategybuilder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.traderakshak.service.AppConfigService;
import com.traderakshak.service.strategybuilder.SbMarketData.Coverage;
import com.traderakshak.service.strategybuilder.SbStrategies.Version;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

/** Backtests and optimisations: asking for one, looking at it, stopping it. {@link SbWorker} does the work. */
@Service @RequiredArgsConstructor
public class SbRuns {

    /** Something is waiting in the queue, or someone cancelled. */
    public record QueueChanged() {}

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final SbJson json;
    private final SbStrategies strategies;
    private final SbMarketData market;
    private final SbEngine engine;
    private final AppConfigService settings;
    private final ApplicationEventPublisher events;
    private final com.traderakshak.service.DataLagService lag;

    int limit(String name, int standard) { return Math.max(1, settings.getInt("sb.limit." + name, standard)); }

    // ── Page configuration and the checks before a run ───────────────────────

    public ObjectNode config() {
        ObjectNode out = json.object();
        out.putObject("limits").put("concurrentBacktests", limit("concurrent_backtests", 2)).put("storedRuns", limit("stored_runs", 25))
            .put("optimizationCombos", limit("optimization_combinations", 200)).put("storedOptimizations", limit("stored_optimizations", 10))
            .put("activePaperSessions", limit("active_paper_sessions", 3));
        TreeSet<LocalDate> s = market.sessions();
        out.putObject("data").put("start", s.isEmpty() ? null : s.first().toString()).put("end", s.isEmpty() ? null : s.last().toString()).put("source", "NSE daily candles");
        out.set("universes", json.tree(market.universes()));
        return out.put("engineVersion", engine.version());
    }

    private record Checked(ObjectNode settings, JsonNode settingsMessages, JsonNode engineAnswer, Coverage coverage) {}

    private Checked checkRun(JsonNode definition, JsonNode wanted, JsonNode config, boolean mustBeValid) {
        if (wanted == null || !wanted.isObject()) throw new SbException(400, "The backtest settings could not be read.");
        ObjectNode s = wanted.deepCopy();
        s.set("timeframe", definition.path("setup").path("timeframe"));
        JsonNode answer = strategies.check(definition, null, s, config);
        if (mustBeValid) {
            refuseErrors(answer.get("messages"), "The strategy has validation errors.");
            refuseErrors(answer.get("settingsMessages"), "Fix the backtest settings first.");
        }
        TreeSet<LocalDate> days = market.sessions();
        // Every test window ends at the reader's data cut-off (DataLagService: 30 days for institute logins).
        LocalDate cut = cutOff();
        LocalDate end = days.isEmpty() ? market.lastSettled() : days.floor(cut) != null ? days.floor(cut) : cut;
        if (end.isAfter(cut)) end = cut;
        LocalDate[] range = SbMarketData.range(s.path("range").asText(), s.path("from").asText(), s.path("to").asText(), end);
        checkWindow(s.path("timeframe").asText(), range[0], range[1], cut);
        List<String> picked = new ArrayList<>();
        definition.path("setup").path("symbols").forEach(x -> picked.add(x.asText()));
        if (picked.size() > 500) throw new SbException(422, "Pick at most 500 stocks.");
        Coverage c = market.coverage(definition.path("setup").path("universe").asText(), picked, s.path("timeframe").asText(), range[0], range[1],
            s.path("adjusted").asBoolean(true), answer.path("lookbackBars").asInt());
        return new Checked(s, answer.get("settingsMessages"), answer, c);
    }

    /** Longest test window by bar size: 3 years daily/weekly, 1 year hourly, 6 months below one hour. */
    static int windowMonths(String timeframe) {
        return switch (timeframe == null ? "" : timeframe) {
            case "1m", "3m", "5m", "15m", "30m" -> 6;
            case "1h", "2h", "4h" -> 12;
            default -> 36;
        };
    }

    static void checkWindow(String timeframe, LocalDate from, LocalDate to, LocalDate cut) {
        if (to.isAfter(cut)) throw new SbException(422, "Your prices end on " + cut + " (the data delay set for your login). Choose an end date on or before it.");
        int months = windowMonths(timeframe);
        if (from.isBefore(to.minusMonths(months)))
            throw new SbException(422, "A test on this bar size may cover at most " + (months >= 12 ? months / 12 + (months == 12 ? " year" : " years") : months + " months") + ". Choose a shorter range.");
    }

    private LocalDate cutOff() {
        var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getPrincipal() instanceof com.traderakshak.entity.User u ? lag.cutoffFor(u).cutOff()
            : lag.cutoff(com.traderakshak.service.DataLagService.Scope.PLATFORM).cutOff();
    }

    private void refuseErrors(JsonNode messages, String text) {
        for (JsonNode m : messages) if ("error".equals(m.path("level").asText())) throw new SbException(422, text, messages);
    }

    public Map<String, Object> coverage(JsonNode body) {
        JsonNode def = body.get("definition");
        // Checked first: a timeframe without prices gets that answer rather than an empty table.
        Checked c = checkRun(def, body.get("settings"), null, false);
        List<Object> messages = new ArrayList<>();
        c.engineAnswer().get("messages").forEach(m -> { if ("V27".equals(m.path("code").asText())) messages.add(m); });
        if (!messages.isEmpty()) {
            messages.addAll(c.coverage().messages());
            c.coverage().report().put("messages", messages);
            c.coverage().report().put("runnable", false);
        }
        return c.coverage().report();
    }

    private ArrayNode warnings(Checked c) {
        ArrayNode w = json.array();
        c.settingsMessages().forEach(w::add);
        c.coverage().warnings().forEach(m -> w.add(json.tree(m)));
        return w;
    }

    // ── Backtests ────────────────────────────────────────────────────────────

    public ObjectNode startBacktest(long user, JsonNode body) {
        Version v = strategies.runnable(user, body.path("strategyId").asText());
        int most = limit("concurrent_backtests", 2);
        refuseBusy(user, most);
        Checked c = checkRun(v.definition(), body.get("settings"), null, true);
        if (!c.coverage().runnable()) throw new SbException(422, c.coverage().firstError(), json.tree(c.coverage().messages()));
        String id = SbJson.id('R');
        tx.executeWithoutResult(t -> {
            userLock(user);
            refuseBusy(user, most);
            prune("backtest_run", user, limit("stored_runs", 25) - 1, "AND NOT EXISTS (SELECT 1 FROM paper_session p WHERE p.backtest_run_id=x.id AND p.status<>'STOPPED')");
            jdbc.update("INSERT INTO backtest_run(id,user_id,strategy_version_id,settings_json,date_from,date_to,timeframe,symbols,data_source,data_snapshot_id,warnings_json) "
                + "VALUES (?,?,?,?::json,?,?,?,ARRAY(SELECT json_array_elements_text(?::json)),?,?,?::json)", id, user, v.id(), c.settings().toString(),
                Date.valueOf(c.coverage().from()), Date.valueOf(c.coverage().to()), c.settings().get("timeframe").asText(), json.tree(c.coverage().included()).toString(),
                c.coverage().report().get("dataSource"), c.coverage().snapshotId(), warnings(c).toString());
        });
        events.publishEvent(new QueueChanged());
        return run(user, id);
    }

    private void refuseBusy(long user, int most) {
        int open = jdbc.queryForObject("SELECT COUNT(*) FROM backtest_run WHERE user_id=? AND status IN ('QUEUED','RUNNING')", Integer.class, user);
        if (open >= most) throw new SbException(429, "You can have " + most + (most == 1 ? " backtest" : " backtests") + " queued or running at a time. Wait for one to finish.");
    }

    /** Held to the end of the transaction, so two clicks at once are counted one after the other. */
    private void userLock(long user) { jdbc.query("SELECT pg_advisory_xact_lock(89, ?)", r -> {}, (int) user); }

    private void prune(String table, long user, int keep, String unless) {
        jdbc.update("DELETE FROM " + table + " WHERE id IN (SELECT x.id FROM " + table + " x WHERE x.user_id=? AND x.status NOT IN ('QUEUED','RUNNING') " + unless
            + " ORDER BY x.created_at DESC OFFSET GREATEST(0, ? - (SELECT COUNT(*) FROM " + table + " o WHERE o.user_id=? AND o.status IN ('QUEUED','RUNNING'))))", user, keep, user);
    }

    private static final String RUN = "SELECT r.id, v.strategy_id, s.name, r.strategy_version_id, v.version_no, r.settings_json::text AS settings, r.data_snapshot_id, r.data_source, r.date_from, r.date_to, "
        + "r.status, r.progress, r.created_at, r.started_at, r.finished_at, r.metrics_json::text AS metrics, r.warnings_json::text AS warnings, r.error, array_to_json(r.symbols)::text AS symbols, "
        + "r.equity_json::text AS equity, r.log_json::text AS log, r.timeframe FROM backtest_run r JOIN strategy_version v ON v.id=r.strategy_version_id JOIN strategy s ON s.id=v.strategy_id "
        + "WHERE s.deleted_at IS NULL AND r.user_id=? ";

    private ObjectNode run(ResultSet r, boolean whole) throws SQLException {
        ObjectNode o = json.object().put("id", r.getString("id")).put("strategyId", r.getString("strategy_id")).put("strategyName", r.getString("name"))
            .put("versionId", r.getString("strategy_version_id")).put("versionNo", r.getInt("version_no"));
        o.set("settings", json.read(r.getString("settings")));
        o.put("snapshotId", r.getString("data_snapshot_id")).put("dataSource", r.getString("data_source")).put("from", r.getDate("date_from").toString()).put("to", r.getDate("date_to").toString())
            .put("status", r.getString("status")).put("progress", r.getInt("progress")).put("createdAt", SbJson.iso(r.getTimestamp("created_at")))
            .put("startedAt", SbJson.iso(r.getTimestamp("started_at"))).put("finishedAt", SbJson.iso(r.getTimestamp("finished_at")));
        o.set("metrics", json.read(r.getString("metrics")));
        o.set("warnings", r.getString("warnings") == null ? json.array() : json.read(r.getString("warnings")));
        o.put("error", r.getString("error")).set("symbolsTested", json.read(r.getString("symbols")));
        if (whole) {
            o.set("equity", r.getString("equity") == null ? json.array() : json.read(r.getString("equity")));
            o.set("log", r.getString("log") == null ? json.array() : json.read(r.getString("log")));
        }
        return o;
    }

    public List<ObjectNode> runs(long user, String strategyId) {
        return strategyId == null || strategyId.isBlank() ? jdbc.query(RUN + "ORDER BY r.created_at DESC", (r, i) -> run(r, false), user)
            : jdbc.query(RUN + "AND s.id=? ORDER BY r.created_at DESC", (r, i) -> run(r, false), user, strategyId);
    }

    public ObjectNode run(long user, String id) {
        ObjectNode o = jdbc.query(RUN + "AND r.id=?", (r, i) -> run(r, true), user, id).stream().findFirst()
            .orElseThrow(() -> new SbException(404, "Backtest run not found. Only the newest " + limit("stored_runs", 25) + " are kept."));
        o.set("trades", json.tree(json.trades("backtest_trade", "run_id=? ORDER BY trade_no", o.get("versionNo").asInt(), o.get("settings").path("timeframe").asText(), id)));
        return o;
    }

    /** The ledger by page and filter (specification, section 6.5). */
    public ObjectNode trades(long user, String id, Map<String, String> q) {
        ObjectNode r = jdbc.query(RUN + "AND r.id=?", (x, i) -> run(x, false), user, id).stream().findFirst().orElseThrow(() -> new SbException(404, "Backtest run not found."));
        StringBuilder where = new StringBuilder("run_id=?");
        List<Object> args = new ArrayList<>(List.of(id));
        if (has(q, "symbol")) { where.append(" AND symbol=?"); args.add(q.get("symbol").toUpperCase()); }
        if (has(q, "direction")) { where.append(" AND direction=?"); args.add(q.get("direction").toUpperCase()); }
        if (has(q, "reason")) { where.append(" AND exit_reason=?"); args.add(q.get("reason").toUpperCase()); }
        if (has(q, "result")) where.append("win".equals(q.get("result")) ? " AND net_pnl>0" : " AND net_pnl<=0");
        if (has(q, "from")) { where.append(" AND entry_ts>=?"); args.add(day(q.get("from")).atStartOfDay()); }
        if (has(q, "to")) { where.append(" AND entry_ts<?"); args.add(day(q.get("to")).plusDays(1).atStartOfDay()); }
        int total = jdbc.queryForObject("SELECT COUNT(*) FROM backtest_trade WHERE " + where, Integer.class, args.toArray());
        int size = number(q, "size", 50, 1, 5000), page = number(q, "page", 0, 0, 1_000_000);
        if ("csv".equals(q.get("format"))) { size = 1_000_000; page = 0; }
        args.add(size);
        args.add((long) page * size);
        ObjectNode out = json.object().put("total", total).put("page", page).put("size", size);
        out.set("trades", json.tree(json.trades("backtest_trade", where + " ORDER BY entry_ts, trade_no LIMIT ? OFFSET ?", r.get("versionNo").asInt(), r.get("settings").path("timeframe").asText(), args.toArray())));
        return out;
    }

    private static boolean has(Map<String, String> q, String k) { return q.get(k) != null && !q.get(k).isBlank(); }
    private static LocalDate day(String s) { try { return LocalDate.parse(s); } catch (Exception e) { throw new SbException(400, "Dates are written as 2026-12-31."); } }
    private static int number(Map<String, String> q, String k, int standard, int min, int max) {
        if (!has(q, k)) return standard;
        try { return Math.min(max, Math.max(min, Integer.parseInt(q.get(k)))); } catch (NumberFormatException e) { throw new SbException(400, k + " must be a number."); }
    }

    public String csv(JsonNode trades) {
        List<String> keys = List.of("id", "symbol", "direction", "versionNo", "signalTs", "entryTs", "entryPrice", "exitTs", "exitPrice", "qty", "initialSl", "initialTarget", "exitReason",
            "holdingBars", "holdingDays", "grossPnl", "charges", "slippageCost", "netPnl", "returnPct", "entryValues", "exitValues", "timeframe", "ambiguous");
        StringBuilder out = new StringBuilder(String.join(",", keys)).append("\r\n");
        for (JsonNode t : trades) {
            for (int i = 0; i < keys.size(); i++) {
                JsonNode v = t.get(keys.get(i));
                String x = v == null || v.isNull() ? "" : keys.get(i).endsWith("Ts") ? SbJson.clock(v.asLong()).toLocalDate().toString() : v.isObject() ? v.toString() : v.asText();
                // A cell starting with these is a formula to a spreadsheet. Numbers may be negative.
                if (!x.isEmpty() && "=+@-".indexOf(x.charAt(0)) >= 0 && !v.isNumber()) x = "'" + x;
                out.append(i > 0 ? "," : "").append(x.matches("[^\",\r\n]*") ? x : "\"" + x.replace("\"", "\"\"") + "\"");
            }
            out.append("\r\n");
        }
        return out.toString();
    }

    public void cancel(String table, long user, String id) {
        // A queued job ends here; a running one is stopped by the worker within a second.
        int n = jdbc.update("UPDATE " + table + " SET cancel_requested=TRUE, error=CASE WHEN status='QUEUED' THEN 'Cancelled by you.' ELSE error END, "
            + "finished_at=CASE WHEN status='QUEUED' THEN now() ELSE finished_at END, status=CASE WHEN status='QUEUED' THEN 'CANCELLED' ELSE status END "
            + "WHERE id=? AND user_id=? AND status IN ('QUEUED','RUNNING')", id, user);
        if (n == 0 && jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE id=? AND user_id=?", Integer.class, id, user) == 0) throw new SbException(404, "Not found.");
    }

    public void remove(String table, long user, String id) {
        if (jdbc.update("DELETE FROM " + table + " WHERE id=? AND user_id=? AND status NOT IN ('QUEUED','RUNNING')", id, user) > 0) return;
        if (jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE id=? AND user_id=?", Integer.class, id, user) == 0) throw new SbException(404, "Not found.");
        throw new SbException(409, "Cancel it before deleting it.");
    }

    // ── Optimisation ─────────────────────────────────────────────────────────

    public ObjectNode tunables(long user, String strategyId) {
        Version v = strategies.runnable(user, strategyId);
        ObjectNode out = json.object();
        out.set("strategy", strategies.get(user, strategyId));
        out.put("versionNo", v.no()).set("tunables", strategies.check(v.definition(), null, null, null).get("tunables"));
        return out;
    }

    public ObjectNode startOptimization(long user, JsonNode body) {
        Version v = strategies.runnable(user, body.path("strategyId").asText());
        JsonNode config = body.get("config");
        if (config == null || !config.path("ranges").isArray()) throw new SbException(400, "The parameter ranges could not be read.");
        refuseOptimizing(user);
        Checked c = checkRun(v.definition(), body.get("settings"), config, true);
        JsonNode errors = c.engineAnswer().get("configErrors");
        if (errors.size() > 0) throw new SbException(422, errors.get(0).asText());
        int combinations = c.engineAnswer().get("combinations").asInt(), most = limit("optimization_combinations", 200);
        if (combinations > most) throw new SbException(422, combinations + " combinations are more than the " + most + " allowed. Use fewer values.");
        if (!c.coverage().runnable()) throw new SbException(422, c.coverage().firstError(), json.tree(c.coverage().messages()));
        ObjectNode split = config.deepCopy();
        split.remove("ranges");
        // The names of the varied parameters are kept with the job: the page shows them before there are results.
        ObjectNode varied = json.object();
        ArrayNode names = varied.putArray("tunables");
        Set<String> keys = new HashSet<>();
        config.get("ranges").forEach(x -> keys.add(x.path("key").asText()));
        c.engineAnswer().get("tunables").forEach(x -> { if (keys.contains(x.path("key").asText())) names.add(x); });
        String id = SbJson.id('O');
        try {
            tx.executeWithoutResult(t -> {
                userLock(user);
                prune("optimization_job", user, limit("stored_optimizations", 10) - 1, "");
                jdbc.update("INSERT INTO optimization_job(id,user_id,strategy_version_id,param_grid_json,split_json,settings_json,date_from,date_to,combinations,symbols,data_source,data_snapshot_id,warnings_json,results_json) "
                    + "VALUES (?,?,?,?::json,?::json,?::json,?,?,?,ARRAY(SELECT json_array_elements_text(?::json)),?,?,?::json,?::json)", id, user, v.id(), config.get("ranges").toString(), split.toString(),
                    c.settings().toString(), Date.valueOf(c.coverage().from()), Date.valueOf(c.coverage().to()), combinations, json.tree(c.coverage().included()).toString(),
                    c.coverage().report().get("dataSource"), c.coverage().snapshotId(), warnings(c).toString(), varied.toString());
            });
        } catch (org.springframework.dao.DuplicateKeyException e) { throw busyOptimizing(); }
        events.publishEvent(new QueueChanged());
        return optimization(user, id);
    }

    private static SbException busyOptimizing() { return new SbException(429, "An optimisation is already running. Wait for it to finish or cancel it."); }

    private void refuseOptimizing(long user) {
        if (jdbc.queryForObject("SELECT COUNT(*) FROM optimization_job WHERE user_id=? AND status IN ('QUEUED','RUNNING')", Integer.class, user) > 0) throw busyOptimizing();
    }

    private static final String JOB = "SELECT j.id, v.strategy_id, s.name, j.strategy_version_id, v.version_no, j.param_grid_json::text AS grid, j.split_json::text AS split, j.settings_json::text AS settings, "
        + "j.date_from, j.date_to, j.combinations, j.status, j.progress, j.created_at, j.finished_at, j.error, j.warnings_json::text AS warnings, j.results_json::text AS results "
        + "FROM optimization_job j JOIN strategy_version v ON v.id=j.strategy_version_id JOIN strategy s ON s.id=v.strategy_id WHERE s.deleted_at IS NULL AND j.user_id=? ";

    private ObjectNode job(ResultSet r, boolean whole) throws SQLException {
        ObjectNode o = json.object().put("id", r.getString("id")).put("strategyId", r.getString("strategy_id")).put("strategyName", r.getString("name"))
            .put("versionId", r.getString("strategy_version_id")).put("versionNo", r.getInt("version_no"));
        ObjectNode config = (ObjectNode) json.read(r.getString("split"));
        config.set("ranges", json.read(r.getString("grid")));
        o.set("config", config);
        JsonNode stored = json.read(r.getString("results"));
        o.set("tunables", stored.path("tunables").isArray() ? stored.get("tunables") : json.array());
        o.set("settings", json.read(r.getString("settings")));
        o.put("from", r.getDate("date_from").toString()).put("to", r.getDate("date_to").toString()).put("combinations", r.getInt("combinations")).put("status", r.getString("status"))
            .put("progress", r.getInt("progress")).put("createdAt", SbJson.iso(r.getTimestamp("created_at"))).put("finishedAt", SbJson.iso(r.getTimestamp("finished_at"))).put("error", r.getString("error"));
        o.set("warnings", r.getString("warnings") == null ? json.array() : json.read(r.getString("warnings")));
        JsonNode result = stored.path("result");
        if (!result.isObject()) return (ObjectNode) o.putNull("result");
        ObjectNode x = result.deepCopy();
        if (!whole) x.set("combos", json.array());
        o.set("result", x);
        return o;
    }

    public List<ObjectNode> optimizations(long user) { return jdbc.query(JOB + "ORDER BY j.created_at DESC", (r, i) -> job(r, false), user); }

    public ObjectNode optimization(long user, String id) {
        return jdbc.query(JOB + "AND j.id=?", (r, i) -> job(r, true), user, id).stream().findFirst()
            .orElseThrow(() -> new SbException(404, "Optimisation not found. Only the latest " + limit("stored_optimizations", 10) + " are kept."));
    }

    /** One combination as a new strategy. The original and its versions are not touched. */
    public ObjectNode saveVariant(long user, String id, JsonNode values) {
        ObjectNode j = optimization(user, id);
        Version v = strategies.version(user, j.get("versionId").asText());
        if (values == null || !values.isObject() || values.isEmpty()) throw new SbException(400, "Pick a combination to save.");
        Set<String> ranged = new HashSet<>();
        j.get("config").get("ranges").forEach(r -> ranged.add(r.path("key").asText()));
        values.fieldNames().forEachRemaining(k -> { if (!ranged.contains(k) || !values.get(k).isNumber()) throw new SbException(400, "That combination is not part of this optimisation."); });
        JsonNode def = engine.ask(Map.of("op", "variant", "definition", v.definition(), "values", values));
        List<String> parts = new ArrayList<>();
        j.get("tunables").forEach(t -> { if (values.has(t.path("key").asText())) parts.add(t.path("label").asText().split(" in “")[0] + " " + values.get(t.path("key").asText()).asText()); });
        String label = String.join(", ", parts), name = j.get("strategyName").asText();
        String free = null;
        for (int k = 1; free == null; k++) {
            String end = " – optimised" + (k == 1 ? "" : " " + k), n = (name.length() > 80 - end.length() ? name.substring(0, 80 - end.length()).trim() : name) + end;
            if (!strategies.taken(user, n)) free = n;
        }
        String about = "Variant of “" + name + "” v" + v.no() + " from optimisation " + id + (label.isEmpty() ? "" : ": " + label) + ".";
        ObjectNode meta = json.object().put("name", free).put("description", about.length() > 500 ? about.substring(0, 500) : about);
        ArrayNode tags = meta.putArray("tags");
        Set<String> all = new LinkedHashSet<>();
        v.meta().path("tags").forEach(t -> all.add(t.asText()));
        all.add("Optimised");
        all.stream().limit(20).forEach(tags::add);
        ObjectNode body = json.object();
        body.set("meta", meta);
        body.set("definition", def);
        return strategies.create(user, body.put("asDraft", false).put("changeNote", "From optimisation " + id + (label.isEmpty() ? "" : ": " + label)));
    }

    // ── What is going on ─────────────────────────────────────────────────────

    /** Open jobs, and what finished since {@code since}. */
    ObjectNode activity(long user, String since) {
        Timestamp from;
        try { from = since == null || since.isBlank() ? Timestamp.from(Instant.now()) : Timestamp.from(Instant.parse(since)); }
        catch (Exception e) { throw new SbException(400, "since is a time such as 2026-12-31T10:00:00Z."); }
        ObjectNode out = json.object().put("now", Instant.now().minusMillis(500).toString());
        out.set("runs", json.tree(jdbc.query(RUN + "AND (r.status IN ('QUEUED','RUNNING') OR r.finished_at>=?) ORDER BY r.created_at", (r, i) -> run(r, false), user, from)));
        out.set("jobs", json.tree(jdbc.query(JOB + "AND (j.status IN ('QUEUED','RUNNING') OR j.finished_at>=?) ORDER BY j.created_at", (r, i) -> job(r, false), user, from)));
        return out;
    }
}
