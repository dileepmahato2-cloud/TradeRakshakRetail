package com.traderakshak.service.strategybuilder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.traderakshak.service.DataLagService;
import com.traderakshak.service.DataLagService.Scope;
import com.traderakshak.service.strategybuilder.SbMarketData.Coverage;
import com.traderakshak.service.strategybuilder.SbMarketData.Series;
import com.traderakshak.service.strategybuilder.SbStrategies.Version;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.BooleanSupplier;

/**
 * Paper trading: a saved, backtested version run forward on each new daily candle. Fills are simulated
 * by the same engine as a backtest; nothing here has a way to reach a broker.
 *
 * <p>A session starts with the next market session and reads a session's candle once it is stored. Each
 * time, the whole session is worked out again from its first day, which gives the same trades as going
 * one candle at a time. Trades already recorded are never rewritten.
 *
 * <p>When more than {@link #MAX_MISSED} sessions have closed without their candle arriving, the feed is
 * stale and the session pauses itself, so no signal is judged on old prices.
 *
 * <p>An institute login's session runs on delayed prices: it only ever reads candles up to the institute
 * as-of session ({@link DataLagService}, 30 days by default), so it moves forward one session a day,
 * that far behind. The scope comes from the account (and is stored on the session), never from the browser.
 */
@Service @RequiredArgsConstructor @Slf4j
public class SbPaper {

    static final int MAX_MISSED = 2;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final SbJson json;
    private final SbStrategies strategies;
    private final SbRuns runs;
    private final SbMarketData market;
    private final SbEngine engine;
    private final ApplicationEventPublisher events;
    private final DataLagService lag;

    private static final String SELECT = "SELECT p.id, v.strategy_id, s.name, p.strategy_version_id, v.version_no, p.settings_json::text AS settings, array_to_json(p.symbols)::text AS symbols, p.start_date, "
        + "p.last_candle, p.candles_processed, p.status, p.feed_state, p.feed_note, p.last_tick_at, p.expectation_json::text AS expectation, p.metrics_json::text AS metrics, p.equity_json::text AS equity, p.data_scope, "
        + "p.open_positions_json::text AS positions, p.pending_orders_json::text AS orders, p.signals_json::text AS signals, p.created_at, p.stopped_at "
        + "FROM paper_session p JOIN strategy_version v ON v.id=p.strategy_version_id JOIN strategy s ON s.id=v.strategy_id WHERE s.deleted_at IS NULL AND p.user_id=? ";

    private ObjectNode session(ResultSet r, boolean whole) throws SQLException {
        ObjectNode o = json.object().put("id", r.getString("id")).put("strategyId", r.getString("strategy_id")).put("strategyName", r.getString("name"))
            .put("versionId", r.getString("strategy_version_id")).put("versionNo", r.getInt("version_no"));
        o.set("settings", json.read(r.getString("settings")));
        o.set("symbols", json.read(r.getString("symbols")));
        o.put("startDate", r.getDate("start_date").toString()).put("cursor", r.getObject("last_candle", LocalDateTime.class).toLocalDate().toString()).put("status", r.getString("status"));
        o.putObject("feed").put("state", r.getString("feed_state")).put("lastTickAt", SbJson.iso(r.getTimestamp("last_tick_at"))).put("note", r.getString("feed_note"));
        o.put("createdAt", SbJson.iso(r.getTimestamp("created_at"))).put("stoppedAt", SbJson.iso(r.getTimestamp("stopped_at"))).put("candlesProcessed", r.getInt("candles_processed"));
        o.put("dataScope", r.getString("data_scope"));
        JsonNode equity = list(r.getString("equity")), signals = list(r.getString("signals"));
        o.set("equity", whole ? equity : last(equity));
        o.set("openPositions", list(r.getString("positions")));
        o.set("pendingOrders", list(r.getString("orders")));
        o.set("signals", whole ? signals : first(signals, 30));
        o.set("metrics", json.read(r.getString("metrics")));
        o.set("expectation", json.read(r.getString("expectation")));
        o.set("trades", json.array());
        return o;
    }

    private JsonNode list(String text) { return text == null ? json.array() : json.read(text); }
    private ArrayNode last(JsonNode a) { ArrayNode x = json.array(); if (a.size() > 0) x.add(a.get(a.size() - 1)); return x; }
    private ArrayNode first(JsonNode a, int n) { ArrayNode x = json.array(); for (int i = 0; i < Math.min(n, a.size()); i++) x.add(a.get(i)); return x; }

