package com.traderakshak.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.util.DateUtil;
import jakarta.annotation.PreDestroy;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Keeps what each list held at 3:15 PM, for good (tables qualified_stocks and qualified_runs, V81).
 *
 * <p>It decides nothing about which stock qualifies. RSI 45 is copied from the rows its own
 * 15:15 job stored and F&amp;O Volume Sell from the signals its minute checks stored; Eligible 0-5% has no such job, so its existing
 * qualification is run once here. Each list is stored in its own transaction: one that fails
 * cannot take the others with it.
 *
 * <p>Runs on the state of the data, not on one clock tick: every minute from 15:15 it stores
 * whatever is finished and not yet stored, so a restart or a late job loses nothing. A list whose
 * prices are not from that day is marked FAILED, never shown as a day on which nothing qualified.
 */
@Service @Slf4j
public class QualifiedStocksRecorder {

    static final long STOCH = 1, VOLUME = 2, ELIGIBLE = 3, FNO = 4;
    static final long[] LISTS = {STOCH, VOLUME, ELIGIBLE, FNO};

    static final LocalTime CUT_OFF = LocalTime.of(15, 15);
    static final LocalTime CLOSE = LocalTime.of(15, 30);
    /** By now every list's own job has had its time; what is still missing is reported as failed. */
    static final LocalTime DEADLINE = LocalTime.of(15, 45);
    static final LocalTime LAST_TRY = LocalTime.of(20, 0);
    /** The F&amp;O list includes the one-hour candle that closes at 15:15, which can be read two minutes later. */
    static final LocalTime FNO_CUT = LocalTime.of(15, 18);
    /** A quote older than this at the time of the scan means the feed had stopped. */
    static final int MAX_QUOTE_AGE_MINUTES = 10;
    /** Below this share of stocks with a quote today, "nothing qualified" cannot be believed. */
    static final double MIN_QUOTE_COVERAGE = 0.5;

    /** The lists are the platform's: user 1, institute 1, as every 15:15 job stores them. */
    private static final long SYSTEM_USER = 1L, SYSTEM_INSTITUTE = 1L;
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** One stock of one list. {@code admin} holds the figures behind the rule. */
    record Row(String symbol, String sector, Integer rank, Double price, Double prevClose, Double changePct,
               Double volume, String signal, Map<String, Object> admin) {}

    /** What a list's source says. {@code rows == null}: nothing usable; {@code failure} says why, or null when it is simply not finished. */
    record Outcome(List<Row> rows, Integer total, LocalDateTime at, boolean late, String failure) {
        static Outcome waiting() { return new Outcome(null, null, null, false, null); }
        static Outcome failed(String why) { return new Outcome(null, null, null, false, why); }
    }

