package com.traderakshak.service;

import com.traderakshak.broker.BrokerModels.ListedOption;
import com.traderakshak.broker.BrokerRole;
import com.traderakshak.broker.MarketDataProvider;
import com.traderakshak.service.support.NotificationCenterService;
import com.traderakshak.util.DateUtil;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.sql.Date;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Option Strike Price, daily store (V109). After each session it keeps the qualified option contracts of every
 * F&O stock: those of the far-month expiry (Feb 2027 while December trades) that traded that day, with premium,
 * OI, volume and lot size. The owner asked not to store every option, so a contract nobody traded is not kept.
 *
 * <p>For education: the rows describe what traded; nothing here suggests a trade.
 *
 * <p>The day's figures are final after the close, so the capture runs on a trading day from 15:40 IST. It is
 * polled every 10 minutes until it succeeds rather than fired once at a clock time, because a machine asleep at
 * that minute would otherwise lose the day. Super Admins are told once a day when it fails.
 */
@Slf4j
@Service
public class OptionDailyTradeService {

    static final LocalTime FROM = LocalTime.of(15, 40);
    static final int MAX_ATTEMPTS = 6;
    /** A run still going after this long is stopped and recorded as failed, so one hung call cannot block the day. */
    static final long LIMIT_MS = 20 * 60_000L;

    private final JdbcTemplate jdbc;
    private final OptionStrikeService options;
    private final MarketCalendarService calendar;
    @Autowired @Lazy private NotificationCenterService notices;

    /** The thread doing the capture now, or null. Each run gets its own thread (the default scheduler has only one). */
    private final AtomicReference<Thread> running = new AtomicReference<>();
    private volatile long startedMs;
    /** {@link #LIMIT_MS}; shortened in the tests. */
    long limitMs = LIMIT_MS;
    private volatile LocalDate runningDay;

    public OptionDailyTradeService(JdbcTemplate jdbc, OptionStrikeService options, MarketCalendarService calendar) {
        this.jdbc = jdbc;
        this.options = options;
        this.calendar = calendar;
    }

    @PreDestroy
    void stop() {
        Thread t = running.get();
        if (t != null) t.interrupt();
    }

    private void launch(LocalDate day, Long actorId) {
        Thread t = new Thread(() -> capture(day, actorId), "option-daily-trades");
        t.setDaemon(true);
        t.start();
    }

    /**
     * Ends a run that has gone on past {@link #LIMIT_MS}. Without this a call that never returns would keep the
     * run marked busy until a restart, and every later check would skip the day.
     */
    void watchdog() {
        Thread t = running.get();
        if (t == null || System.currentTimeMillis() - startedMs < limitMs || !running.compareAndSet(t, null)) return;
        t.interrupt();
        LocalDate day = runningDay;
        String why = "The capture did not finish within " + Math.max(1, limitMs / 60_000) + " minutes and was stopped.";
        log.warn("[OptionDaily] {} {}", day, why);
        jdbc.update("UPDATE option_daily_run SET status = 'FAILED', error = ?, finished_at = now() WHERE trade_date = ? AND status = 'RUNNING'", why, Date.valueOf(day));
        tellSuperAdmins(day, why);
    }

    /** The clock; replaced in the tests. */
    LocalDateTime now() { return LocalDateTime.now(DateUtil.IST); }


    // ── When to run ──────────────────────────────────────────────────────────

    /** Today's session, once it has closed; null on a holiday, before 15:40 and after midnight. */
    LocalDate dueDay(LocalDateTime t) {
        LocalDate d = t.toLocalDate();
        return calendar.isTradingDay(d) && !t.toLocalTime().isBefore(FROM) ? d : null;
    }

    @Scheduled(fixedDelay = 600_000, initialDelay = 180_000)
    public void poll() {
        try {
            watchdog();
            LocalDate day = dueDay(now());
            if (day == null || running.get() != null || !needsRun(day)) return;
            launch(day, null);
        } catch (Exception e) {
            log.warn("[OptionDaily] check failed: {}", e.getMessage());
        }
    }

    /** Not done yet, not stuck in a run that died with the process, and not given up for the day. */
    boolean needsRun(LocalDate day) {
        List<Map<String, Object>> r = jdbc.queryForList("SELECT status, attempts, started_at FROM option_daily_run WHERE trade_date = ?", Date.valueOf(day));
        if (r.isEmpty()) return true;
        String status = String.valueOf(r.get(0).get("status"));
        int attempts = ((Number) r.get(0).get("attempts")).intValue();
        if ("DONE".equals(status)) return false;
        if ("RUNNING".equals(status)) {
            Object started = r.get(0).get("started_at");
            return started instanceof java.sql.Timestamp ts && ts.toInstant().isBefore(java.time.Instant.now().minusSeconds(1800));
        }
        return attempts < MAX_ATTEMPTS;
    }