    public List<ObjectNode> sessions(long user) { return jdbc.query(SELECT + "ORDER BY p.created_at DESC", (r, i) -> session(r, false), user); }

    public ObjectNode session(long user, String id) {
        ObjectNode s = jdbc.query(SELECT + "AND p.id=?", (r, i) -> session(r, true), user, id).stream().findFirst().orElseThrow(() -> new SbException(404, "Paper session not found."));
        s.set("trades", json.tree(json.trades("paper_trade", "session_id=? ORDER BY trade_no", s.get("versionNo").asInt(), s.get("settings").path("timeframe").asText(), id)));
        return s;
    }

    /** Open jobs, sessions that changed since then, and how many are active, for the page to follow. */
    public ObjectNode activity(long user, String since) {
        ObjectNode out = runs.activity(user, since);
        Timestamp from = since == null || since.isBlank() ? Timestamp.from(Instant.now()) : Timestamp.from(Instant.parse(since));
        out.set("sessions", json.tree(jdbc.query(SELECT + "AND p.updated_at>=? ORDER BY p.created_at", (r, i) -> session(r, false), user, from)));
        return out.put("activeSessions", active(user));
    }

    /** INSTITUTE scope from the stored account, the same rule as every other screen. An unknown user is treated as institute. */
    boolean institute(long user) {
        return Boolean.TRUE.equals(jdbc.query("SELECT role_code, institution_id FROM users WHERE id=?",
            r -> !r.next() || DataLagService.scopeOf(r.getString(1), r.getObject(2) == null ? null : ((Number) r.getObject(2)).longValue()) == Scope.INSTITUTE, user));
    }

    /** A session is delayed if it was started delayed, or if its owner is an institute login now. */
    private boolean delayed(long user, String id) {
        return jdbc.queryForList("SELECT data_scope FROM paper_session WHERE id=?", String.class, id).stream().anyMatch("INSTITUTE"::equals) || institute(user);
    }

    /** The last session whose candle the reader may see: the institute as-of session, or the last settled day. */
    private LocalDate settled(boolean delayed) { return delayed ? lag.cutoff(Scope.INSTITUTE).asOf() : market.lastSettled(); }

    /** Stored sessions the reader may see. */
    private TreeSet<LocalDate> stored(boolean delayed) {
        TreeSet<LocalDate> all = market.sessions();
        return delayed ? new TreeSet<>(all.headSet(settled(true), true)) : all;
    }

    private int active(long user) { return jdbc.queryForObject("SELECT COUNT(*) FROM paper_session WHERE user_id=? AND status<>'STOPPED'", Integer.class, user); }

    // ── Control ──────────────────────────────────────────────────────────────

    public ObjectNode start(long user, String versionId) {
        Version v = strategies.version(user, versionId);
        ObjectNode s = strategies.get(user, v.strategyId());
        if (!versionId.equals(s.get("currentVersionId").asText())) throw new SbException(409, "Only the current version can be paper traded.");
        if (!s.get("paper").get("ok").asBoolean()) throw new SbException(409, s.get("paper").get("reason").asText());
        int most = runs.limit("active_paper_sessions", 3);
        refuseFull(user, most);

        ObjectNode run = runs.runs(user, v.strategyId()).stream().filter(r -> versionId.equals(r.get("versionId").asText()) && "COMPLETED".equals(r.get("status").asText())).findFirst()
            .orElseThrow(() -> new SbException(409, "Run a backtest of v" + v.no() + " first."));
        boolean delayed = institute(user);
        LocalDate settled = settled(delayed);
        requireFresh(settled, stored(delayed));
        // The stocks it will trade: those with sound prices over the last three months.
        List<String> picked = new ArrayList<>();
        v.definition().path("setup").path("symbols").forEach(x -> picked.add(x.asText()));
        LocalDate last = stored(delayed).last();
        Coverage c = market.coverage(v.definition().path("setup").path("universe").asText(), picked, run.get("settings").path("timeframe").asText(), last.minusMonths(3), last, true, lookback(v));
        if (!c.runnable()) throw new SbException(422, c.firstError(), json.tree(c.messages()));

        LocalDate start = market.nextTradingDay(settled);
        ObjectNode expectation = json.object().put("runId", run.get("id").asText()).put("from", run.get("from").asText()).put("to", run.get("to").asText());
        expectation.set("metrics", run.get("metrics"));
        ObjectNode settings = run.get("settings").deepCopy();
        settings.put("adjusted", true);
        String id = SbJson.id('P');
        try {
            tx.executeWithoutResult(t -> {
                jdbc.query("SELECT pg_advisory_xact_lock(89, ?)", r -> {}, (int) user);
                refuseFull(user, most);
                jdbc.update("INSERT INTO paper_session(id,user_id,strategy_version_id,backtest_run_id,settings_json,symbols,feed_source,start_date,last_candle,feed_state,feed_note,last_tick_at,expectation_json,data_scope) "
                    + "VALUES (?,?,?,?,?::json,ARRAY(SELECT json_array_elements_text(?::json)),'LIVE',?,?,'waiting',?,now(),?::json,?)", id, user, versionId, run.get("id").asText(), settings.toString(),
                    json.tree(c.included()).toString(), Date.valueOf(start), settled.atStartOfDay(), delayed
                        ? "Waiting for the first session, " + start + ". On delayed prices its candle is read " + lag.instituteLagDays() + " days after that session."
                        : "Waiting for the first session, " + start + ". Its candle is read once its closing prices are stored.", expectation.toString(), delayed ? "INSTITUTE" : "PLATFORM");
                jdbc.update("UPDATE strategy SET status='PAPER', updated_at=now() WHERE id=? AND status<>'ARCHIVED'", v.strategyId());
            });
        } catch (org.springframework.dao.DuplicateKeyException e) { throw new SbException(409, "v" + v.no() + " is already being paper traded."); }
        return session(user, id);
    }

