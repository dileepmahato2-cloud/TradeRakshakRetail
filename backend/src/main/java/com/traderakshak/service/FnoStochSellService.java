package com.traderakshak.service;

import com.traderakshak.broker.BrokerAccounts;
import com.traderakshak.broker.BrokerModels;
import com.traderakshak.broker.BrokerRole;
import com.traderakshak.broker.HistoricalDataProvider;
import com.traderakshak.service.FnoStochSellRules.Bar;
import com.traderakshak.service.FnoStochSellRules.Reading;
import com.traderakshak.service.FnoStochSellRules.Result;
import com.traderakshak.service.FnoStochSellRules.Timeframe;
import com.traderakshak.service.FnoVolumeSellService.Candidate;
import com.traderakshak.util.DateUtil;
import jakarta.annotation.PreDestroy;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * F&amp;O Volume Sell Signals, the one list of the section: the three volume and price conditions
 * {@link FnoVolumeSellService} judges, then Stochastic RSI %K and %D both above 80, of
 * {@link FnoStochSellRules}. Only NSE F&amp;O stocks are scanned, stored or shown.
 *
 * <p><b>When.</b> Once a minute on a trading day, 09:15 to 16:00, on its own thread. Price and
 * volume are live; the Stochastic RSI is read only on candles that have closed. A page request never scans
 * and never calls a broker: it shows the last check and the stored signals.
 *
 * <p><b>Candles.</b> Only the stocks that pass conditions 1-3 need candles, so the Backfill broker is
 * asked for a few dozen one-hour series an hour, not for the whole segment. Its official candles are
 * preferred; the application's own stored ones are used when it cannot answer, and only if no bar
 * is missing. A stock whose candles are late, short or broken is not judged and is counted as such.
 *
 * <p><b>Stored.</b> A stock's first signal of the day per candle width; its price, volume and
 * indicator values are never updated. The option columns and the score follow within minutes, as
 * the chain and the futures quote arrive, and are then closed.
 *
 * <p><b>Days the application did not check.</b> {@link #rebuildMissing} works them out afterwards
 * from that day's candles and marks them as such, so a closed market shows the last trading day
 * even when the application was off during it. Stored one-hour history usually lacks the 15:15
 * candle; the few stocks that need it are then read from the Backfill broker.
 */
@Slf4j
@Service
public class FnoStochSellService {

    static final LocalTime FIRST_CHECK = FnoStochSellRules.OPEN;
    /** Late enough for the closing candle (15:30) and the stored daily candle (15:40). */
    static final LocalTime LAST_CHECK = LocalTime.of(16, 0);
    /** 50 calendar days is over 200 one-hour candles, and inside the 90 days one request may span. */
    static final int HOUR_HISTORY_DAYS = 50;
    static final int DAILY_HISTORY_DAYS = 460;
    static final int FETCHES_PER_PASS = 40;
    static final int GIVE_UP_AFTER_FAILURES = 3;
    static final long RETRY_AFTER_FAILURE_MS = 3 * 60_000L;
    /** 1: %K crossed below %D with both above 80. 2: both above 80 (2026-12-14). A day kept under 1 is worked out again. */
    static final int RULE = 2;
    static final String STORED = "STORED";
    static final String REBUILT = "REBUILT";
    /** Past trading days kept complete by {@link #rebuildMissing}. */
    static final int REBUILD_DAYS = 10;
    static final long REBUILD_RETRY_MS = 30 * 60_000L;
    /** As long as one request may be, so the oldest of those days still has a settled RSI before it. */
    static final int PAST_HOUR_HISTORY_DAYS = 85;
    /** Candles for fewer of the F&amp;O stocks than this cannot say "nothing qualified" for the day. */
    static final double REBUILD_MIN_COVERAGE = 0.8;
    /** After this long without a chain or a futures quote, a signal's extra columns are closed as they are. */
    static final int DETAILS_MINUTES = 20;
    static final LocalTime DETAILS_UNTIL = LocalTime.of(15, 31);

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    @PersistenceContext
    private EntityManager em;

    private final FnoVolumeSellService volumeSell;
    private final MarketCalendarService calendar;
    private final BrokerAccounts accounts;
    private final TechnicalIndicatorEngine engine;
    private final TransactionTemplate tx;
    private final FnoSellEnrichmentService layer;

    private record Series(List<Bar> bars, String source) {}
    private final Map<String, Series> hourCache = new ConcurrentHashMap<>();
    private final Map<String, Long> lastFailure = new ConcurrentHashMap<>();

    /** One stock that meets all four conditions at a check. */
    record Signal(Candidate c, Reading r, String source) {}

    /** What one check found for one candle width. */
    static final class Check {
        final List<Signal> signals = new ArrayList<>();
        /** Why each unjudged stock was not judged: reason to symbols. */
        final Map<String, List<String>> notJudged = new TreeMap<>();
        int judged;
    }

    private record Snapshot(LocalDate day, LocalDateTime at, int universe, int evaluated, int volumePrice,
                            Map<String, BrokerModels.Quote> quotes, Map<Timeframe, Check> checks, List<String> notes) {}
    private volatile Snapshot latest;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "fno-stoch-sell");
        t.setDaemon(true);
        return t;
    });

    public FnoStochSellService(FnoVolumeSellService volumeSell, MarketCalendarService calendar, BrokerAccounts accounts,
                               TechnicalIndicatorEngine engine, TransactionTemplate tx, FnoSellEnrichmentService layer) {
        this.volumeSell = volumeSell;
        this.calendar = calendar;
        this.accounts = accounts;
        this.engine = engine;
        this.tx = tx;
        this.layer = layer;
    }

    @PreDestroy
    void stop() { executor.shutdownNow(); }

    // ── The check, every minute ──────────────────────────────────────────────

    @Scheduled(fixedDelay = 60_000, initialDelay = 90_000)
    public void checkIfDue() {
        LocalDateTime now = LocalDateTime.now(DateUtil.IST);
        if (!calendar.isTradingDay(now.toLocalDate())) return;
        if (now.toLocalTime().isBefore(FIRST_CHECK) || !now.toLocalTime().isBefore(LAST_CHECK)) return;
        if (!running.compareAndSet(false, true)) return;
        try {
            executor.submit(() -> {
                try {
                    check(now);
                } catch (Exception e) {
                    log.warn("[FnoStochSell] Check at {} failed: {}", now.toLocalTime().withNano(0), e.getMessage());
                } finally {
                    running.set(false);
                }
            });
        } catch (Exception e) {
            running.set(false);
        }
    }

    void check(LocalDateTime now) {
        LocalDate today = now.toLocalDate();
        FnoVolumeSellService.Scan scan = tx.execute(s -> volumeSell.scan(today));
        if (scan == null) return;
        Map<Timeframe, Check> checks = new EnumMap<>(Timeframe.class);
        for (Timeframe tf : Timeframe.values()) {
            Map<String, Result> results = new LinkedHashMap<>();
            Map<String, String> sources = new HashMap<>();
            readAll(tf, scan.candidates, now, results, sources);
            checks.put(tf, judge(scan.candidates, results, sources, scan.priceSteps));
        }
        record(today, now, scan, checks);
        try {
            followUp(today, now, scan.quotes);
        } catch (Exception e) {
            log.warn("[FnoStochSell] Option and score columns not stored at {}: {}", now.toLocalTime().withNano(0), e.getMessage());
        }
        latest = new Snapshot(today, now.withNano(0), scan.universe, scan.evaluated, scan.candidates.size(),
            Map.copyOf(scan.quotes), checks, List.copyOf(scan.notes));
    }

    /** Condition 4 on stocks that already meet 1-3. Highest volume ratio first, each stock once. */
    static Check judge(List<Candidate> candidates, Map<String, Result> results, Map<String, String> sources,
                       Set<String> priceSteps) {
        Check out = new Check();
        Set<String> seen = new HashSet<>();
        for (Candidate c : candidates) {
            if (!seen.add(c.symbol())) continue;
            Result r = priceSteps.contains(c.symbol())
                ? Result.none("price step that looks like a split or bonus") : results.get(c.symbol());
            if (r == null || r.reading() == null) {
                out.notJudged.computeIfAbsent(r == null ? "no candles" : r.reason(), k -> new ArrayList<>()).add(c.symbol());
                continue;
            }
            out.judged++;
            if (r.reading().qualifies()) out.signals.add(new Signal(c, r.reading(), sources.getOrDefault(c.symbol(), STORED)));
        }
        out.signals.sort(Comparator.comparingDouble((Signal s) -> s.c().relativeVolume()).reversed()
            .thenComparing(s -> s.c().symbol()));
        return out;
    }

    private void readAll(Timeframe tf, List<Candidate> candidates, LocalDateTime now, Map<String, Result> results,
                         Map<String, String> sources) {
        if (candidates.isEmpty()) return;
        List<String> symbols = candidates.stream().map(Candidate::symbol).distinct().toList();
        if (tf == Timeframe.DAILY) {
            Map<String, List<Bar>> stored = storedBars(tf, symbols, now.toLocalDate());
            LocalDate previous = FnoStochSellRules.previousTradingDay(now.toLocalDate(), calendar::isTradingDay);
            for (String s : symbols) {
                List<Bar> bars = stored.getOrDefault(s, List.of());
                Result r = FnoStochSellRules.read(engine, bars, tf, now, null, true, calendar::isTradingDay);
                // Today's daily candle is stored some minutes after the close; until then the
                // newest completed one has to be the previous session's, not an older day's.
                if (r.reading() != null && r.reading().candleStart().toLocalDate().isBefore(previous))
                    r = Result.none("latest completed candle not available yet");
                results.put(s, r);
            }
            return;
        }
        LocalDateTime newest = FnoStochSellRules.newestHour(now, calendar::isTradingDay);
        List<String> needStored = new ArrayList<>();
        int fetched = 0, failures = 0;
        for (String s : symbols) {
            Series cached = hourCache.get(s);
            Result r = cached == null ? null
                : FnoStochSellRules.read(engine, cached.bars(), tf, now, newest, false, calendar::isTradingDay);
            boolean late = cached != null && r.reading() == null && !hasBar(cached.bars(), newest);
            if (cached == null || late) {
                long failed = lastFailure.getOrDefault(s, 0L);
                if (fetched < FETCHES_PER_PASS && failures < GIVE_UP_AFTER_FAILURES
                        && System.currentTimeMillis() - failed > RETRY_AFTER_FAILURE_MS) {
                    fetched++;
                    Series fresh = brokerHours(s, now);
                    if (fresh == null) {
                        failures++;
                    } else {
                        failures = 0;
                        hourCache.put(s, fresh);
                        r = FnoStochSellRules.read(engine, fresh.bars(), tf, now, newest, false, calendar::isTradingDay);
                        if (!hasBar(fresh.bars(), newest)) lastFailure.put(s, System.currentTimeMillis());
                    }
                }
            }
            if (r != null && r.reading() != null) {
                results.put(s, r);
                sources.put(s, hourCache.get(s).source());
            } else {
                if (r != null) results.put(s, r);
                needStored.add(s);
            }
        }
        if (needStored.isEmpty()) return;
        Map<String, List<Bar>> stored = storedBars(tf, needStored, now.toLocalDate());
        for (String s : needStored) {
            Result r = FnoStochSellRules.read(engine, stored.getOrDefault(s, List.of()), tf, now, newest, true, calendar::isTradingDay);
            if (r.reading() != null || results.get(s) == null) results.put(s, r);
        }
    }

    private static boolean hasBar(List<Bar> bars, LocalDateTime start) {
        for (int i = bars.size() - 1; i >= 0; i--) if (bars.get(i).start().equals(start)) return true;
        return false;
    }

    private Series brokerHours(String symbol, LocalDateTime now) {
        Official o = officialHours(symbol, now, HOUR_HISTORY_DAYS);
        return o == null ? null : new Series(o.bars(), o.source());
    }

    private record Official(List<Bar> bars, Map<LocalDateTime, double[]> priceVolume, String source) {}

    /** One-hour candles from the Backfill broker, with its failover order; null when none could answer. */
    private Official officialHours(String symbol, LocalDateTime now, int days) {
        LocalDate today = now.toLocalDate();
        if (!calendar.isAutomationWindowOpen()) return null;
        try {
            final String[] servedBy = new String[1];
            List<BrokerModels.Candle> candles = accounts.registry().call(BrokerAccounts.SYSTEM_USER_ID, BrokerRole.BACKFILL,
                HistoricalDataProvider.class, "fno-stoch-sell-hourly", p -> {
                    var account = accounts.active(BrokerAccounts.SYSTEM_USER_ID, p.key());
                    if (account == null) throw new BrokerModels.BrokerException("CANDLES-LOGIN",
                        "No usable " + p.displayName() + " login (token missing or expired).");
                    List<BrokerModels.Candle> c = p.candles(account, new BrokerModels.CandleRequest(symbol,
                        BrokerModels.Interval.HOUR_1, today.minusDays(days), today, null, "NSE_EQ"));
                    if (c == null || c.isEmpty())
                        throw new BrokerModels.BrokerException("CANDLES-EMPTY", p.displayName() + " returned no candles for " + symbol + ".");
                    servedBy[0] = p.key();
                    return c;
                });
            List<Bar> bars = new ArrayList<>(candles.size());
            Map<LocalDateTime, double[]> priceVolume = new HashMap<>();
            for (BrokerModels.Candle c : candles) {
                LocalDateTime t = parseTime(c.time());
                if (t == null) continue;
                bars.add(new Bar(t, c.close()));
                priceVolume.put(t, new double[]{c.close(), c.volume()});
            }
            // The broker's last candle is usually still forming. Cached as it is, its half-way close
            // would pass for the final one as soon as the hour is over; so only finished ones are kept.
            return new Official(FnoStochSellRules.completed(bars, Timeframe.HOUR, now), priceVolume, servedBy[0]);
        } catch (Exception e) {
            lastFailure.put(symbol, System.currentTimeMillis());
            log.debug("[FnoStochSell] Hourly candles for {} unavailable: {}", symbol, e.getMessage());
            return null;
        }
    }

    /** The application's own candles. */
    @SuppressWarnings("unchecked")
    Map<String, List<Bar>> storedBars(Timeframe tf, List<String> symbols, LocalDate today) {
        Map<String, List<Bar>> out = new HashMap<>();
        if (symbols.isEmpty()) return out;
        boolean daily = tf == Timeframe.DAILY;
        String at = daily ? "trade_date" : "candle_time";
        List<Object[]> rows = tx.execute(s -> em.createNativeQuery(
            "SELECT DISTINCT ON (UPPER(TRIM(symbol)), " + at + ") UPPER(TRIM(symbol)), " + at + ", close "
          + "FROM broker_market_candles WHERE UPPER(COALESCE(candle_mode,'')) = '" + (daily ? "DAILY" : "INTRADAY") + "' "
          + (daily ? "" : "AND interval_minutes = 60 ")
          + "AND close > 0 AND trade_date >= :f AND trade_date <= :t AND UPPER(TRIM(symbol)) IN (:s) "
          + "ORDER BY UPPER(TRIM(symbol)), " + at + ", updated_at DESC NULLS LAST")
            .setParameter("f", today.minusDays(daily ? DAILY_HISTORY_DAYS : HOUR_HISTORY_DAYS).toString())
            .setParameter("t", today.toString()).setParameter("s", symbols).getResultList());
        if (rows == null) return out;
        for (Object[] r : rows) {
            String v = String.valueOf(r[1]);
            LocalDateTime t = daily && v.length() >= 10 ? parseTime(v.substring(0, 10) + "T09:15:00") : parseTime(v);
            if (t != null && r[2] instanceof Number n)
                out.computeIfAbsent(String.valueOf(r[0]), k -> new ArrayList<>()).add(new Bar(t, n.doubleValue()));
        }
        return out;
    }

    static LocalDateTime parseTime(String v) {
        try {
            return LocalDateTime.parse(v.trim().replace(' ', 'T').substring(0, 19));
        } catch (Exception e) {
            try { return LocalDateTime.parse(v.trim().replace(' ', 'T')); } catch (Exception ignored) { return null; }
        }
    }

    // ── Storing ──────────────────────────────────────────────────────────────

    void record(LocalDate today, LocalDateTime now, FnoVolumeSellService.Scan scan, Map<Timeframe, Check> checks) {
        List<String> signalled = checks.values().stream().flatMap(c -> c.signals.stream()).map(s -> s.c().symbol()).distinct().toList();
        Map<String, String> names = companyNames(signalled);
        Timestamp at = Timestamp.valueOf(now.withNano(0));
        tx.executeWithoutResult(status -> checks.forEach((tf, check) -> {
            em.createNativeQuery(
                "INSERT INTO fno_stoch_sell_runs(signal_date,timeframe,first_check_at,last_check_at,checks,universe_count,"
              + "evaluated_count,volume_price,stoch_judged,note,rule) VALUES (?1,?2,?3,?3,1,?4,?5,?6,?7,?8," + RULE + ") "
              + "ON CONFLICT (signal_date,timeframe) DO UPDATE SET last_check_at=EXCLUDED.last_check_at, "
              + "checks=fno_stoch_sell_runs.checks+1, universe_count=EXCLUDED.universe_count, evaluated_count=EXCLUDED.evaluated_count, "
              + "volume_price=EXCLUDED.volume_price, stoch_judged=EXCLUDED.stoch_judged, note=EXCLUDED.note, rule=EXCLUDED.rule, rebuilt=FALSE")
                .setParameter(1, Date.valueOf(today)).setParameter(2, tf.key).setParameter(3, at)
                .setParameter(4, scan.universe).setParameter(5, scan.evaluated).setParameter(6, scan.candidates.size())
                .setParameter(7, check.judged).setParameter(8, String.join(" ", notes(scan.notes, check)))
                .executeUpdate();
            for (Signal s : check.signals) {
                int added = insertSignal(today, tf, s, names, at);
                if (added > 0) log.info("[FnoStochSell] {} {} at {}: price {} < {}, volume ratio {}, %K {} and %D {} above 80.",
                    tf.label, s.c().symbol(), now.toLocalTime().withNano(0), s.c().price(), s.c().prevClose(), s.c().relativeVolume(),
                    round2(s.r().k()), round2(s.r().d()));
            }
        }));
    }

    private int insertSignal(LocalDate day, Timeframe tf, Signal s, Map<String, String> names, Timestamp at) {
        return em.createNativeQuery(
            "INSERT INTO fno_stoch_sell_signals(signal_date,timeframe,symbol,company_name,sector,signal_at,price,prev_close,volume,"
          + "avg_volume_20,prev_volume,volume_ratio,stoch_k,stoch_d,stoch_k_prev,stoch_d_prev,candle_start,candle_end,"
          + "candle_source,quote_time) VALUES (?1,?2,?3,?4,?20,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15,?16,?17,?18,?19) "
          + "ON CONFLICT (signal_date,timeframe,symbol) DO NOTHING")
            .setParameter(1, Date.valueOf(day)).setParameter(2, tf.key).setParameter(3, s.c().symbol())
            .setParameter(4, names.getOrDefault(s.c().symbol(), s.c().symbol())).setParameter(5, at)
            .setParameter(6, s.c().price()).setParameter(7, s.c().prevClose()).setParameter(8, s.c().volume())
            .setParameter(9, s.c().avgVolume20()).setParameter(10, s.c().prevVolume()).setParameter(11, s.c().relativeVolume())
            .setParameter(12, s.r().k()).setParameter(13, s.r().d()).setParameter(14, s.r().kPrev()).setParameter(15, s.r().dPrev())
            .setParameter(16, Timestamp.valueOf(s.r().candleStart())).setParameter(17, Timestamp.valueOf(s.r().candleEnd()))
            .setParameter(18, s.source()).setParameter(19, s.c().quoteTime() == null ? "" : s.c().quoteTime())
            .setParameter(20, s.c().sector() == null ? "" : s.c().sector())
            .executeUpdate();
    }

    /** Today's signals get their option chain and quotes read, and their extra columns stored while those arrive. */
    @SuppressWarnings("unchecked")
    void followUp(LocalDate today, LocalDateTime now, Map<String, BrokerModels.Quote> quotes) {
        List<Object[]> rows = tx.execute(s -> em.createNativeQuery(
            "SELECT id, symbol, sector, price, prev_close, volume, prev_volume, avg_volume_20, "
          + "to_char(signal_at,'YYYY-MM-DD HH24:MI:SS'), details_final "
          + "FROM fno_stoch_sell_signals WHERE signal_date = ?1 ORDER BY volume_ratio DESC, symbol")
            .setParameter(1, Date.valueOf(today)).getResultList());
        if (rows == null || rows.isEmpty()) return;
        Map<String, Candidate> current = new LinkedHashMap<>();
        for (Object[] r : rows) current.putIfAbsent(String.valueOf(r[1]), candidate(r, quotes.get(String.valueOf(r[1]))));
        layer.observe(today, current.keySet(), now.toLocalTime());
        volumeSell.watch(today, new ArrayList<>(current.values()));
        if (!now.toLocalTime().isBefore(DETAILS_UNTIL)) return;
        List<Object[]> open = rows.stream().filter(r -> !Boolean.TRUE.equals(r[9])).toList();
        if (open.isEmpty()) return;
        tx.executeWithoutResult(s -> {
            List<Map<String, Object>> described = volumeSell.describe(today, now, open.stream().map(r -> candidate(r, null)).toList());
            for (int i = 0; i < described.size(); i++) {
                Map<String, Object> d = described.get(i);
                LocalDateTime signalAt = parseTime(String.valueOf(open.get(i)[8]));
                boolean complete = d.get("premium") != null && d.get("buildup") != null && !"UNKNOWN".equals(d.get("buildup"));
                layer.persist(((Number) open.get(i)[0]).longValue(), d,
                    complete || signalAt != null && signalAt.plusMinutes(DETAILS_MINUTES).isBefore(now));
            }
        });
    }

    /** [id, symbol, sector, price, prev_close, volume, prev_volume, avg_volume_20 ...], on the live quote when one is given. */
    private static Candidate candidate(Object[] r, BrokerModels.Quote q) {
        double price = q != null ? q.ltp() : num(r[3]), prev = num(r[4]), volume = q != null ? q.volume() : num(r[5]), avg = num(r[7]);
        String sector = r[2] == null || String.valueOf(r[2]).isBlank() ? null : String.valueOf(r[2]);
        return new Candidate(String.valueOf(r[1]), sector, price, prev, prev > 0 ? round2((price - prev) / prev * 100) : 0,
            volume, num(r[6]), avg, avg > 0 ? round2(volume / avg) : 0, q == null ? null : q.updatedAt());
    }

    // ── Days not checked live ────────────────────────────────────────────────

    /** Why a day could not be worked out, by "day|timeframe", and when that was last tried. */
    private record Attempt(long at, String problem) {}
    private final Map<String, Attempt> attempts = new ConcurrentHashMap<>();

    /** New daily candles can complete a day that could not be worked out before. */
    @EventListener
    public void onDailyCandlesChanged(DhanHistoricalBackfillService.DailyCandlesChangedEvent e) { attempts.clear(); }

    /** Off in the test settings: a test started on a real database must not store anything in it. */
    @Value("${fno.rebuild.enabled:true}")
    private boolean rebuildEnabled = true;

    @Scheduled(fixedDelay = 60_000, initialDelay = 30_000)
    public void rebuildMissing() {
        if (!rebuildEnabled) return;
        LocalDateTime now = LocalDateTime.now(DateUtil.IST);
        boolean marketHours = calendar.isTradingDay(now.toLocalDate())
            && !now.toLocalTime().isBefore(FIRST_CHECK) && now.toLocalTime().isBefore(LAST_CHECK);
        if (marketHours || !running.compareAndSet(false, true)) return;
        try {
            executor.submit(() -> {
                try {
                    rebuildMissing(now);
                } catch (Exception e) {
                    log.warn("[FnoStochSell] Past days not completed: {}", e.getMessage());
                } finally {
                    running.set(false);
                }
            });
        } catch (Exception e) {
            running.set(false);
        }
    }

    /** One pass's broker candles: one request per stock serves all its days and both candle widths. */
    private final Map<String, Optional<Official>> pastHours = new HashMap<>();
    private int pastFailures;

    /** {@link #officialHours} for past days; the broker is left alone after a few failures in a row. */
    private Official pastHours(String symbol, LocalDateTime now) {
        return pastHours.computeIfAbsent(symbol, s -> {
            if (pastFailures >= GIVE_UP_AFTER_FAILURES) return Optional.empty();
            Official o = officialHours(s, now, PAST_HOUR_HISTORY_DAYS);
            pastFailures = o == null ? pastFailures + 1 : 0;
            return Optional.ofNullable(o);
        }).orElse(null);
    }

    void rebuildMissing(LocalDateTime now) {
        pastHours.clear();
        pastFailures = 0;
        LocalDate day = now.toLocalTime().isBefore(LAST_CHECK) ? now.toLocalDate().minusDays(1) : now.toLocalDate();
        for (int found = 0, back = 0; found < REBUILD_DAYS && back < 30; back++, day = day.minusDays(1)) {
            if (!calendar.isTradingDay(day)) continue;
            found++;
            for (Timeframe tf : Timeframe.values()) {
                Attempt last = attempts.get(day + "|" + tf.key);
                if (last != null && System.currentTimeMillis() - last.at() < REBUILD_RETRY_MS || checked(day, tf)) continue;
                String problem = rebuild(day, tf, now);
                if (problem == null) attempts.remove(day + "|" + tf.key);
                else attempts.put(day + "|" + tf.key, new Attempt(System.currentTimeMillis(), problem));
            }
        }
    }

    /** A check that judged no stock at all (no quotes), or judged by an earlier rule, is no record of the day. */
    private boolean checked(LocalDate day, Timeframe tf) {
        Number n = tx.execute(s -> (Number) em.createNativeQuery(
            "SELECT COUNT(*) FROM fno_stoch_sell_runs WHERE signal_date = ?1 AND timeframe = ?2 AND COALESCE(evaluated_count,0) > 0 AND rule = " + RULE)
            .setParameter(1, Date.valueOf(day)).setParameter(2, tf.key).getSingleResult());
        return n != null && n.longValue() > 0;
    }

    /**
     * The day's signals from its candles, judged at each one-hour candle close and at the
     * day's close, as the live check would have. Returns null when stored, else why it was not.
     */
    @SuppressWarnings("unchecked")
    String rebuild(LocalDate day, Timeframe tf, LocalDateTime now) {
        List<String> universe = tx.execute(s -> volumeSell.fnoUniverse(day));
        if (universe == null || universe.isEmpty()) return "the F&O stock list for that day is not stored";
        LocalDate previous = FnoStochSellRules.previousTradingDay(day, calendar::isTradingDay);
        // Newest first, the day itself included.
        List<Object[]> daily = tx.execute(s -> em.createNativeQuery(
            "SELECT DISTINCT ON (UPPER(TRIM(symbol)), trade_date) UPPER(TRIM(symbol)), trade_date, close, COALESCE(total_volume, volume) "
          + "FROM broker_market_candles WHERE UPPER(COALESCE(candle_mode,'')) = 'DAILY' AND close > 0 AND trade_date <= :t AND trade_date >= :f "
          + "AND UPPER(TRIM(symbol)) IN (:s) ORDER BY UPPER(TRIM(symbol)), trade_date DESC, updated_at DESC NULLS LAST")
            .setParameter("t", day.toString()).setParameter("f", day.minusDays(60).toString()).setParameter("s", universe).getResultList());
        Map<String, List<Object[]>> bySymbol = new HashMap<>();
        if (daily != null) for (Object[] r : daily) bySymbol.computeIfAbsent(String.valueOf(r[0]), k -> new ArrayList<>()).add(r);
        Map<String, TreeMap<LocalDateTime, double[]>> hours = hoursOf(day, universe);

        Map<String, List<double[]>> past = new LinkedHashMap<>();
        Map<String, double[]> close = new HashMap<>();
        List<String> busy = new ArrayList<>();
        for (String sym : universe) {
            List<Object[]> d = bySymbol.getOrDefault(sym, List.of());
            if (d.size() <= FnoVolumeSellService.LOOKBACK || !dayOf(d.get(0)).equals(day) || !dayOf(d.get(1)).equals(previous)) continue;
            close.put(sym, new double[]{num(d.get(0)[2]), num(d.get(0)[3])});
            List<double[]> p = new ArrayList<>();
            for (int i = 1; i <= FnoVolumeSellService.LOOKBACK; i++) p.add(new double[]{num(d.get(i)[2]), num(d.get(i)[3])});
            past.put(sym, p);
            // Volume only grows during a day: one that ended it below either limit was never above both.
            double traded = close.get(sym)[1], avg = p.stream().mapToDouble(x -> x[1]).average().orElse(0);
            if (traded > avg && traded > p.get(0)[1]) busy.add(sym);
        }
        if (past.size() < universe.size() * REBUILD_MIN_COVERAGE)
            return "daily candles of that day and the day before are stored for only "
                + past.size() + " of " + universe.size() + " F&O stocks";

        Map<String, String> sectors = tx.execute(s -> volumeSell.sectors());
        Map<String, List<Bar>> bars = storedBars(tf, busy, day);
        Set<String> official = new HashSet<>();
        List<String> noHours = new ArrayList<>();
        LocalDateTime lastHour = day.atTime(15, 15);
        for (String sym : busy) {
            int perDay = Timeframe.HOUR.barsPerSession();
            boolean whole = hours.getOrDefault(sym, new TreeMap<>()).size() >= perDay
                && (tf == Timeframe.DAILY || FnoStochSellRules.read(engine, bars.getOrDefault(sym, List.of()), tf, lastHour.plusMinutes(20),
                        lastHour, true, calendar::isTradingDay).reading() != null);
            if (whole) continue;
            Official o = pastHours(sym, now);
            TreeMap<LocalDateTime, double[]> of = new TreeMap<>();
            if (o != null) o.priceVolume().forEach((t, v) -> { if (t.toLocalDate().equals(day)) of.put(t, v); });
            if (of.size() >= perDay) {
                hours.put(sym, of);
                if (tf == Timeframe.HOUR) {
                    bars.put(sym, o.bars().stream().filter(b -> !b.start().toLocalDate().isAfter(day)).toList());
                    official.add(sym);
                }
            } else if (hours.getOrDefault(sym, new TreeMap<>()).size() < perDay) {
                noHours.add(sym);
            }
        }
        if (tf == Timeframe.HOUR && noHours.size() > busy.size() * (1 - REBUILD_MIN_COVERAGE))
            return noHours.size() + " of the " + busy.size() + " F&O stocks with enough volume that day have no complete one-hour candles stored, "
                + "and the Backfill broker has not supplied them yet. It is asked again every 30 minutes between "
                + calendar.automationStart() + " and " + calendar.automationEnd() + " on trading days; check that its login is active";

        Check check = new Check();
        Map<String, LocalDateTime> signalAt = new HashMap<>();
        int met = 0;
        for (String sym : busy) {
            List<double[]> before = past.get(sym);
            boolean volumePrice = false, judged = false;
            String why = null;
            for (Step step : steps(day, previous, tf, hours.getOrDefault(sym, new TreeMap<>()), close.get(sym))) {
                Candidate c = FnoVolumeSellService.evaluate(sym, sectors == null ? null : sectors.get(sym), step.price(), step.volume(),
                    before, step.at().format(STAMP));
                if (c == null) continue;
                volumePrice = true;
                boolean split = false;
                double later = c.price();
                for (double[] p : before) {
                    split |= FnoStochSellRules.priceStep(p[0], later);
                    later = p[0];
                }
                Result r = split ? Result.none("price step that looks like a split or bonus")
                    : FnoStochSellRules.read(engine, bars.getOrDefault(sym, List.of()), tf, step.at(), step.newest(), !official.contains(sym), calendar::isTradingDay);
                if (r.reading() == null) { why = r.reason(); continue; }
                judged = true;
                if (r.reading().qualifies()) {
                    check.signals.add(new Signal(c, r.reading(), REBUILT));
                    signalAt.put(sym, step.at());
                    break;
                }
            }
            if (volumePrice) met++;
            if (judged) check.judged++;
            else if (volumePrice) check.notJudged.computeIfAbsent(why, k -> new ArrayList<>()).add(sym);
        }
        int evaluated = past.size() - (tf == Timeframe.HOUR ? noHours.size() : 0);
        List<String> missing = noHours.isEmpty() ? List.of() : List.of(noHours.size() + (tf == Timeframe.HOUR
            ? " not checked, no complete one-hour candles: " : " checked at the day's close only, no complete one-hour candles: ")
            + String.join(", ", noHours.subList(0, Math.min(8, noHours.size()))) + (noHours.size() > 8 ? " and others." : "."));
        storeRebuilt(day, tf, now, universe.size(), evaluated, met, check, signalAt, missing);
        log.info("[FnoStochSell] {} {} worked out from its candles: {} of {} F&O stocks, {} met volume and price, {} signal(s).",
            day, tf.label, evaluated, universe.size(), met, check.signals.size());
        return null;
    }

    /** One moment of a past day: the price and cumulative volume then, and the candle that must be the newest. */
    record Step(LocalDateTime at, double price, double volume, LocalDateTime newest) {}

    static List<Step> steps(LocalDate day, LocalDate previous, Timeframe tf, TreeMap<LocalDateTime, double[]> hours, double[] close) {
        List<Step> out = new ArrayList<>();
        double volume = 0;
        if (hours.size() >= Timeframe.HOUR.barsPerSession()) for (Map.Entry<LocalDateTime, double[]> h : hours.entrySet()) {
            volume += h.getValue()[1];
            // At 15:31 a daily check waits for the day's own candle, below.
            if (tf == Timeframe.DAILY && h.getKey().toLocalTime().equals(LocalTime.of(15, 15))) continue;
            out.add(new Step(Timeframe.HOUR.endOf(h.getKey()).plusSeconds(FnoStochSellRules.SETTLE_SECONDS), h.getValue()[0], volume,
                tf == Timeframe.HOUR ? h.getKey() : previous.atTime(FnoStochSellRules.OPEN)));
        }
        if (tf == Timeframe.DAILY) out.add(new Step(day.atTime(15, 40), close[0], close[1], day.atTime(FnoStochSellRules.OPEN)));
        return out;
    }

    @SuppressWarnings("unchecked")
    private Map<String, TreeMap<LocalDateTime, double[]>> hoursOf(LocalDate day, List<String> symbols) {
        List<Object[]> rows = tx.execute(s -> em.createNativeQuery(
            "SELECT DISTINCT ON (UPPER(TRIM(symbol)), candle_time) UPPER(TRIM(symbol)), candle_time, close, volume FROM broker_market_candles "
          + "WHERE UPPER(COALESCE(candle_mode,'')) = 'INTRADAY' AND interval_minutes = 60 AND close > 0 AND trade_date = :d "
          + "AND UPPER(TRIM(symbol)) IN (:s) ORDER BY UPPER(TRIM(symbol)), candle_time, updated_at DESC NULLS LAST")
            .setParameter("d", day.toString()).setParameter("s", symbols).getResultList());
        Map<String, TreeMap<LocalDateTime, double[]>> out = new HashMap<>();
        if (rows != null) for (Object[] r : rows) {
            LocalDateTime t = parseTime(String.valueOf(r[1]));
            if (t == null || t.toLocalTime().isBefore(FnoStochSellRules.OPEN) || !t.toLocalTime().isBefore(FnoStochSellRules.CLOSE)) continue;
            out.computeIfAbsent(String.valueOf(r[0]), k -> new TreeMap<>()).put(t, new double[]{num(r[2]), num(r[3])});
        }
        return out;
    }

    private static LocalDate dayOf(Object[] r) { return LocalDate.parse(String.valueOf(r[1]).substring(0, 10)); }

    private void storeRebuilt(LocalDate day, Timeframe tf, LocalDateTime now, int universe, int evaluated, int met, Check check,
                              Map<String, LocalDateTime> signalAt, List<String> missing) {
        Map<String, String> names = companyNames(check.signals.stream().map(s -> s.c().symbol()).toList());
        Timestamp at = Timestamp.valueOf(now.withNano(0));
        tx.executeWithoutResult(status -> {
            List<Map<String, Object>> details = volumeSell.describeRebuilt(day, check.signals.stream().map(Signal::c).toList());
            for (int i = 0; i < check.signals.size(); i++) {
                Signal s = check.signals.get(i);
                // Already there from a live check: what was recorded then is better than what candles can say now.
                if (insertSignal(day, tf, s, names, Timestamp.valueOf(signalAt.get(s.c().symbol()))) == 0) continue;
                Number id = (Number) em.createNativeQuery("SELECT id FROM fno_stoch_sell_signals WHERE signal_date=?1 AND timeframe=?2 AND symbol=?3")
                    .setParameter(1, Date.valueOf(day)).setParameter(2, tf.key).setParameter(3, s.c().symbol()).getSingleResult();
                layer.persist(id.longValue(), details.get(i), true);
            }
            em.createNativeQuery(
                "INSERT INTO fno_stoch_sell_runs(signal_date,timeframe,first_check_at,last_check_at,checks,universe_count,"
              + "evaluated_count,volume_price,stoch_judged,note,rebuilt,rule) VALUES (?1,?2,?3,?3,1,?4,?5,?6,?7,?8,TRUE," + RULE + ") "
              + "ON CONFLICT (signal_date,timeframe) DO UPDATE SET first_check_at=EXCLUDED.first_check_at, last_check_at=EXCLUDED.last_check_at, "
              + "checks=1, universe_count=EXCLUDED.universe_count, evaluated_count=EXCLUDED.evaluated_count, volume_price=EXCLUDED.volume_price, "
              + "stoch_judged=EXCLUDED.stoch_judged, note=EXCLUDED.note, rule=EXCLUDED.rule, rebuilt=TRUE")
                .setParameter(1, Date.valueOf(day)).setParameter(2, tf.key).setParameter(3, at)
                .setParameter(4, universe).setParameter(5, evaluated).setParameter(6, met)
                .setParameter(7, check.judged).setParameter(8, String.join(" ", notes(missing, check)))
                .executeUpdate();
        });
    }

    private static List<String> notes(List<String> scanNotes, Check check) {
        List<String> out = new ArrayList<>(scanNotes);
        check.notJudged.forEach((why, syms) -> out.add(syms.size() + " not judged on Stoch RSI, " + why + ": "
            + String.join(", ", syms.subList(0, Math.min(8, syms.size()))) + (syms.size() > 8 ? " and others." : ".")));
        return out;
    }

    @SuppressWarnings("unchecked")
    private Map<String, String> companyNames(List<String> symbols) {
        Map<String, String> out = new HashMap<>();
        if (symbols.isEmpty()) return out;
        try {
            List<Object[]> rows = tx.execute(s -> em.createNativeQuery(
                "SELECT UPPER(TRIM(symbol)), MAX(NULLIF(TRIM(company_name),'')) FROM stock_master WHERE UPPER(TRIM(symbol)) IN (:s) GROUP BY 1")
                .setParameter("s", symbols).getResultList());
            if (rows != null) for (Object[] r : rows) if (r[1] != null) out.put(String.valueOf(r[0]), String.valueOf(r[1]));
        } catch (Exception e) {
            log.debug("[FnoStochSell] Company names unavailable: {}", e.getMessage());
        }
        return out;
    }

    // ── The screen ───────────────────────────────────────────────────────────

    /**
     * One day's signals for one candle width. Without a date: today from 09:15 on a trading day, else
     * the last trading day there is a list for. With {@code strict} on, signals failing the chosen
     * secondary filters are hidden and counted; off, every signal is returned.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> view(LocalDate date, String timeframe, boolean strict, Set<String> filters, Integer minScore) {
        Map<String, Object> out = view(date, Timeframe.of(timeframe), LocalDateTime.now(DateUtil.IST));
        @SuppressWarnings("unchecked") List<Map<String, Object>> all = (List<Map<String, Object>>) out.get("rows");
        List<Map<String, Object>> shown = FnoSellRules.strictFilter(all, strict, filters, minScore);
        out.put("rows", shown);
        out.put("hidden_by_strict", all.size() - shown.size());
        FnoSellRules.Config cfg = layer.config();
        out.put("secondary", Map.of("strict", strict, "base", cfg.base(), "pe_min_score", cfg.peMinScore()));
        out.put("contract_list", volumeSell.contractListStatus(LocalDate.now(DateUtil.IST)));
        return out;
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> view(LocalDate date, Timeframe tf, LocalDateTime now) {
        LocalDate today = now.toLocalDate();
        boolean tradingDay = calendar.isTradingDay(today);
        boolean started = tradingDay && !now.toLocalTime().isBefore(FIRST_CHECK);
        // Market days only: the days there is a list for, and today once its market has opened.
        List<String> dates = new ArrayList<>(((List<Object>) em.createNativeQuery(
            "SELECT to_char(signal_date,'YYYY-MM-DD') FROM fno_stoch_sell_runs WHERE timeframe = ?1 AND signal_date <= ?2 "
          + "ORDER BY signal_date DESC LIMIT 90").setParameter(1, tf.key).setParameter(2, Date.valueOf(today)).getResultList())
            .stream().map(String::valueOf).filter(d -> calendar.isTradingDay(LocalDate.parse(d))).toList());
        if (started && !dates.contains(today.toString())) dates.add(0, today.toString());
        LocalDate lastSession = started ? today : FnoStochSellRules.previousTradingDay(today, calendar::isTradingDay);
        LocalDate day = date != null ? date : started || dates.isEmpty() ? lastSession : LocalDate.parse(dates.get(0));
        boolean live = day.equals(today) && started && now.toLocalTime().isBefore(LAST_CHECK);

        List<Object[]> run = em.createNativeQuery(
            "SELECT to_char(first_check_at,'YYYY-MM-DD HH24:MI:SS'), to_char(last_check_at,'YYYY-MM-DD HH24:MI:SS'), checks, "
          + "universe_count, evaluated_count, volume_price, stoch_judged, note, rebuilt, rule FROM fno_stoch_sell_runs WHERE signal_date = ?1 AND timeframe = ?2")
            .setParameter(1, Date.valueOf(day)).setParameter(2, tf.key).getResultList();
        List<Object[]> stored = em.createNativeQuery(
            "SELECT id, symbol, sector, price, prev_close, volume, prev_volume, avg_volume_20, volume_ratio, company_name, stoch_k, stoch_d, "
          + "stoch_k_prev, stoch_d_prev, to_char(candle_start,'YYYY-MM-DD HH24:MI'), to_char(candle_end,'YYYY-MM-DD HH24:MI'), "
          + "to_char(signal_at,'YYYY-MM-DD HH24:MI:SS'), candle_source, " + FnoSellEnrichmentService.OPTION_COLUMNS + ", "
          + FnoSellEnrichmentService.STORED_COLUMNS + " FROM fno_stoch_sell_signals WHERE signal_date = ?1 AND timeframe = ?2")
            .setParameter(1, Date.valueOf(day)).setParameter(2, tf.key).getResultList();

        Snapshot snap = latest;
        if (snap != null && !snap.day().equals(day)) snap = null;
        Check check = snap == null ? null : snap.checks().get(tf);
        Set<String> active = new HashSet<>();
        if (check != null) for (Signal s : check.signals) active.add(s.c().symbol());

        List<Map<String, Object>> rows = new ArrayList<>();
        List<Candidate> current = new ArrayList<>();
        for (Object[] x : stored) {
            String sym = String.valueOf(x[1]);
            BrokerModels.Quote q = snap == null ? null : snap.quotes().get(sym);
            Candidate c = candidate(x, q);
            current.add(c);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("symbol", sym);
            m.put("company_name", x[9]);
            m.put("sector", c.sector());
            m.put("price", c.price());
            m.put("prev_close", x[4]);
            m.put("change_pct", c.changePct());
            m.put("volume", c.volume());
            m.put("avg_volume_20", c.avgVolume20());
            m.put("prev_volume", x[6]);
            m.put("volume_ratio", q != null ? c.relativeVolume() : x[8]);
            m.put("price_at_signal", x[3]);
            m.put("volume_at_signal", x[5]);
            m.put("stoch_k", round2(num(x[10])));
            m.put("stoch_d", round2(num(x[11])));
            m.put("stoch_k_prev", round2(num(x[12])));
            m.put("stoch_d_prev", round2(num(x[13])));
            m.put("candle_start", x[14]);
            m.put("candle_end", x[15]);
            m.put("signal_at", x[16]);
            m.put("candle_source", x[17]);
            m.put("quoted", q != null);
            // ACTIVE: all four hold at the last check. EARLIER: they held at signal_at, not now.
            m.put("status", !live || check == null ? "RECORDED" : active.contains(sym) ? "ACTIVE" : "EARLIER");
            layer.readStored(m, x, 18, num(x[3]));
            rows.add(m);
        }
        // While the market is open the option columns, buildup and score are the current ones. The trade
        // plan stays the one stored at the signal: that is what the outcome is measured against.
        if (live && now.toLocalTime().isBefore(DETAILS_UNTIL) && !current.isEmpty()) {
            List<Map<String, Object>> fresh = volumeSell.describe(day, now, current);
            for (int i = 0; i < fresh.size(); i++) {
                Map<String, Object> m = rows.get(i);
                boolean planned = m.get("plan") instanceof Map<?, ?> p && p.get("stop_loss") != null;
                for (String k : LIVE_KEYS) if (fresh.get(i).containsKey(k) && !(k.equals("plan") && planned)) m.put(k, fresh.get(i).get(k));
            }
        }
        volumeSell.keepFnoOnly(day, rows);
        rows.sort(Comparator.comparingDouble((Map<String, Object> r) -> num(r.get("volume_ratio"))).reversed()
            .thenComparing(r -> String.valueOf(r.get("symbol"))));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("date", day.toString());
        out.put("today", today.toString());
        out.put("market_day", tradingDay);
        out.put("live", live);
        out.put("timeframe", tf.key);
        out.put("timeframe_label", tf.label);
        out.put("dates", dates);
        out.put("rows", rows);
        Map<String, Object> checked = null;
        if (!run.isEmpty()) {
            Object[] r = run.get(0);
            checked = new LinkedHashMap<>();
            checked.put("first_check_at", r[0]);
            checked.put("last_check_at", r[1]);
            checked.put("checks", r[2]);
            checked.put("universe", r[3]);
            checked.put("evaluated", r[4]);
            checked.put("volume_price", r[5]);
            checked.put("stoch_judged", r[6]);
            checked.put("rebuilt", r[8]);
            checked.put("old_rule", num(r[9]) < RULE);
            checked.put("notes", r[7] == null || String.valueOf(r[7]).isBlank() ? List.of()
                : check != null ? notes(snap.notes(), check) : List.of(r[7]));
        }
        out.put("check", checked);
        // Nothing in particular was asked for and a later market day has no list: say so, and why.
        out.put("behind", date == null && !started && day.isBefore(lastSession) ? noList(lastSession, tf) : null);
        out.put("message", !rows.isEmpty() ? null : message(day, today, tf, started, live, checked));
        return out;
    }

    private static final List<String> LIVE_KEYS = List.of("expiry", "trading_days_left", "strike", "option_type", "premium", "lot_size", "oi",
        "option_fetched_at", "option_status", "buildup", "buildup_label", "buildup_note", "fut_price_change_pct", "fut_oi_change_pct", "vwap",
        "score", "score_label", "checks", "plan", "first_seen", "atm_iv", "pe_suggestions", "pe_note", "market_note");

    private String noList(LocalDate day, Timeframe tf) {
        Attempt a = attempts.get(day + "|" + tf.key);
        return "No list for " + day + ": the application did not check that day" + (a == null
            ? ". It is being worked out from the stored candles; refresh in a few minutes."
            : ", and it cannot be worked out now because " + a.problem() + ". Fetch that day's candles on the Data page.");
    }

    private String message(LocalDate day, LocalDate today, Timeframe tf, boolean started, boolean live, Map<String, Object> checked) {
        if (checked != null) {
            if (num(checked.get("evaluated")) == 0)
                return "No F&O stock could be checked " + (day.equals(today) ? "yet today" : "on " + day) + ": no live quotes or no daily history.";
            return "No F&O stock met all four conditions " + (day.equals(today) ? (live ? "so far today." : "today.") : "on " + day + ".");
        }
        if (live) return "Waiting for the first check; it runs within about two minutes of the application starting.";
        if (!calendar.isTradingDay(day)) return day + " was not a trading day.";
        if (day.equals(today) && !started) return "The market opens at 09:15. Checks run every minute from then.";
        return noList(day, tf);
    }

    private static double num(Object o) { return o instanceof Number n ? n.doubleValue() : 0; }

    private static double round2(double v) { return Math.round(v * 100.0) / 100.0; }
}