    /** Super Admin's "Save today now": today's session only, after the close. A done day is read again and updated. */
    public Map<String, Object> runNow(Long actorId) {
        LocalDateTime t = now();
        LocalDate day = dueDay(t);
        if (day == null) throw new OptionStrikeService.Refused(calendar.isTradingDay(t.toLocalDate())
            ? "The day's figures are final after the close. Save from 15:40 IST."
            : "Today is not a trading day, so there is nothing new to save.");
        if (running.get() != null) throw new OptionStrikeService.Refused("The capture is already running. Wait a minute and reload.");
        jdbc.update("UPDATE option_daily_run SET attempts = 0 WHERE trade_date = ? AND status <> 'RUNNING'", Date.valueOf(day));
        launch(day, actorId);
        return Map.of("trade_date", day.toString(), "started", true);
    }

    // ── The capture ──────────────────────────────────────────────────────────

    /** The far month: the third listed monthly expiry (Feb 2027 during December), or the farthest there is. */
    static LocalDate farMonth(List<LocalDate> expiries) {
        if (expiries == null || expiries.isEmpty()) return null;
        List<LocalDate> l = expiries.stream().sorted().toList();
        return l.get(Math.min(2, l.size() - 1));
    }

    /**
     * The far month is at least two calendar months ahead of the day (February during December, March once the
     * December contracts have expired). A nearer one means the expiry list was incomplete: when the broker cannot
     * answer, the expiries come from the last stock-list download, which may not list the newest month yet.
     */
    static boolean farEnough(LocalDate day, LocalDate expiry) {
        return expiry != null && !YearMonth.from(expiry).isBefore(YearMonth.from(day).plusMonths(2));
    }

    /** Which listed options qualify: a trade that day (volume above zero). */
    static List<ListedOption> qualified(List<ListedOption> listed) {
        return listed.stream().filter(o -> o.volume() != null && o.volume() > 0
            && ("CE".equals(o.optionType()) || "PE".equals(o.optionType()))).toList();
    }

    @SuppressWarnings("unchecked")
    public void capture(LocalDate day, Long actorId) {
        Thread me = Thread.currentThread();
        if (!running.compareAndSet(null, me)) return;
        startedMs = System.currentTimeMillis();
        runningDay = day;
        Date d = Date.valueOf(day);
        try {
            log.info("[OptionDaily] {}: capture started{}", day, actorId == null ? "" : " by user " + actorId);
            jdbc.update("INSERT INTO option_daily_run (trade_date, status, attempts, started_at) VALUES (?, 'RUNNING', 1, now()) "
                + "ON CONFLICT (trade_date) DO UPDATE SET status = 'RUNNING', attempts = option_daily_run.attempts + 1, started_at = now(), error = NULL", d);
            List<String> universe = options.universe();
            if (universe.isEmpty()) throw new OptionStrikeService.Refused("The list of F&O stocks is empty. Fetch the stock list on the Data page.");
            String probe = universe.contains("RELIANCE") ? "RELIANCE" : universe.get(0);
            List<LocalDate> expiries = ((List<String>) options.expiries(probe).getOrDefault("expiries", List.of())).stream().map(LocalDate::parse).toList();
            LocalDate expiry = farMonth(expiries);
            if (expiry == null) throw new OptionStrikeService.Refused("No option expiry is listed. Check on the Broker page that the broker login is active.");
            if (!farEnough(day, expiry)) throw new OptionStrikeService.Refused("The farthest expiry known is " + expiry + ", which is not the far month. "
                + "Check on the Broker page that the broker login is active, fetch the stock list on the Data page, then press Save today now.");
            log.info("[OptionDaily] {}: far month {}, asking the broker for {} stocks", day, expiry, universe.size());

            String[] by = new String[1];
            List<ListedOption> listed = options.call(BrokerRole.MARKET_DATA, MarketDataProvider.class, "option-daily-trades", (p, a) -> {
                List<ListedOption> l = p.listedOptions(a, universe, expiry);
                by[0] = p.displayName();
                return l;
            });
            log.info("[OptionDaily] {}: {} listed {} contracts", day, by[0], listed.size());
            if (listed.isEmpty()) throw new OptionStrikeService.Refused("The broker listed no option of the " + expiry + " expiry. Fetch the stock list on the Data page.");
            if (listed.stream().allMatch(o -> o.volume() == null)) throw new OptionStrikeService.Refused("The broker sent no volume for any option, so the day's trades cannot be told apart.");
            List<ListedOption> keep = qualified(listed);
            int saved = save(day, expiry, keep, by[0]);
            jdbc.update("UPDATE option_daily_run SET status = 'DONE', expiry = ?, stocks = ?, contracts_seen = ?, rows_saved = ?, error = NULL, finished_at = now() WHERE trade_date = ?",
                Date.valueOf(expiry), universe.size(), listed.size(), saved, d);
            log.info("[OptionDaily] {}: {} of {} {} contracts traded, {} stocks, via {}", day, saved, listed.size(), expiry, universe.size(), by[0]);
        } catch (Exception e) {
            String why = OptionStrikeService.words(e);
            log.warn("[OptionDaily] {} failed: {}", day, why);
            jdbc.update("UPDATE option_daily_run SET status = 'FAILED', error = ?, finished_at = now() WHERE trade_date = ?", cut(why, 1000), d);
            tellSuperAdmins(day, why);
        } finally {
            running.compareAndSet(me, null);
        }
    }