    private int lookback(Version v) { return strategies.check(v.definition(), null, null, null).path("lookbackBars").asInt(); }

    private void refuseFull(long user, int most) {
        if (active(user) >= most) throw new SbException(429, "You can have " + most + " active paper sessions. Stop one first.");
    }

    private void requireFresh(LocalDate settled, TreeSet<LocalDate> s) {
        if (s.isEmpty()) throw new SbException(409, "There are no stored prices yet.");
        int behind = market.tradingDaysBetween(s.last(), settled).size();
        if (behind > MAX_MISSED) throw new SbException(409, "Prices are " + behind + " sessions behind: the latest candle is from " + s.last() + ". Paper trading can go on once the Data Warehouse is up to date.");
    }

    private void own(long user, String id, String wanted) {
        String status = jdbc.queryForList("SELECT status FROM paper_session WHERE id=? AND user_id=?", String.class, id, user).stream().findFirst()
            .orElseThrow(() -> new SbException(404, "Paper session not found."));
        if (!wanted.equals(status)) throw new SbException(409, "The session is " + status.toLowerCase() + ".");
    }

    public ObjectNode pause(long user, String id) {
        own(user, id, "RUNNING");
        state(id, "PAUSED", "paused", "Paused by you.");
        return session(user, id);
    }

    public ObjectNode resume(long user, String id) {
        own(user, id, "PAUSED");
        boolean delayed = delayed(user, id);
        requireFresh(settled(delayed), stored(delayed));
        state(id, "RUNNING", "waiting", "Resumed.");
        events.publishEvent(new SbRuns.QueueChanged());
        return session(user, id);
    }

    public ObjectNode stop(long user, String versionId) {
        strategies.version(user, versionId);
        String id = jdbc.queryForList("SELECT id FROM paper_session WHERE user_id=? AND strategy_version_id=? AND status<>'STOPPED'", String.class, user, versionId).stream().findFirst()
            .orElseThrow(() -> new SbException(404, "This version is not being paper traded."));
        tx.executeWithoutResult(t -> {
            state(id, "STOPPED", "stopped", "Session stopped. Open paper positions are left as they were at the last candle.");
            jdbc.update("UPDATE strategy SET status=" + SbStrategies.IDLE_STATUS + ", updated_at=now() WHERE status='PAPER' AND id=(SELECT strategy_id FROM strategy_version WHERE id=?) "
                + "AND NOT EXISTS (SELECT 1 FROM paper_session p JOIN strategy_version v ON v.id=p.strategy_version_id WHERE v.strategy_id=strategy.id AND p.status<>'STOPPED')", versionId);
        });
        return session(user, id);
    }

    private void state(String id, String status, String feed, String note) {
        jdbc.update("UPDATE paper_session SET status=?, feed_state=?, feed_note=?, updated_at=now(), stopped_at=CASE WHEN ?='STOPPED' THEN now() END WHERE id=? AND status<>'STOPPED'", status, feed, note, status, id);
    }