    @PersistenceContext private EntityManager em;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate ownTx;
    private final StockTrackerService tracker;
    private final EligibleStockQualificationService eligible;
    private final MarketCalendarService calendar;
    private final ObjectMapper json;
    private final OwnLogicRecorder ownLogic;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "qualified-stocks");
        t.setDaemon(true);
        return t;
    });

    public QualifiedStocksRecorder(JdbcTemplate jdbc, PlatformTransactionManager txm, StockTrackerService tracker,
                                   EligibleStockQualificationService eligible, MarketCalendarService calendar, ObjectMapper json, OwnLogicRecorder ownLogic) {
        this.jdbc = jdbc;
        this.ownTx = new TransactionTemplate(txm);
        this.ownTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.tracker = tracker;
        this.eligible = eligible;
        this.calendar = calendar;
        this.json = json;
        this.ownLogic = ownLogic;
    }

    @PreDestroy
    void stop() { executor.shutdownNow(); }

    // ── When ─────────────────────────────────────────────────────────────────

    @Scheduled(cron = "25 * 9-19 * * MON-FRI", zone = "Asia/Kolkata")
    public void tick() {
        LocalDateTime now = LocalDateTime.now(DateUtil.IST);
        boolean due = due(now.toLocalTime());
        boolean morning = now.toLocalTime().isBefore(CUT_OFF) && now.getMinute() % 10 == 5;
        if (!due && !morning) return;
        if (!running.compareAndSet(false, true)) return;
        try {
            // Off the scheduler thread: the Eligible 0-5% run reads the whole universe.
            executor.submit(() -> {
                try {
                    if (due) { if (calendar.isTradingDay(now.toLocalDate())) { recordDay(now); ownLogic.recordDay(now); } }
                    else recordRebuiltLists(now.toLocalDate());
                } catch (Exception e) {
                    log.warn("[QualifiedStocks] {} failed: {}", due ? "Recording" : "Late lists", e.getMessage());
                } finally {
                    running.set(false);
                }
            });
        } catch (Exception e) {
            running.set(false);
        }
    }

    /** Every minute up to the deadline, then every five minutes into the evening. */
    static boolean due(LocalTime t) {
        if (t.isBefore(CUT_OFF) || !t.isBefore(LAST_TRY)) return false;
        return t.isBefore(DEADLINE) || t.getMinute() % 5 == 0;
    }

    void recordDay(LocalDateTime now) {
        LocalDate day = now.toLocalDate();
        for (long list : LISTS) {
            if (finished(day, list)) continue;
            Outcome o;
            try {
                o = list == ELIGIBLE ? eligibleList(day, now) : list == FNO ? fnoList(day) : rsiList(list, day);
            } catch (Exception e) {
                log.warn("[QualifiedStocks] List {} for {}: {}", list, day, e.getMessage());
                o = Outcome.failed("The list could not be read.");
            }
            if (o.rows() == null && o.failure() == null) {
                if (now.toLocalTime().isBefore(DEADLINE)) continue;          // its own job is still at work
                o = Outcome.failed("The 3:15 PM scan did not store a list.");
            }
            save(day, list, o);
        }
    }

    /** Lists missed on the day and worked out later (RSI 45 by Entry930Service, F&amp;O by FnoStochSellService); store those as LATE. */
    void recordRebuiltLists(LocalDate today) {
        List<LocalDate> days = jdbc.query("SELECT DISTINCT TO_DATE(trade_date,'YYYY-MM-DD') FROM volbreakout_shortlist "
            + "WHERE trade_date < ? AND trade_date >= ? AND trade_date >= (SELECT MIN(run_date)::text FROM qualified_runs)",
            (rs, i) -> rs.getDate(1).toLocalDate(), today.toString(), today.minusDays(10).toString());
        for (LocalDate day : days) for (long list : new long[]{STOCH, VOLUME}) {
            if (finished(day, list)) continue;
            Outcome o = rsiList(list, day);
            if (o.rows() != null) save(day, list, o);
        }
        for (LocalDate day : jdbc.query("SELECT signal_date FROM fno_stoch_sell_runs WHERE timeframe='60' AND rebuilt AND signal_date < ? "
                + "AND signal_date >= ? AND signal_date >= (SELECT MIN(run_date) FROM qualified_runs)",
                (rs, i) -> rs.getDate(1).toLocalDate(), Date.valueOf(today), Date.valueOf(today.minusDays(15)))) {
            if (finished(day, FNO)) continue;
            Outcome o = fnoList(day);
            if (o.rows() != null) save(day, FNO, o);
        }
    }

    private boolean finished(LocalDate day, long list) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM qualified_runs WHERE run_date=? AND list_id=? AND status<>'FAILED'",
            Integer.class, Date.valueOf(day), list);
        return n != null && n > 0;
    }

    // ── What each list held ──────────────────────────────────────────────────

    Outcome rsiList(long list, LocalDate day) {
        String strategy = list == STOCH ? StockTrackerService.STRATEGY_STOCH : StockTrackerService.STRATEGY_VOLUME;
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT * FROM volbreakout_shortlist WHERE user_id=? AND institution_id=? AND COALESCE(strategy_key,'STOCH')=? "
          + "AND trade_date=? ORDER BY rank, symbol", SYSTEM_USER, SYSTEM_INSTITUTE, strategy, day.toString());
        if (rows.isEmpty()) {
            // No row means nothing qualified only if the freeze says it ran on today's prices.
            StockTrackerService.FreezeResult f = tracker.lastFreeze(strategy);
            if (f == null || !day.toString().equals(f.day())) return Outcome.waiting();
            if (!f.success() || f.count() > 0) return Outcome.failed("The 3:15 PM list could not be stored.");
            if (!f.pricesAreCurrent()) return Outcome.failed("No live prices for this day at 3:15 PM.");
            return new Outcome(List.of(), 0, stamp(f.at(), day), isLate(stamp(f.at(), day), day), null);
        }
        if (rows.stream().anyMatch(r -> !day.toString().equals(str(r.get("price_as_of")))))
            return Outcome.failed("The stored prices are not from this day.");
        LocalDateTime at = stamp(str(rows.get(0).get("finalized_at")), day);
        List<Row> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Double price = num(r.get("close_price")), prev = num(r.get("previous_close"));
            out.add(new Row(str(r.get("symbol")), str(r.get("sector")), intOrNull(r.get("rank")), price, prev,
                change(price, prev), num(r.get("day_volume")), "BUY",
                pick(r, "base_price", "volume_ratio", "avg20_volume", "volume_sessions", "rsi14", "stoch_k", "stoch_d",
                    "stoch_k_prev", "stoch_d_prev", "atr_pct", "qualification_status", "data_complete")));
        }
        return new Outcome(out, intOrNull(rows.get(0).get("qualifying_count")), at, isLate(at, day), null);
    }

    Outcome fnoList(LocalDate day) {
        // The section opens on the one-hour Stoch RSI; that is the list kept.
        List<Map<String, Object>> runs = jdbc.queryForList("SELECT * FROM fno_stoch_sell_runs WHERE signal_date=? AND timeframe='60'", Date.valueOf(day));
        if (runs.isEmpty()) return Outcome.waiting();
        Map<String, Object> run = runs.get(0);
        boolean rebuilt = Boolean.TRUE.equals(run.get("rebuilt"));
        LocalDateTime cut = day.atTime(FNO_CUT), last = ((Timestamp) run.get("last_check_at")).toLocalDateTime();
        if (!rebuilt && last.isBefore(cut)) return Outcome.waiting();
        if (!(run.get("evaluated_count") instanceof Number n) || n.intValue() == 0) return Outcome.failed("No F&O stock could be checked on this day.");
        List<Row> out = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT * FROM fno_stoch_sell_signals WHERE signal_date=? AND timeframe='60' "
                + "AND signal_at < ? ORDER BY volume_ratio DESC, symbol", Date.valueOf(day), Timestamp.valueOf(cut))) {
            Double price = num(r.get("price")), prev = num(r.get("prev_close"));
            out.add(new Row(str(r.get("symbol")), str(r.get("sector")), out.size() + 1, price, prev, change(price, prev),
                num(r.get("volume")), "SELL",
                pick(r, "signal_at", "volume_ratio", "stoch_k", "stoch_d", "stoch_k_prev", "stoch_d_prev", "candle_start", "avg_volume_20", "prev_volume", "buildup", "fut_price_change_pct",
                    "fut_oi_change_pct", "vwap", "score", "score_label", "expiry_date", "strike", "option_type",
                    "premium", "lot_size", "open_interest")));
        }
        return new Outcome(out, out.size(), rebuilt ? last : cut, rebuilt, null);
    }

    @SuppressWarnings("unchecked")
    Outcome eligibleList(LocalDate day, LocalDateTime now) {
        Map<String, Object> q = eligible.qualify(SYSTEM_USER, SYSTEM_INSTITUTE, null);
        String bad = unusable(q, day, newestQuote(), now);
        if (bad != null) return Outcome.failed(bad);
        List<Row> out = new ArrayList<>();
        for (Object o : (List<Object>) q.getOrDefault("stocks", List.of())) {
            Map<String, Object> r = (Map<String, Object>) o;
            if (!"ELIGIBLE".equals(r.get("final_eligibility_status"))) continue;
            Double price = num(r.get("current_price")), prev = num(r.get("previous_close"));
            out.add(new Row(str(r.get("symbol")), str(r.get("sector")), intOrNull(r.get("rank")), price, prev,
                change(price, prev), num(r.get("volume")), "BUY",
                pick(r, "base_price", "return_pct", "volume_ratio", "avg_20d_volume", "rsi14", "current_month_return_pct",
                    "stoch_k", "stoch_d", "stoch_k_prev", "stoch_d_prev", "rs_55d", "stock_type")));
        }
        return new Outcome(out, out.size(), now.withNano(0), isLate(now, day), null);
    }

    /** Why this qualification cannot stand as the day's record; null when it can. */
    static String unusable(Map<String, Object> q, LocalDate day, LocalDateTime newestQuote, LocalDateTime now) {
        if (!day.toString().equals(str(q.get("qualification_date")))) return "No prices for this day.";
        if (Boolean.TRUE.equals(q.get("live_session")) && q.get("missing_day") != null)
            return "The daily prices of " + q.get("missing_day") + " are missing, so this day cannot be judged.";
        if (!(q.get("scanned") instanceof Number s) || s.intValue() == 0) return "No stock could be tested.";
        if (!Boolean.TRUE.equals(q.get("live_session"))) return null;        // the day's official closes are stored
        double quotes = q.get("live_quotes") instanceof Number n ? n.doubleValue() : 0;
        if (quotes < s.intValue() * MIN_QUOTE_COVERAGE)
            return "Live prices were received for only " + (int) quotes + " of " + s.intValue() + " stocks.";
        LocalDateTime needed = (now.toLocalTime().isAfter(CLOSE) ? day.atTime(CLOSE) : now).minusMinutes(MAX_QUOTE_AGE_MINUTES);
        if (newestQuote == null || newestQuote.isBefore(needed))
            return "Live prices had stopped" + (newestQuote == null ? "." : " at " + newestQuote.toLocalTime().withNano(0) + ".");
        return null;
    }

    private LocalDateTime newestQuote() {
        return stamp(jdbc.queryForObject("SELECT MAX(price_updated_at) FROM live_price_quotes", String.class), null);
    }

    // ── Storing ──────────────────────────────────────────────────────────────

    /** One list, one transaction. A finished day is never touched again; the database refuses it too. */
    int save(LocalDate day, long list, Outcome o) {
        Map<String, String> names = o.rows() == null || o.rows().isEmpty() ? Map.of()
            : EligibleStockQualificationService.stockNames(em, o.rows().stream().map(Row::symbol).toList());
        Integer stored = ownTx.execute(tx -> {
            boolean failed = o.rows() == null;
            int changed = jdbc.update("INSERT INTO qualified_runs(run_date,list_id,status,stored_count,qualified_total,note) VALUES (?,?,?,?,?,?) "
                + "ON CONFLICT (run_date,list_id) DO UPDATE SET status=EXCLUDED.status, recorded_at=now(), stored_count=EXCLUDED.stored_count, "
                + "qualified_total=EXCLUDED.qualified_total, note=EXCLUDED.note "
                + "WHERE qualified_runs.status='FAILED' AND (EXCLUDED.status<>'FAILED' OR qualified_runs.note IS DISTINCT FROM EXCLUDED.note)",
                Date.valueOf(day), list, failed ? "FAILED" : o.late() ? "LATE" : "DONE", failed ? 0 : o.rows().size(), o.total(), o.failure());
            if (changed == 0 || failed) {
                if (changed > 0) log.warn("[QualifiedStocks] List {} for {} not recorded: {}", list, day, o.failure());
                return 0;
            }
            OffsetDateTime at = o.at().atZone(DateUtil.IST).toOffsetDateTime();
            for (Row r : o.rows()) {
                jdbc.update("INSERT INTO qualified_stocks(qualified_date,qualified_at,symbol,stock_name,sector,source_type,logic_id,rank_no,"
                    + "price,prev_close,change_pct,volume,signal_label,admin_detail,origin) "
                    + "VALUES (?,?,?,?,?,'SYSTEM',?,?,?,?,?,?,?,CAST(? AS jsonb),?) ON CONFLICT DO NOTHING",
                    Date.valueOf(day), at, r.symbol(), names.get(r.symbol()), r.sector(), list, r.rank(),
                    r.price(), r.prevClose(), r.changePct(), r.volume(), r.signal(), toJson(r.admin()), o.late() ? "LATE" : "LIVE");
            }
            log.info("[QualifiedStocks] List {} for {}: {} stock(s) recorded{}.", list, day, o.rows().size(), o.late() ? " (late)" : "");
            return o.rows().size();
        });
        return stored == null ? 0 : stored;
    }

    // ── Small helpers ────────────────────────────────────────────────────────

    /** Judged after the market closed, or on a later day: the figures are not those of 3:15 PM. */
    static boolean isLate(LocalDateTime at, LocalDate day) { return at.isAfter(day.atTime(CLOSE)); }

    static Double change(Double price, Double prev) {
        return price == null || prev == null || prev <= 0 ? null : Math.round((price - prev) / prev * 10000.0) / 100.0;
    }

    private static LocalDateTime stamp(String s, LocalDate day) {
        try { return LocalDateTime.parse(s.replace('T', ' ').substring(0, 19), STAMP); }
        catch (RuntimeException e) { return day == null ? null : day.atTime(CUT_OFF); }
    }

    private static Map<String, Object> pick(Map<String, Object> from, String... keys) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String k : keys) {
            Object v = from.get(k);
            if (v != null) out.put(k, v instanceof Number || v instanceof Boolean ? v : String.valueOf(v));
        }
        return out;
    }

    private String toJson(Map<String, Object> m) {
        try { return json.writeValueAsString(m); } catch (Exception e) { throw new IllegalStateException(e); }
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }
    private static Double num(Object o) {
        return o instanceof Number n && Double.isFinite(n.doubleValue()) ? (Double) n.doubleValue() : null;
    }
    private static Integer intOrNull(Object o) { return o instanceof Number n ? (Integer) n.intValue() : null; }
}