    /** One upsert per contract: a second run that day updates the same rows, never adds more. */
    public int save(LocalDate day, LocalDate expiry, List<ListedOption> keep, String broker) {
        if (keep.isEmpty()) return 0;
        Date d = Date.valueOf(day), e = Date.valueOf(expiry);
        String sql = "INSERT INTO option_daily_trade (trade_date, stock, expiry, strike, option_type, premium, oi, volume, lot_size, first_trade, broker, captured_at) "
            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NOT EXISTS (SELECT 1 FROM option_daily_trade p WHERE p.stock = ? AND p.expiry = ? AND p.strike = ? "
            + "AND p.option_type = ? AND p.trade_date < ?), ?, now()) "
            + "ON CONFLICT (trade_date, stock, expiry, strike, option_type) DO UPDATE SET premium = EXCLUDED.premium, oi = EXCLUDED.oi, "
            + "volume = EXCLUDED.volume, lot_size = EXCLUDED.lot_size, first_trade = EXCLUDED.first_trade, broker = EXCLUDED.broker, captured_at = now()";
        List<Object[]> args = new ArrayList<>();
        for (ListedOption o : keep) {
            java.math.BigDecimal strike = java.math.BigDecimal.valueOf(o.strike()).setScale(2, java.math.RoundingMode.HALF_UP);
            String stock = o.underlying().trim().toUpperCase(Locale.ROOT);
            args.add(new Object[]{ d, stock, e, strike, o.optionType(),
                o.ltp() == null ? null : java.math.BigDecimal.valueOf(o.ltp()).setScale(2, java.math.RoundingMode.HALF_UP),
                o.openInterest() == null ? null : Math.round(o.openInterest()), Math.round(o.volume()), o.lotSize(),
                stock, e, strike, o.optionType(), d, broker });
        }
        jdbc.batchUpdate(sql, args);
        return keep.size();
    }

    private void tellSuperAdmins(LocalDate day, String why) {
        try {
            List<Long> to = jdbc.queryForList("SELECT id FROM users WHERE status = 'active' AND role_code = 'SUPER_ADMIN' ORDER BY id LIMIT 20", Long.class);
            notices.notify(to, "DATA_OPTION_DAILY_FAILED", "Option Strike Price: " + day + " not saved",
                why + " It is tried again every 10 minutes until 23:59, up to " + MAX_ATTEMPTS + " times; a Super Admin can also press Save today now.",
                "/option-strikes", "option-daily:" + day);
        } catch (Exception e) {
            log.warn("[OptionDaily] could not notify: {}", e.getMessage());
        }
    }

    // ── Reading ──────────────────────────────────────────────────────────────

    /** Saved days, newest first, and the last runs with their outcome. */
    public Map<String, Object> dates() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("dates", jdbc.queryForList("SELECT to_char(trade_date, 'YYYY-MM-DD') AS date, COUNT(*) AS rows FROM option_daily_trade GROUP BY trade_date ORDER BY trade_date DESC LIMIT 400"));
        out.put("runs", jdbc.queryForList("SELECT to_char(trade_date, 'YYYY-MM-DD') AS date, status, to_char(expiry, 'YYYY-MM-DD') AS expiry, stocks, contracts_seen, rows_saved, attempts, error, "
            + "finished_at FROM option_daily_run ORDER BY trade_date DESC LIMIT 30"));
        out.put("running", running.get() != null);
        return out;
    }

    /** Every saved contract of one day, with the company name and that day's run. */
    public Map<String, Object> day(LocalDate date) {
        if (date == null) throw new OptionStrikeService.Refused("Choose a date.");
        Map<String, String> names = options.names();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT stock, to_char(expiry, 'YYYY-MM-DD') AS expiry, strike, option_type, premium, oi, volume, lot_size, first_trade "
            + "FROM option_daily_trade WHERE trade_date = ? ORDER BY stock, expiry, strike, option_type", Date.valueOf(date));
        for (Map<String, Object> r : rows) r.put("company", names.getOrDefault(String.valueOf(r.get("stock")), null));
        OptionStrategyPattern.label(rows);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("date", date.toString());
        out.put("rows", rows);
        out.put("run", jdbc.queryForList("SELECT status, to_char(expiry, 'YYYY-MM-DD') AS expiry, stocks, contracts_seen, rows_saved, attempts, error, finished_at "
            + "FROM option_daily_run WHERE trade_date = ?", Date.valueOf(date)).stream().findFirst().orElse(null));
        return out;
    }

    private static String cut(String s, int n) { return s == null || s.length() <= n ? s : s.substring(0, n); }
}