    public void remove(long user, String id) { own(user, id, "STOPPED"); jdbc.update("DELETE FROM paper_session WHERE id=? AND user_id=? AND status='STOPPED'", id, user); }

    // ── New candles ──────────────────────────────────────────────────────────

    /** Called by the worker when candles may have arrived. One failing session does not hold up the others. */
    void advanceAll(BooleanSupplier stopping) {
        for (Map<String, Object> s : jdbc.queryForList("SELECT id, user_id FROM paper_session WHERE status='RUNNING' ORDER BY last_candle, id")) {
            if (stopping.getAsBoolean()) return;
            String id = (String) s.get("id");
            try { advance(((Number) s.get("user_id")).longValue(), id, stopping); }
            catch (SbEngine.Cancelled e) { return; }
            catch (Exception e) {
                log.warn("[StrategyBuilder] Paper session {} could not read the new candle: {}", id, e.getMessage());
                jdbc.update("UPDATE paper_session SET feed_note=?, updated_at=now() WHERE id=? AND status='RUNNING'",
                    "The last candle could not be worked out (" + (e instanceof SbException ? e.getMessage() : "unexpected error") + "). It is tried again at the next check.", id);
            }
        }
    }

    void advance(long user, String id, BooleanSupplier stopping) {
        ObjectNode s = session(user, id);
        LocalDate cursor = LocalDate.parse(s.get("cursor").asText()), start = LocalDate.parse(s.get("startDate").asText());
        boolean delayed = delayed(user, id);
        TreeSet<LocalDate> stored = stored(delayed);
        if (stored.isEmpty() || !stored.last().isAfter(cursor)) {
            List<LocalDate> missed = market.tradingDaysBetween(cursor, settled(delayed));
            if (missed.size() > MAX_MISSED) state(id, "PAUSED", "stale", "No candle has arrived for " + missed.size() + " sessions (the last one was " + cursor + "). Signals are paused. Resume once prices are up to date.");
            return;
        }
        LocalDate newest = stored.last();
        if (newest.isBefore(start)) {
            jdbc.update("UPDATE paper_session SET last_candle=?, updated_at=now() WHERE id=?", newest.atStartOfDay(), id);
            return;
        }
        Version v = strategies.version(user, s.get("versionId").asText());
        String tf = s.get("settings").path("timeframe").asText();
        List<String> symbols = new ArrayList<>();
        s.get("symbols").forEach(x -> symbols.add(x.asText()));
        Map<String, Series> prices = market.load(symbols, SbMarketData.warmUp(start, tf, lookback(v)), newest, true);
        List<String> held = cutAtJumps(prices);

        Map<String, Object> ask = new LinkedHashMap<>();
        ask.put("op", "paper");
        ask.put("definition", v.definition());
        ask.put("settings", s.get("settings"));
        ask.put("versionNo", v.no());
        ask.put("from", start.toString());
        ask.put("to", newest.toString());
        ask.put("sessions", market.engineCalendar());
        JsonNode out = engine.job(ask, w -> SbMarketData.write(w, prices), p -> {}, stopping);

        int candles = stored.subSet(start, true, newest, true).size();
        String note = "Candle of " + newest + " read." + (held.isEmpty() ? "" : " Nothing new for " + String.join(", ", held) + ": the price jumped overnight with no split or bonus on record.");
        tx.executeWithoutResult(t -> {
            int n = jdbc.update("UPDATE paper_session SET last_candle=?, candles_processed=?, metrics_json=?::json, equity_json=?::json, open_positions_json=?::json, pending_orders_json=?::json, "
                + "signals_json=?::json, feed_state='live', feed_note=?, last_tick_at=now(), updated_at=now() WHERE id=? AND status='RUNNING'", newest.atStartOfDay(), candles, out.get("metrics").toString(),
                out.get("equity").toString(), out.get("openPositions").toString(), out.get("pendingOrders").toString(), out.get("signals").toString(), note, id);
            if (n > 0) json.saveTrades("paper_trade", "session_id", id, out.get("trades"));        // not when it was stopped meanwhile
        });
    }

    /** A jump nobody explained must not become a trade: the stock's candles end the day before it. */
    static List<String> cutAtJumps(Map<String, Series> prices) {
        List<String> held = new ArrayList<>();
        prices.forEach((symbol, x) -> {
            if (x.jump == null) return;
            int i = x.date.indexOf(x.jump);
            x.date.subList(i, x.date.size()).clear();
            x.bar.subList(i, x.bar.size()).clear();
            held.add(symbol);
        });
        return held;
    }
}
