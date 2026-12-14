package com.traderakshak.service;

import com.traderakshak.util.DateUtil;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The 09:30 entry for Yesterday Qualified Stocks (user's rule, 2026-12-08).
 *
 * <p>The five a strategy finalized at 15:15 are entered at 09:30 IST on the next working day
 * (weekends and the stored NSE holidays skipped) and exited at that day's close. Only hourly
 * candles are stored, so the 09:30 price cannot be read back later; this job reads it live, once,
 * and stores one value per stock: {@code entry_price_930} and the time it was read. No candles.
 *
 * <ul>
 *   <li><b>Capture</b>, every 30 s from {@code volbreakout.entry930.time} (09:30) for
 *       {@code window-minutes} (5) on a trading day: the last traded price from the selected
 *       Market Data broker for each finalized stock still without one. Source LTP_0930.</li>
 *   <li><b>Fallback / backfill</b>, every 2 minutes: any row whose window has passed without a
 *       capture gets the OPEN of its entry day's 09:15 hourly candle, flagged
 *       {@code entry_930_approx}. This is also what fills older rows from before this job
 *       existed. The 15:15 entry is never touched.</li>
 *   <li><b>Exit</b>, every 2 minutes once the entry day is past 15:30: the official daily close,
 *       else the day's last hourly close, else (on the day itself) the last traded price after
 *       the close. A stand-in is replaced by the official daily close when it arrives.</li>
 * </ul>
 *
 * <p>Polled rather than a single cron fire: a cron that is asleep at 09:30 never fires at all
 * (see the 08:10 job that lost four trading days), while a poll catches up on its next tick.
 * A capture that is genuinely missed - the machine was asleep through the whole window - falls
 * back to the approx price instead of reading a 10:40 price and calling it 09:30.
 */
@Service
public class Entry930Service {

    private static final Logger log = LoggerFactory.getLogger(Entry930Service.class);
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final long SETTLE_EVERY_MS = 2 * 60_000L;

    @PersistenceContext
    private EntityManager em;

    private final StockTrackerService tracker;
    private final TransactionTemplate tx;

    @Value("${volbreakout.entry930.enabled:true}")
    private boolean enabled = true;

    private volatile long lastSettleMs = 0;
    /** The trading day whose missed-freeze check is done; and when it last failed. */
    private volatile String freezeCheckedFor = null;
    private volatile long lastFreezeRepairMs = 0;
    private static final long FREEZE_REPAIR_RETRY_MS = 5 * 60_000L;
    private static final LocalTime YESTERDAY_SWITCH = LocalTime.of(9, 0);

    public Entry930Service(StockTrackerService tracker, PlatformTransactionManager tm) {
        this.tracker = tracker;
        this.tx = new TransactionTemplate(tm);
    }

    @Scheduled(fixedDelay = 30_000, initialDelay = 60_000)
    public void tick() {
        if (!enabled) return;
        LocalDate today = LocalDate.now(IST);
        LocalTime now = LocalTime.now(IST);
        // From 09:00 - when the previous session's five become "Yesterday Qualified Stocks" - make
        // sure that list is STORED. On 2026-12-08 the 15:15 freeze failed, the panel showed the
        // rebuilt list on 12-09, and this job found no stored row to price: Entry (9:30) stayed
        // empty all day. Once per day; retried every 5 minutes only while the rebuild fails.
        try {
            repairMissedFreeze(today, now);
        } catch (Exception e) {
            log.warn("[Entry930] Missed-freeze check failed: {}", e.getMessage());
        }
        try {
            if (tracker.isTradingDay(today) && !now.isBefore(tracker.entry930Time())
                    && now.isBefore(tracker.entry930WindowEnd())) {
                captureAt930(today.toString());
            }
        } catch (Exception e) {
            log.warn("[Entry930] 09:30 capture failed: {}", e.getMessage());
        }
        if (System.currentTimeMillis() - lastSettleMs >= SETTLE_EVERY_MS) {
            lastSettleMs = System.currentTimeMillis();
            try {
                settle(today.toString(), now);
            } catch (Exception e) {
                log.warn("[Entry930] Fallback/exit pass failed: {}", e.getMessage());
            }
        }
    }

    void repairMissedFreeze(LocalDate today, LocalTime now) {
        String key = today.toString();
        if (key.equals(freezeCheckedFor) || now.isBefore(YESTERDAY_SWITCH)) return;
        if (!tracker.isTradingDay(today)) { freezeCheckedFor = key; return; }
        if (System.currentTimeMillis() - lastFreezeRepairMs < FREEZE_REPAIR_RETRY_MS) return;
        lastFreezeRepairMs = System.currentTimeMillis();
        LocalDate prev = tracker.tradingDayBefore(today);
        int n = tracker.storeMissedFreezes(1L, 1L, prev.toString());
        if (n >= 0) {
            freezeCheckedFor = key;
            lastFreezeRepairMs = 0;
        }
    }

    /** Reads and stores the live price for every finalized stock whose entry day is today. */
    @SuppressWarnings("unchecked")
    public int captureAt930(String today) {
        int stored = 0;
        for (String strategy : tracker.entry930Strategies()) {
            List<Object[]> rows = em.createNativeQuery(
                    "SELECT id, symbol, trade_date FROM volbreakout_shortlist "
                  + "WHERE strategy_key = :s AND entry_price_930 IS NULL "
                  + "AND trade_date < :t AND trade_date >= :since")
                .setParameter("s", strategy).setParameter("t", today)
                .setParameter("since", LocalDate.parse(today).minusDays(20).toString())
                .getResultList();
            Map<Long, Object[]> due = new LinkedHashMap<>();
            List<String> symbols = new ArrayList<>();
            for (Object[] r : rows) {
                String td = String.valueOf(r[2]);
                if (!today.equals(tracker.nextTradingDayAfter(LocalDate.parse(td)))) continue;
                due.put(((Number) r[0]).longValue(), r);
                String sym = String.valueOf(r[1]);
                if (!symbols.contains(sym)) symbols.add(sym);
            }
            if (due.isEmpty()) continue;

            Map<String, Double> ltp = tracker.liveLtpForEntry(symbols, 1L, 1L);
            String at = DateUtil.now();
            List<String> missing = new ArrayList<>();
            int n = 0;
            for (Map.Entry<Long, Object[]> e : due.entrySet()) {
                String sym = String.valueOf(e.getValue()[1]);
                Double px = ltp.get(tracker.normalizeSymbol(sym));
                if (px == null || px <= 0) { missing.add(sym); continue; }
                Integer done = tx.execute(s -> em.createNativeQuery(
                        "UPDATE volbreakout_shortlist SET entry_date_930 = :ed, entry_price_930 = :p, "
                      + "entry_930_at = :at, entry_930_source = :src, entry_930_approx = FALSE, "
                      + "updated_at = :at WHERE id = :id AND entry_price_930 IS NULL")
                    .setParameter("ed", today).setParameter("p", Math.round(px * 100.0) / 100.0)
                    .setParameter("at", at).setParameter("src", StockTrackerService.ENTRY930_SOURCE_LTP)
                    .setParameter("id", e.getKey())
                    .executeUpdate());
                n += done == null ? 0 : done;
            }
            stored += n;
            log.info("[Entry930] {} entry captured | strategy={} | entry day={} | stored {} of {} "
                   + "at {}{}", tracker.entry930Time(), strategy, today, n, due.size(), at,
                missing.isEmpty() ? "" : " | no price yet for " + missing + " (retried until "
                    + tracker.entry930WindowEnd() + ", then the 09:15 hourly open, approx)");
        }
        return stored;
    }

    /** Approx entries for missed captures (and older rows), and exits for closed entry days. */
    @SuppressWarnings("unchecked")
    public void settle(String today, LocalTime now) {
        for (String strategy : tracker.entry930Strategies()) {
            // ── Entries: 09:15 hourly open where the 09:30 capture is missing
            List<Object> pendingDays = em.createNativeQuery(
                    "SELECT DISTINCT trade_date FROM volbreakout_shortlist WHERE strategy_key = :s "
                  + "AND entry_price_930 IS NULL AND trade_date <= :t")
                .setParameter("s", strategy).setParameter("t", today).getResultList();
            for (Object o : pendingDays) {
                String td = String.valueOf(o);
                String ed = tracker.nextTradingDayAfter(LocalDate.parse(td));
                if (StockTrackerService.entry930Phase(ed, today, now, tracker.entry930Time(),
                        tracker.entry930WindowEnd()) != StockTrackerService.Entry930Phase.DUE) continue;
                Integer n = tx.execute(s -> em.createNativeQuery("""
                        UPDATE volbreakout_shortlist v
                           SET entry_date_930 = :ed, entry_price_930 = c.open,
                               entry_930_at = replace(c.candle_time, 'T', ' '),
                               entry_930_source = :src, entry_930_approx = TRUE, updated_at = :now
                          FROM (SELECT DISTINCT ON (UPPER(symbol)) UPPER(symbol) AS sym, open, candle_time
                                  FROM broker_market_candles
                                 WHERE UPPER(COALESCE(candle_mode,'')) = 'INTRADAY'
                                   AND interval_minutes = 60 AND trade_date = :ed AND open > 0
                                   AND substr(replace(candle_time,' ','T'), 12, 5) = '09:15'
                                 ORDER BY UPPER(symbol), id DESC) c
                         WHERE v.strategy_key = :s AND v.trade_date = :td
                           AND v.entry_price_930 IS NULL AND UPPER(TRIM(v.symbol)) = c.sym
                        """)
                    .setParameter("ed", ed).setParameter("src", StockTrackerService.ENTRY930_SOURCE_APPROX)
                    .setParameter("now", DateUtil.now()).setParameter("s", strategy)
                    .setParameter("td", td).executeUpdate());
                if (n != null && n > 0) {
                    log.info("[Entry930] Approx entry (09:15 hourly open) | strategy={} | finalized {} "
                           + "| entry day {} | rows {}", strategy, td, ed, n);
                }
            }

            // ── Exits: the entry day's close, once that day has closed
            List<Object> exitDays = em.createNativeQuery(
                    "SELECT DISTINCT trade_date FROM volbreakout_shortlist WHERE strategy_key = :s "
                  + "AND trade_date <= :t AND (exit_price IS NULL OR exit_price <= 0 "
                  + "OR COALESCE(exit_price_source,'') NOT LIKE 'DAILY_CLOSE%')")
                .setParameter("s", strategy).setParameter("t", today).getResultList();
            for (Object o : exitDays) {
                String td = String.valueOf(o);
                String ed = tracker.nextTradingDayAfter(LocalDate.parse(td));
                if (!StockTrackerService.exitDue(ed, today, now)) continue;
                settleExits(strategy, td, ed, today);
            }
        }
    }

    /** Daily close, else last hourly close, else (on the day) the LTP after 15:30. */
    @SuppressWarnings("unchecked")
    private void settleExits(String strategy, String td, String ed, String today) {
        String now = DateUtil.now();
        // return_pct keeps its old meaning - the 15:15 entry to this close - for older readers.
        String ret15 = "CASE WHEN v.entry_price > 0 THEN ROUND((((c.px - v.entry_price) / "
                     + "v.entry_price) * 100)::numeric, 2) END";
        Integer daily = tx.execute(s -> em.createNativeQuery(
                "UPDATE volbreakout_shortlist v SET exit_date = :ed, exit_price = c.px, "
              + "exit_price_source = 'DAILY_CLOSE:' || :ed, return_pct = " + ret15 + ", updated_at = :now "
              + "FROM (SELECT DISTINCT ON (UPPER(symbol)) UPPER(symbol) AS sym, close AS px "
              + "        FROM broker_market_candles WHERE UPPER(COALESCE(candle_mode,'')) = 'DAILY' "
              + "         AND trade_date = :ed AND close > 0 ORDER BY UPPER(symbol), id DESC) c "
              + "WHERE v.strategy_key = :s AND v.trade_date = :td AND UPPER(TRIM(v.symbol)) = c.sym "
              + "AND (v.exit_price IS NULL OR v.exit_price <= 0 OR (v.exit_date = :ed "
              + "     AND COALESCE(v.exit_price_source,'') NOT LIKE 'DAILY_CLOSE%'))")
            .setParameter("ed", ed).setParameter("now", now).setParameter("s", strategy)
            .setParameter("td", td).executeUpdate());
        Integer hourly = tx.execute(s -> em.createNativeQuery(
                "UPDATE volbreakout_shortlist v SET exit_date = :ed, exit_price = c.px, "
              + "exit_price_source = 'HOURLY_LAST_CLOSE:' || :ed, return_pct = " + ret15 + ", updated_at = :now "
              + "FROM (SELECT DISTINCT ON (UPPER(symbol)) UPPER(symbol) AS sym, close AS px "
              + "        FROM broker_market_candles WHERE UPPER(COALESCE(candle_mode,'')) = 'INTRADAY' "
              + "         AND interval_minutes = 60 AND trade_date = :ed AND close > 0 "
              + "       ORDER BY UPPER(symbol), candle_time DESC, id DESC) c "
              + "WHERE v.strategy_key = :s AND v.trade_date = :td AND UPPER(TRIM(v.symbol)) = c.sym "
              + "AND (v.exit_price IS NULL OR v.exit_price <= 0)")
            .setParameter("ed", ed).setParameter("now", now).setParameter("s", strategy)
            .setParameter("td", td).executeUpdate());
        int ltpN = 0;
        if (ed.equals(today)) {
            List<Object[]> open = em.createNativeQuery(
                    "SELECT id, symbol, entry_price FROM volbreakout_shortlist WHERE strategy_key = :s "
                  + "AND trade_date = :td AND (exit_price IS NULL OR exit_price <= 0)")
                .setParameter("s", strategy).setParameter("td", td).getResultList();
            if (!open.isEmpty()) {
                List<String> syms = open.stream().map(r -> String.valueOf(r[1])).distinct().toList();
                Map<String, Double> ltp = tracker.liveLtpForEntry(syms, 1L, 1L);
                for (Object[] r : open) {
                    Double px = ltp.get(tracker.normalizeSymbol(String.valueOf(r[1])));
                    if (px == null || px <= 0) continue;
                    Integer n = tx.execute(s -> em.createNativeQuery(
                            "UPDATE volbreakout_shortlist SET exit_date = :ed, exit_price = :p, "
                          + "exit_price_source = 'LTP_1530:' || :ed, return_pct = CASE WHEN entry_price > 0 "
                          + "THEN ROUND((((CAST(:p AS double precision) - entry_price) / entry_price) * 100)::numeric, 2) END, "
                          + "updated_at = :now "
                          + "WHERE id = :id AND (exit_price IS NULL OR exit_price <= 0)")
                        .setParameter("ed", ed).setParameter("p", Math.round(px * 100.0) / 100.0)
                        .setParameter("now", now).setParameter("id", ((Number) r[0]).longValue())
                        .executeUpdate());
                    ltpN += n == null ? 0 : n;
                }
            }
        }
        int total = (daily == null ? 0 : daily) + (hourly == null ? 0 : hourly) + ltpN;
        if (total > 0) {
            log.info("[Entry930] Exit stored | strategy={} | finalized {} | exit day {} | daily close {} "
                   + "| last hourly close {} | LTP after close {}", strategy, td, ed, daily, hourly, ltpN);
        }
    }
}
