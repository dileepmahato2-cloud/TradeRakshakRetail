package com.traderakshak.service.fnobt;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.entity.User;
import com.traderakshak.service.BrokerageCalculator;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs a study: every selected opening rule against every selected closing rule, over every selected
 * stock, and stores what each pair produced.
 *
 * <h2>The grid is refused up front, never half way</h2>
 *
 * <p>Combinations multiply: six opening rules against six closing ones is thirty-six full passes
 * over the universe. {@link #estimate} reports the size before anything starts and
 * {@link #CAP_UNITS} refuses an oversized run with the figure it would have cost - following the
 * existing optimizer's reasoning that a run which times out half way leaves nothing to show.
 *
 * <h2>Indicators are computed once per stock</h2>
 *
 * <p>Stochastic RSI depends on the settings and the bars, never on the rules, so it is computed once
 * per stock and shared by all thirty-six pairs. Recomputing per pair would be thirty-six times the
 * arithmetic for an identical answer.
 *
 * <h2>Stopping means stopping</h2>
 *
 * <p>A stop is checked between stocks, so pressing it ends the run within one stock's work rather
 * than at the end. The run is marked STOPPED, never DONE: a partial result that claims to be
 * complete is worse than an obviously partial one.
 */
@Service
@RequiredArgsConstructor
public class FnoBtRunService {

    private static final Logger log = LoggerFactory.getLogger(FnoBtRunService.class);

    /** Combinations x stocks. Past this a run is refused with the figure. */
    public static final int CAP_UNITS = 40_000;

    @PersistenceContext
    private EntityManager em;

    private final FnoBtCoverageService coverage;
    private final FnoBtUniverseService universe;
    private final FnoBtBars barsLoader;
    private final BrokerageCalculator charges;
    private final com.traderakshak.service.AppConfigService appConfig;
    private final ObjectMapper json = new ObjectMapper();

    /** Stop flags for runs in flight, by run id. */
    private final Map<Long, AtomicBoolean> stops = new ConcurrentHashMap<>();
    private final ExecutorService pool = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "fno-backtest");
        t.setDaemon(true);
        return t;
    });

    // ──────────────────────────────────────────────────────────────── estimating

    /** What a run would cost, and whether it is allowed, answered before any work. */
    public Map<String, Object> estimate(FnoBtConfig cfg, List<FnoBtConfig.Rule> opens,
                                        List<FnoBtConfig.Rule> closes) {
        int symbols = cfg.symbols().isEmpty()
            ? universe.eligible(LocalDate.now()).size() : cfg.symbols().size();
        int combos = Math.max(opens.size(), 0) * Math.max(closes.size(), 0);
        int units = combos * symbols;
        String tf = cfg.str(FnoBtParams.TF);
        String fault = coverage.rangeFault(tf, cfg.from(), cfg.to());
        if (fault == null && units > CAP_UNITS)
            fault = combos + " rule pairs over " + symbols + " stocks is " + units
                  + " passes, past the limit of " + CAP_UNITS
                  + ". Choose fewer rules, fewer stocks, or run them in batches.";
        if (fault == null && combos == 0)
            fault = "Choose at least one opening rule and one closing rule.";

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("combinations", combos);
        m.put("symbols", symbols);
        m.put("units", units);
        m.put("cap", CAP_UNITS);
        m.put("sessions", fault == null ? coverage.sessionsInRange(tf, cfg.from(), cfg.to()) : 0);
        m.put("ok", fault == null);
        m.put("fault", fault);
        return m;
    }

    // ───────────────────────────────────────────────────────────────── the run

    /** Creates the run row and starts the work. Returns the run id, or -1 with the fault reported. */
    public Map<String, Object> start(User user, String configName, FnoBtConfig cfg,
                                     List<FnoBtConfig.Rule> opens, List<FnoBtConfig.Rule> closes,
                                     Long configId) {
        Map<String, Object> est = estimate(cfg, opens, closes);
        if (!Boolean.TRUE.equals(est.get("ok"))) return est;

        List<String> symbols = cfg.symbols().isEmpty()
            ? universe.eligible(LocalDate.now()) : cfg.symbols();
        long runId = createRun(user, configId, configName, cfg, opens, closes, symbols,
            (int) est.get("units"), (int) est.get("sessions"));

        AtomicBoolean stop = new AtomicBoolean(false);
        stops.put(runId, stop);
        pool.submit(() -> {
            try {
                execute(runId, cfg, opens, closes, symbols, stop);
            } catch (RuntimeException e) {
                log.error("F&O backtest run {} failed", runId, e);
                finish(runId, "FAILED", e.getMessage());
            } finally {
                stops.remove(runId);
                sweepOldTrades(user.getId());
            }
        });

        Map<String, Object> m = new LinkedHashMap<>(est);
        m.put("runId", runId);
        return m;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    long createRun(User user, Long configId, String configName, FnoBtConfig cfg,
                   List<FnoBtConfig.Rule> opens, List<FnoBtConfig.Rule> closes,
                   List<String> symbols, int units, int sessions) {
        String snapshot;
        try {
            Map<String, Object> snap = new LinkedHashMap<>();
            snap.put("params", cfg.values());
            snap.put("open", opens.stream().map(FnoBtConfig.Rule::describe).toList());
            snap.put("close", closes.stream().map(FnoBtConfig.Rule::describe).toList());
            snap.put("symbols", symbols);
            snapshot = json.writeValueAsString(snap);
        } catch (Exception e) {
            snapshot = "{}";
        }
        long id = ((Number) em.createNativeQuery(
            "INSERT INTO fno_bt_run(config_id, config_name, config_json, timeframe, from_date, to_date, "
          + "status, total_units, symbols_requested, combinations, sessions_in_range, owner_user_id) "
          + "VALUES(:cid, :cn, :cj, :tf, :f, :t, 'RUNNING', :u, :sr, :cb, :si, :uid) RETURNING id")
            .setParameter("cid", configId)
            .setParameter("cn", configName == null ? "Unsaved study" : configName)
            .setParameter("cj", snapshot)
            .setParameter("tf", cfg.str(FnoBtParams.TF))
            .setParameter("f", cfg.from().toString())
            .setParameter("t", cfg.to().toString())
            .setParameter("u", units)
            .setParameter("sr", symbols.size())
            .setParameter("cb", opens.size() * closes.size())
            .setParameter("si", sessions)
            .setParameter("uid", user.getId())
            .getSingleResult()).longValue();
        return id;
    }

    /** The work itself, on a background thread. */
    void execute(long runId, FnoBtConfig cfg, List<FnoBtConfig.Rule> opens, List<FnoBtConfig.Rule> closes,
                 List<String> symbols, AtomicBoolean stop) {
        String tf = cfg.str(FnoBtParams.TF);
        int minBars = "DAILY".equals(tf) ? 100 : 150;
        LocalDate from = cfg.from(), to = cfg.to();

        // One result row per pair, created up front so a pair with no trades still appears - a pair
        // that produced nothing is a finding, and leaving it out would read as untested.
        Map<String, Long> comboIds = new LinkedHashMap<>();
        for (FnoBtConfig.Rule o : opens) {
            for (FnoBtConfig.Rule c : closes) {
                String key = o.describe() + " \u2192 " + c.describe();
                comboIds.put(key, createCombination(runId, o.describe(), c.describe()));
            }
        }

        int done = 0, evaluated = 0, noData = 0, warmupShort = 0;
        for (String symbol : symbols) {
            if (stop.get()) { finish(runId, "STOPPED", "Stopped after " + evaluated + " stocks."); return; }

            List<FnoBtBars.Bar> bars = barsLoader.load(symbol, tf, from, to, minBars);
            if (bars.isEmpty()) {
                noData++; recordSymbol(runId, symbol, "NO_DATA");
                done += opens.size() * closes.size(); progress(runId, done, evaluated, noData, warmupShort);
                continue;
            }
            if (!FnoBtIndicator.enoughBars(bars, cfg, minBars)) {
                warmupShort++; recordSymbol(runId, symbol, "WARMUP_SHORT");
                done += opens.size() * closes.size(); progress(runId, done, evaluated, noData, warmupShort);
                continue;
            }

            // Once per stock, shared by every pair below.
            FnoBtIndicator.Series series = FnoBtIndicator.of(bars, cfg, minBars);
            boolean[] qualifying = screenAll(bars, cfg);

            boolean anyQualified = false;
            for (boolean q : qualifying) if (q) { anyQualified = true; break; }
            if (!anyQualified) {
                recordSymbol(runId, symbol, "NO_QUALIFYING_SESSION");
                done += opens.size() * closes.size(); progress(runId, done, evaluated, noData, warmupShort);
                continue;
            }

            for (FnoBtConfig.Rule o : opens) {
                for (FnoBtConfig.Rule c : closes) {
                    String key = o.describe() + " \u2192 " + c.describe();
                    insertTrades(comboIds.get(key),
                        FnoBtEngine.run(symbol, series, qualifying, o, c, cfg, charges, from, to));
                    done++;
                }
            }
            evaluated++;
            recordSymbol(runId, symbol, "EVALUATED");
            progress(runId, done, evaluated, noData, warmupShort);
        }

        // Every combination gets a row, including one that produced nothing - a pair that found no
        // position is a finding, and leaving it out would read as untested.
        for (Long comboId : comboIds.values()) summarise(comboId, from, to);
        finish(runId, "DONE", null);
    }

    /** Which sessions qualified, judged once per stock and reused by every pair. */
    boolean[] screenAll(List<FnoBtBars.Bar> bars, FnoBtConfig cfg) {
        boolean[] out = new boolean[bars.size()];
        for (int i = 0; i < bars.size(); i++) {
            FnoBtScreen.Result r = FnoBtScreen.judge(bars, i, cfg);
            out[i] = r != null && r.qualified();
        }
        return out;
    }

    // ───────────────────────────────────────────────────────────────── persistence

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    long createCombination(long runId, String open, String close) {
        return ((Number) em.createNativeQuery(
            "INSERT INTO fno_bt_combination(run_id, open_rule, close_rule) VALUES(:r, :o, :c) RETURNING id")
            .setParameter("r", runId).setParameter("o", open).setParameter("c", close)
            .getSingleResult()).longValue();
    }

    /**
     * Writes one stock's trades for one combination. Called as the grid runs, so no trade is held
     * once it is stored - a study's grid can produce hundreds of thousands of them.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void insertTrades(Long comboId, List<FnoBtEngine.Trade> trades) {
        if (comboId == null || trades.isEmpty()) return;
        for (FnoBtEngine.Trade t : trades) {
            em.createNativeQuery(
                "INSERT INTO fno_bt_trade(combination_id, symbol, qualifying_date, open_date, open_time, "
              + "open_price, open_k, open_d, close_date, close_time, close_price, close_k, close_d, "
              + "close_rule, holding_bars, holding_days, quantity, gross_pnl, charges, net_pnl, outcome) "
              + "VALUES(:c,:s,:qd,:od,:ot,:op,:ok,:odd,:cd,:ct,:cp,:ck,:cdd,:cr,:hb,:hd,:q,:g,:ch,:n,:o)")
                .setParameter("c", comboId).setParameter("s", t.symbol())
                .setParameter("qd", t.qualifyingDate() == null ? null : t.qualifyingDate().toString())
                .setParameter("od", t.openDate().toString())
                .setParameter("ot", t.openTime() == null ? null : t.openTime().toString())
                .setParameter("op", t.openPrice()).setParameter("ok", nan(t.openK()))
                .setParameter("odd", nan(t.openD()))
                .setParameter("cd", t.closeDate() == null ? null : t.closeDate().toString())
                .setParameter("ct", t.closeTime() == null ? null : t.closeTime().toString())
                .setParameter("cp", t.closePrice()).setParameter("ck", nan(t.closeK()))
                .setParameter("cdd", nan(t.closeD())).setParameter("cr", t.closeRule())
                .setParameter("hb", t.holdingBars()).setParameter("hd", t.holdingDays())
                .setParameter("q", t.quantity()).setParameter("g", t.grossPnl())
                .setParameter("ch", t.charges()).setParameter("n", t.netPnl())
                .setParameter("o", t.outcome())
                .executeUpdate();
        }
    }

    /**
     * Computes one combination's figures from the trades already stored for it, and writes them to
     * its row. Reading them back costs one query per combination and keeps memory bounded by the
     * largest single combination rather than by the whole grid.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void summarise(Long comboId, LocalDate from, LocalDate to) {
        if (comboId == null) return;
        FnoBtMetrics.Summary m = FnoBtMetrics.of(legsOf(comboId), from, to);
        em.createNativeQuery(
            "UPDATE fno_bt_combination SET total_trades=:tt, winning_trades=:w, losing_trades=:l, "
          + "win_rate_pct=:wr, gross_profit=:gp, gross_loss=:gl, net_profit=:np, avg_profit_per_win=:apw, "
          + "avg_loss_per_loss=:apl, profit_factor=:pf, risk_reward=:rr, max_drawdown=:dd, "
          + "avg_holding_bars=:ahb, avg_holding_days=:ahd, max_consec_wins=:mcw, max_consec_losses=:mcl, "
          + "total_charges=:tc, in_sample_net=:isn, in_sample_trades=:ist, out_sample_net=:osn, "
          + "out_sample_trades=:ost WHERE id=:id")
            .setParameter("tt", m.totalTrades()).setParameter("w", m.winningTrades())
            .setParameter("l", m.losingTrades()).setParameter("wr", m.winRatePct())
            .setParameter("gp", m.grossProfit()).setParameter("gl", m.grossLoss())
            .setParameter("np", m.netProfit()).setParameter("apw", m.avgProfitPerWin())
            .setParameter("apl", m.avgLossPerLoss()).setParameter("pf", m.profitFactor())
            .setParameter("rr", m.riskReward()).setParameter("dd", m.maxDrawdown())
            .setParameter("ahb", m.avgHoldingBars()).setParameter("ahd", m.avgHoldingDays())
            .setParameter("mcw", m.maxConsecWins()).setParameter("mcl", m.maxConsecLosses())
            .setParameter("tc", m.totalCharges()).setParameter("isn", m.inSampleNet())
            .setParameter("ist", m.inSampleTrades()).setParameter("osn", m.outSampleNet())
            .setParameter("ost", m.outSampleTrades()).setParameter("id", comboId)
            .executeUpdate();

    }

    /** The narrow view of each stored trade that the figures are computed from. */
    @SuppressWarnings("unchecked")
    List<FnoBtMetrics.Leg> legsOf(long comboId) {
        List<Object[]> rows = em.createNativeQuery(
            "SELECT open_date, close_date, close_time, holding_bars, holding_days, net_pnl, charges "
          + "FROM fno_bt_trade WHERE combination_id = :c")
            .setParameter("c", comboId).getResultList();
        List<FnoBtMetrics.Leg> out = new ArrayList<>(rows.size());
        for (Object[] r : rows)
            out.add(new StoredLeg(date(r[0]), date(r[1]), time(r[2]),
                num(r[3]).intValue(), num(r[4]).intValue(),
                num(r[5]).doubleValue(), num(r[6]).doubleValue()));
        return out;
    }

    private record StoredLeg(LocalDate openDate, LocalDate closeDate, java.time.LocalTime closeTime,
                             int holdingBars, int holdingDays, double netPnl, double charges)
            implements FnoBtMetrics.Leg {}

    static LocalDate date(Object o) {
        if (o == null) return null;
        String v = String.valueOf(o);
        return v.length() < 10 ? null : LocalDate.parse(v.substring(0, 10));
    }

    static java.time.LocalTime time(Object o) {
        if (o == null) return null;
        String v = String.valueOf(o);
        return v.length() < 5 ? null : java.time.LocalTime.parse(v.substring(0, Math.min(8, v.length())));
    }

    static Number num(Object o) { return o instanceof Number n ? n : 0; }

    /** NaN is not a number the database should hold; an unmeasurable indicator is simply absent. */
    private static Double nan(double v) { return Double.isNaN(v) ? null : v; }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    void recordSymbol(long runId, String symbol, String outcome) {
        em.createNativeQuery(
            "INSERT INTO fno_bt_universe_symbol(run_id, symbol, outcome) VALUES(:r,:s,:o) "
          + "ON CONFLICT (run_id, symbol) DO UPDATE SET outcome = EXCLUDED.outcome")
            .setParameter("r", runId).setParameter("s", symbol).setParameter("o", outcome)
            .executeUpdate();
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    void progress(long runId, int done, int evaluated, int noData, int warmupShort) {
        em.createNativeQuery(
            "UPDATE fno_bt_run SET done_units=:d, symbols_evaluated=:e, symbols_no_data=:n, "
          + "symbols_warmup_short=:w WHERE id=:id")
            .setParameter("d", done).setParameter("e", evaluated).setParameter("n", noData)
            .setParameter("w", warmupShort).setParameter("id", runId).executeUpdate();
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    void finish(long runId, String status, String message) {
        em.createNativeQuery(
            "UPDATE fno_bt_run SET status=:s, message=:m, finished_at=NOW() WHERE id=:id")
            .setParameter("s", status).setParameter("m", message).setParameter("id", runId)
            .executeUpdate();
    }

    /**
     * Drops the trade rows of this reader's older runs, keeping the most recent ones. The summary
     * rows stay, so an old run still shows its figures - only its trade-by-trade detail goes.
     * A failure here must never surface as a failed study, so it is logged and swallowed.
     */
    void sweepOldTrades(long ownerUserId) {
        try {
            int keep = Math.max(1, appConfig.getInt("fnobt.keepTradeDetailRuns", 10));
            int gone = pruneTradesOfOlderRuns(ownerUserId, keep);
            if (gone > 0) log.info("F&O backtest: cleared {} trade rows beyond the newest {} runs", gone, keep);
        } catch (RuntimeException e) {
            log.warn("F&O backtest: could not clear old trade rows", e);
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int pruneTradesOfOlderRuns(long ownerUserId, int keepRuns) {
        return em.createNativeQuery(
            "DELETE FROM fno_bt_trade WHERE combination_id IN ("
          + "  SELECT c.id FROM fno_bt_combination c WHERE c.run_id IN ("
          + "    SELECT id FROM fno_bt_run WHERE owner_user_id = :uid AND status <> 'RUNNING' "
          + "    ORDER BY started_at DESC OFFSET :keep))")
            .setParameter("uid", ownerUserId).setParameter("keep", Math.max(0, keepRuns))
            .executeUpdate();
    }

    /**
     * A study runs on a background thread, so one in flight when the server stops simply ends. Its
     * row would otherwise stay RUNNING for good: the screen would show a progress bar that never
     * moves, and the stop button, which only acts on a running study, would appear to do nothing.
     * Marking those rows at startup is honest about what happened and lets the reader start again.
     * Whatever the study had already written stays - its finished pairs keep their figures.
     */
    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void failRunsLeftByARestart() {
        try {
            int touched = em.createNativeQuery(
                "UPDATE fno_bt_run SET status='FAILED', finished_at=NOW(), "
              + "message='The server restarted while this study was running. Its finished pairs "
              + "keep their figures; start it again to complete the rest.' "
              + "WHERE status IN ('RUNNING','QUEUED')")
                .executeUpdate();
            if (touched > 0)
                log.warn("F&O backtest: {} study/studies were still running when the server last stopped", touched);
        } catch (RuntimeException e) {
            // Before V140 has been applied the table does not exist yet; that is not a startup failure.
            log.debug("F&O backtest: could not check for interrupted studies ({})", e.toString());
        }
    }

    // ──────────────────────────────────────────────────────────────────── reading

    /** Asks a run in flight to stop. A run already finished is left alone. */
    @Transactional
    public boolean stop(User user, long runId) {
        int touched = em.createNativeQuery(
            "UPDATE fno_bt_run SET stop_requested = TRUE WHERE id=:id AND owner_user_id=:uid "
          + "AND status = 'RUNNING'")
            .setParameter("id", runId).setParameter("uid", user.getId()).executeUpdate();
        AtomicBoolean flag = stops.get(runId);
        if (flag != null) flag.set(true);
        return touched > 0;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> status(User user, long runId) {
        List<Object[]> rows = em.createNativeQuery(
            "SELECT status, total_units, done_units, symbols_requested, symbols_evaluated, "
          + "symbols_no_data, symbols_warmup_short, combinations, sessions_in_range, "
          + "COALESCE(message,''), config_name, timeframe, from_date, to_date, started_at, finished_at "
          + "FROM fno_bt_run WHERE id=:id AND owner_user_id=:uid")
            .setParameter("id", runId).setParameter("uid", user.getId()).getResultList();
        if (rows.isEmpty()) return null;
        Object[] r = rows.get(0);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("runId", runId);
        m.put("status", String.valueOf(r[0]));
        int total = ((Number) r[1]).intValue(), done = ((Number) r[2]).intValue();
        m.put("totalUnits", total);
        m.put("doneUnits", done);
        m.put("percent", total <= 0 ? 0 : Math.min(100, (int) Math.round(100.0 * done / total)));
        m.put("symbolsRequested", ((Number) r[3]).intValue());
        m.put("symbolsEvaluated", ((Number) r[4]).intValue());
        m.put("symbolsNoData", ((Number) r[5]).intValue());
        m.put("symbolsWarmupShort", ((Number) r[6]).intValue());
        m.put("combinations", ((Number) r[7]).intValue());
        m.put("sessionsInRange", ((Number) r[8]).intValue());
        m.put("message", String.valueOf(r[9]));
        m.put("configName", String.valueOf(r[10]));
        m.put("timeframe", String.valueOf(r[11]));
        m.put("fromDate", String.valueOf(r[12]));
        m.put("toDate", String.valueOf(r[13]));
        m.put("startedAt", String.valueOf(r[14]));
        m.put("finishedAt", r[15] == null ? null : String.valueOf(r[15]));
        m.put("universeNote", universe.historicalEligibilityNote());
        return m;
    }

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> runs(User user, int limit) {
        List<Object[]> rows = em.createNativeQuery(
            "SELECT id, config_name, timeframe, from_date, to_date, status, combinations, "
          + "symbols_evaluated, started_at FROM fno_bt_run WHERE owner_user_id=:uid "
          + "ORDER BY started_at DESC LIMIT :lim")
            .setParameter("uid", user.getId()).setParameter("lim", Math.max(1, Math.min(limit, 200)))
            .getResultList();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object[] r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("runId", ((Number) r[0]).longValue());
            m.put("configName", String.valueOf(r[1]));
            m.put("timeframe", String.valueOf(r[2]));
            m.put("fromDate", String.valueOf(r[3]));
            m.put("toDate", String.valueOf(r[4]));
            m.put("status", String.valueOf(r[5]));
            m.put("combinations", ((Number) r[6]).intValue());
            m.put("symbolsEvaluated", ((Number) r[7]).intValue());
            m.put("startedAt", String.valueOf(r[8]));
            out.add(m);
        }
        return out;
    }
}
