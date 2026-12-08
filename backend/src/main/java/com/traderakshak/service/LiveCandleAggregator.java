package com.traderakshak.service;

import com.traderakshak.util.DateUtil;
import jakarta.annotation.PreDestroy;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Builds fixed-interval candles from the live tick feed and stores them as they complete.
 *
 * <p>The bar width is {@code livecandle.interval.minutes} (60). It is not a free number: every
 * price lookup that reads these bars seeks forward to the first bar at or after a configured
 * time, so a bar must start exactly on the times the Stock Upload section buys and sells at.
 *
 * <p>Until now the only writer of {@code broker_market_candles} was the historical backfill, so
 * today's bars did not exist until someone ran a fetch. Ranking, the 20-day volume average and the
 * Historical Trade Analysis therefore always lagged a day behind the market.
 *
 * <p>Ticks arrive continuously; this keeps one open bar per instrument per bucket in memory and
 * writes a bucket out once it can no longer receive ticks. Nothing is written mid-bucket, so a
 * stored bar is always final. The wider the bar, the more unflushed ticks are held - see
 * {@link #flushOnShutdown()}, which is why STOP.bat must stop this process gracefully.
 *
 * <h3>Two things worth knowing about the data</h3>
 * <ul>
 *   <li><b>Volume is cumulative in the feed.</b> Dhan reports total traded volume for the day, not
 *       per tick, so a bar's own volume is the difference between consecutive cumulative readings,
 *       while the day's volume is simply the last reading. Both are stored - the difference in
 *       {@code volume}, the reading itself in {@code total_volume} - because the difference is
 *       lost by a late connect and the reading is not
 *       inside the bucket. The very first bar after a restart has no earlier reading to subtract
 *       from, so its volume is left at 0 rather than being inflated by the whole day's total.</li>
 *   <li><b>These bars are provisional.</b> They are stamped {@code source='LIVE'} and written with
 *       an upsert on the same unique key the backfill uses, so a later backfill overwrites them with
 *       the broker's official values. Tick-built bars will not always agree with Dhan to the paisa.</li>
 * </ul>
 */
@Service
public class LiveCandleAggregator {

    private static final Logger log = LoggerFactory.getLogger(LiveCandleAggregator.class);
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final DateTimeFormatter CANDLE_TS = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    /** Bars are only built inside the trading session; ticks outside it are ignored. */
    private static final LocalTime SESSION_OPEN  = LocalTime.of(9, 15);
    private static final LocalTime SESSION_CLOSE = LocalTime.of(15, 30);
    /** Slack between a bucket closing and flushCompleted() storing it. See coverageToday(). */
    private static final long WRITE_GRACE_MINUTES = 2;

    private final EntityManager em;
    private final PlatformTransactionManager transactionManager;
    private final AppConfigService appConfig;

    @Value("${livecandle.enabled:true}")
    private boolean enabled;

    @Value("${livecandle.interval.minutes:60}")
    private int intervalMinutes;

    /** When on, a detected gap asks the broker for today's candles instead of only reporting it. */
    @Value("${livecandle.autoCatchUp:true}")
    private boolean autoCatchUp;

    /**
     * Write the session's daily candle after the close.
     *
     * <p>On by default. Without it a live session leaves intraday bars and no daily bar, and
     * every screen that reads daily bars - which is all of them - cannot see that session until
     * somebody runs a historical fetch by hand.
     */
    @Value("${livecandle.dailyClose.enabled:true}")
    private boolean dailyCloseEnabled;

    /**
     * How much of the subscribed universe a stored bucket must cover before coverage is called
     * complete, as a fraction.
     *
     * <p>Not 1.0. A thinly traded name legitimately does not print in every bucket, so demanding
     * every subscribed symbol would report a fault on every normal session. At the default hourly
     * width, though, a liquid NSE universe prints almost in full within an hour, so a figure near
     * 0.15 is not a quiet market - it is a feed delivering a fraction of what it subscribed.
     */
    @Value("${livecandle.symbolCoverage.floor:0.5}")
    private double symbolCoverageFloor;

    /** Open bars, keyed by instrument + bucket start. */
    private final Map<String, Bar> openBars = new ConcurrentHashMap<>();
    /** Last cumulative volume seen per instrument, so a bar's own volume can be derived. */
    private final Map<String, Double> lastCumulativeVolume = new ConcurrentHashMap<>();

    private final AtomicLong barsWritten = new AtomicLong();
    private final AtomicLong ticksApplied = new AtomicLong();

    /** Lazily resolved: the sync service reaches the live feed, which reaches this. Avoids a cycle. */
    private final ObjectProvider<StartupSyncService> syncProvider;
    /** Through a provider, like syncProvider: the period folds need the exchange calendar, and
     *  a hard constructor dependency here is a construction cycle waiting to happen. */
    private final ObjectProvider<MarketCalendarService> calendarProvider;
    /** The live feed, for the one thing only it knows: how many instruments it subscribed to. */
    private final ObjectProvider<DhanLivePriceService> livePriceProvider;

    /** Wall-clock of the previous watchdog run, used to notice the machine having slept. */
    private volatile long lastWatchdogMillis = System.currentTimeMillis();
    /** Wall-clock of the last tick folded, used to notice a silent feed. */
    private volatile long lastTickMillis = 0L;
    /** Plain-language state of today's recording, surfaced by {@link #stats()}. */
    private volatile String healthMessage = "Waiting for the market to open.";
    private volatile String healthLevel = "IDLE";

    public LiveCandleAggregator(EntityManager em, PlatformTransactionManager transactionManager,
                                ObjectProvider<StartupSyncService> syncProvider,
                                ObjectProvider<MarketCalendarService> calendarProvider,
                                ObjectProvider<DhanLivePriceService> livePriceProvider,
                                AppConfigService appConfig) {
        this.em = em;
        this.transactionManager = transactionManager;
        this.syncProvider = syncProvider;
        this.calendarProvider = calendarProvider;
        this.livePriceProvider = livePriceProvider;
        this.appConfig = appConfig;
    }

    /**
     * Watches for the three ways today's recording can go wrong, and says which one happened.
     *
     * <ul>
     *   <li><b>The machine slept.</b> Detected by this task's own clock jumping further than its
     *       interval - ticks stop arriving while suspended, so bars simply never form.</li>
     *   <li><b>The feed went quiet</b> while the market is open: socket dropped, or token expired.</li>
     *   <li><b>Today's bars are short</b> of what the session should have produced by now.</li>
     * </ul>
     *
     * <p>Each case reports plainly and, when configured to, asks the broker for the missing candles
     * rather than leaving a hole nobody notices until a ranking looks wrong.
     */
    @Scheduled(fixedDelay = 120000, initialDelay = 90000)
    public void watchdog() {
        if (!enabled) {
            healthLevel = "OFF";
            healthMessage = "Live candle recording is switched off.";
            return;
        }

        long now = System.currentTimeMillis();
        long sinceLastRun = now - lastWatchdogMillis;
        lastWatchdogMillis = now;

        ZonedDateTime ist = ZonedDateTime.now(IST);
        LocalTime clock = ist.toLocalTime();
        boolean weekday = ist.getDayOfWeek().getValue() <= 5;
        boolean inSession = weekday && !clock.isBefore(SESSION_OPEN) && !clock.isAfter(SESSION_CLOSE);

        // A run arriving far later than its own interval means the process was suspended.
        boolean slept = sinceLastRun > 300000L;

        if (!weekday) {
            healthLevel = "IDLE";
            healthMessage = "Market closed (weekend). No candles are expected.";
            return;
        }
        if (clock.isBefore(SESSION_OPEN)) {
            healthLevel = "IDLE";
            healthMessage = "Before market open. Recording starts at 09:15.";
            return;
        }

        Coverage cov = coverageToday(ist);

        if (slept) {
            healthLevel = "RECOVERING";
            healthMessage = "This machine was asleep or suspended for " + (sinceLastRun / 60000)
                + " minute(s), so no ticks were received in that time. " + describe(cov)
                + " " + requestCatchUp("machine resumed");
            log.warn("[LiveCandles] {}", healthMessage);
            return;
        }

        if (inSession && lastTickMillis > 0 && now - lastTickMillis > 300000L) {
            healthLevel = "DISCONNECTED";
            healthMessage = "No market ticks for " + ((now - lastTickMillis) / 60000)
                + " minute(s) while the market is open - the broker feed looks disconnected. "
                + describe(cov) + " Check the Broker screen; the token may have expired. "
                + catchUpThrottled("feed disconnected mid-session");
            log.warn("[LiveCandles] {}", healthMessage);
            return;
        }

        if (inSession && lastTickMillis == 0) {
            // The feed subscribed but has never delivered a usable tick.
            //
            // This branch used to set the health field and return - no log, no recovery - so the
            // one failure that actually strands a whole session was the one nobody could see. On
            // 7 Sep 2026 the socket reported SUBSCRIPTION_SUCCESS at 09:15:07 and then went
            // silent; broker_market_candles held zero rows for the day, and every screen built
            // from candles - the bar chart above all - simply stopped at the previous session
            // while live prices carried on updating from the REST quote poll. Nothing said why.
            //
            // Say it, and fetch the day from the broker so the master table still gets it.
            healthLevel = "DISCONNECTED";
            healthMessage = "Market is open but no ticks have arrived yet. " + describe(cov)
                + " " + catchUpThrottled("no ticks since subscription");
            log.warn("[LiveCandles] {}", healthMessage);
            return;
        }

        if (cov.missing > 0 && cov.expected > 0) {
            healthLevel = "PARTIAL";
            recordCoverage(ist, cov);
            healthMessage = describe(cov)
                // Throttled, not raw. This branch is the normal state of every evening - the
                // session has ended and some bars are missing - and the watchdog reaches it every
                // two minutes until the gap is filled. Calling requestCatchUp directly bypassed
                // the cooldown that exists for exactly this, so every pass tried to queue another
                // fetch. Throttled it is four attempts an hour instead of thirty, which is
                // already more often than a broker fetch can usefully be retried.
                + (inSession ? "" : " " + catchUpThrottled("session ended with gaps"));
            return;
        }

        // Buckets all present, universe short. Reached only when the bucket count is complete -
        // which is precisely when the watchdog used to report OK and mean nothing of the kind.
        if (universeIsShort(cov.symbols, cov.expectedSymbols, cov.stored, symbolCoverageFloor)) {
            healthLevel = "PARTIAL";
            healthMessage = describe(cov)
                + (inSession ? "" : " " + catchUpThrottled("universe short at session end"));
            log.warn("[LiveCandles] {}", healthMessage);
            recordCoverage(ist, cov);
            return;
        }

        healthLevel = "OK";
        healthMessage = (inSession ? "Recording live. " : "Session complete. ") + describe(cov);
        recordCoverage(ist, cov);
    }

    private String describe(Coverage c) {
        if (c.expected <= 0) return "No candles are expected yet today.";
        if (c.stored == 0) {
            return "No " + intervalMinutes + "-minute candles stored for today yet (about "
                 + c.expected + " expected by now).";
        }
        String universe = universeNote(c);
        if (c.missing <= 0) {
            return "Today's candles are complete: " + c.expected + " intervals recorded." + universe;
        }
        return "Today's candles are partial: " + c.stored + " of " + c.expected
             + " intervals recorded, " + c.missing + " missing." + universe;
    }

    /**
     * The universe half of the sentence. Always stated when it is measurable, not only when it is
     * short: "complete" with no symbol count beside it is the claim that misled, and a reader who
     * can see "1,240 of 1,266 symbols" can tell a healthy session from a starved one at a glance.
     */
    private String universeNote(Coverage c) {
        if (!c.symbolsMeasurable()) return "";
        String counts = " Newest interval covers " + c.symbols + " of " + c.expectedSymbols
                      + " subscribed symbol(s)";
        if (universeIsShort(c.symbols, c.expectedSymbols, c.stored, symbolCoverageFloor)) {
            return counts + " - most of the market is NOT being stored. The bars exist, but for a"
                 + " fraction of the universe, so every screen reading candles is seeing part of"
                 + " the market. Check the broker feed and token on the Broker screen, then"
                 + " backfill this session's candles.";
        }
        return counts + ".";
    }

    /**
     * Catch-up, at most once every fifteen minutes.
     *
     * <p>The watchdog runs every two minutes, and a backfill takes far longer than that. Without
     * a cooldown a quiet feed would queue a fresh job on every pass.
     */
    private long lastCatchUpMillis = 0L;
    private static final long CATCH_UP_COOLDOWN_MS = 15 * 60_000L;

    private String catchUpThrottled(String reason) {
        long now = System.currentTimeMillis();
        if (now - lastCatchUpMillis < CATCH_UP_COOLDOWN_MS) {
            return "A catch-up was requested recently; waiting for it to finish.";
        }
        lastCatchUpMillis = now;
        return requestCatchUp(reason);
    }

    private String requestCatchUp(String reason) {
        if (!autoCatchUp) {
            return "Automatic catch-up is off; fetch today from Data Warehouse to fill the gap.";
        }
        StartupSyncService sync = syncProvider.getIfAvailable();
        if (sync == null) return "Catch-up is unavailable right now.";
        return sync.catchUpTodayIntraday(reason);
    }

    /**
     * Distinct intervals stored today, against what the session should have produced - and how
     * much of the subscribed universe those intervals actually cover.
     *
     * <p>Filtered on {@code interval_minutes}. Without that filter the count mixed every interval
     * present for the day, so a day holding both 5-minute and hourly rows reported far more bars
     * than the session has buckets and a genuine gap could never show up as missing.
     *
     * <p>The SYMBOL count is the second half, and it was the half that was missing. Counting
     * distinct bucket times alone cannot see a universe gap: on 2026-11-30 this database stored a
     * bar in every bucket of the session, so the watchdog reported the day complete - while only
     * 194 of 1,266 subscribed symbols had produced a single bar all day and 1,072 had none. Every
     * screen built from candles was missing most of the market and nothing said so, which is
     * exactly the failure a watchdog exists to catch.
     *
     * <p>Measured on the NEWEST stored bucket rather than across the whole day. A day-wide
     * distinct count is inflated by any symbol that ticked once at the open and then went quiet,
     * so it would report healthy coverage for a feed that had since died back to a handful of
     * names.
     */
    private Coverage coverageToday(ZonedDateTime ist) {
        Coverage c = new Coverage();
        try {
            LocalTime now = ist.toLocalTime();
            LocalTime upTo = now.isAfter(SESSION_CLOSE) ? SESSION_CLOSE : now;
            // Buckets are anchored at SESSION_OPEN, so the count is how many have CLOSED by now -
            // less a grace period, because closing a bucket and storing it are not the same instant.
            // flushCompleted() runs on its own schedule, so for up to a minute after a bucket closes
            // the bar is legitimately still in memory. Counting it as expected during that window
            // made the health badge read PARTIAL once per bar for no reason; at a 5-minute width
            // that was a twelfth of the session, at an hour it would be every hour on the hour.
            long minutes = java.time.Duration.between(SESSION_OPEN, upTo).toMinutes() - WRITE_GRACE_MINUTES;
            c.expected = (int) Math.max(0, minutes / Math.max(1, intervalMinutes));

            Object n = em.createNativeQuery(
                "SELECT COUNT(DISTINCT candle_time) FROM broker_market_candles "
                + "WHERE trade_date = ? AND UPPER(COALESCE(candle_mode,'')) = 'INTRADAY' "
                + "AND COALESCE(interval_minutes, 0) = ?")
                .setParameter(1, ist.toLocalDate().toString())
                .setParameter(2, intervalMinutes).getSingleResult();
            c.stored = n == null ? 0 : ((Number) n).intValue();
            c.missing = Math.max(0, c.expected - c.stored);

            if (c.stored > 0) {
                Object sym = em.createNativeQuery(
                    "SELECT COUNT(DISTINCT UPPER(TRIM(symbol))) FROM broker_market_candles "
                    + "WHERE trade_date = ?1 AND UPPER(COALESCE(candle_mode,'')) = 'INTRADAY' "
                    + "AND COALESCE(interval_minutes, 0) = ?2 "
                    + "AND candle_time = (SELECT MAX(candle_time) FROM broker_market_candles "
                    + "                    WHERE trade_date = ?1 "
                    + "                      AND UPPER(COALESCE(candle_mode,'')) = 'INTRADAY' "
                    + "                      AND COALESCE(interval_minutes, 0) = ?2)")
                    .setParameter(1, ist.toLocalDate().toString())
                    .setParameter(2, intervalMinutes).getSingleResult();
                c.symbols = sym == null ? 0 : ((Number) sym).intValue();

                Object at = em.createNativeQuery(
                    "SELECT MAX(candle_time) FROM broker_market_candles "
                    + "WHERE trade_date = ?1 AND UPPER(COALESCE(candle_mode,'')) = 'INTRADAY' "
                    + "AND COALESCE(interval_minutes, 0) = ?2")
                    .setParameter(1, ist.toLocalDate().toString())
                    .setParameter(2, intervalMinutes).getSingleResult();
                c.measuredBucket = at == null ? null : String.valueOf(at);
            }

            // The denominator is what the FEED is subscribed to, asked of the feed itself.
            //
            // This counted rows in live_price_subscriptions, which is refreshed for TRACKED
            // symbols only - even in ALL_NSE_EQ mode, where it is written purely to keep the
            // "cannot receive live price" diagnostics working. It therefore reports the
            // watchlist, not the universe. On this database it held 18 rows while 1,291 symbols
            // were producing candles, so coverage measured against it reads 7,000% and the
            // check that exists to catch a starved feed could never fire again.
            //
            // Through a provider: DhanLivePriceService already holds a reference to this class,
            // so a hard dependency the other way is a construction cycle.
            DhanLivePriceService feed = livePriceProvider == null
                ? null : livePriceProvider.getIfAvailable();
            int subscribed = feed == null ? 0 : feed.subscribedInstrumentCount();
            if (subscribed <= 0) {
                // The feed has not subscribed yet, or is not present. Fall back to the table -
                // better a narrow denominator than none, and symbolsMeasurable() already treats
                // zero as "no judgement".
                Object want = em.createNativeQuery(
                    "SELECT COUNT(*) FROM live_price_subscriptions "
                    + "WHERE UPPER(COALESCE(status,'')) = 'SUBSCRIBED'").getSingleResult();
                subscribed = want == null ? 0 : ((Number) want).intValue();
            }
            c.expectedSymbols = subscribed;
        } catch (Exception e) {
            log.debug("[LiveCandles] Coverage check failed: {}", e.getMessage());
        }
        return c;
    }

    /**
     * Keep the measurement, not just the sentence.
     *
     * <p>The watchdog knew the 2026-11-30 session was starved and said so to the application log,
     * which scrolls away and lives on the server - so by the time anyone asked, the only way to
     * establish what had happened was to reconstruct the session by hand out of
     * broker_market_candles. A record that survives the session is the difference between
     * diagnosing a bad day and re-deriving it.
     *
     * <p>Upserted on (trade_date, interval_minutes), so the table is one row per session rather
     * than one per two-minute pass. {@code worst_coverage_pct} is kept alongside the latest
     * reading because a feed that dies at 11:00 and recovers by 15:00 looks healthy in a closing
     * measurement and was not; GREATEST/LEAST in SQL rather than a read-then-write here, so two
     * passes cannot race each other into losing the worse figure.
     *
     * <p>Never allowed to break the watchdog. A diagnostic that can fail the thing it observes is
     * worse than no diagnostic - the watchdog's own job is to keep reporting on a bad day.
     */
    private void recordCoverage(ZonedDateTime ist, Coverage c) {
        if (!c.symbolsMeasurable()) return;   // nothing measured, nothing worth recording
        // More symbols stored than "subscribed" means the denominator is the fallback watchlist
        // count (live_price_subscriptions), not the feed's universe - the ratio is meaningless
        // (1,291 of 12 is 10,758%) and overflowed coverage_pct NUMERIC(6,2) every two minutes
        // on the server. Nothing measured against the universe, nothing recorded.
        if (c.symbols > c.expectedSymbols) return;
        try {
            final String day = ist.toLocalDate().toString();
            final String now = ist.toLocalDateTime().format(CANDLE_TS);
            final double pct = Math.round(c.symbolFraction() * 10000.0) / 100.0;
            new TransactionTemplate(transactionManager).executeWithoutResult(tx ->
                em.createNativeQuery("""
                    INSERT INTO candle_coverage_log
                        (trade_date, interval_minutes, measured_bucket, expected_buckets,
                         stored_buckets, symbols_covered, symbols_subscribed, coverage_pct,
                         health_level, message, worst_coverage_pct, worst_at,
                         first_seen_at, updated_at)
                    VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?8,?11,?11,?11)
                    ON CONFLICT (trade_date, interval_minutes) DO UPDATE SET
                        measured_bucket = EXCLUDED.measured_bucket,
                        expected_buckets = EXCLUDED.expected_buckets,
                        stored_buckets = EXCLUDED.stored_buckets,
                        symbols_covered = EXCLUDED.symbols_covered,
                        symbols_subscribed = EXCLUDED.symbols_subscribed,
                        coverage_pct = EXCLUDED.coverage_pct,
                        health_level = EXCLUDED.health_level,
                        message = EXCLUDED.message,
                        worst_at = CASE
                            WHEN EXCLUDED.coverage_pct <
                                 COALESCE(candle_coverage_log.worst_coverage_pct, 999)
                            THEN EXCLUDED.updated_at ELSE candle_coverage_log.worst_at END,
                        worst_coverage_pct = LEAST(
                            COALESCE(candle_coverage_log.worst_coverage_pct, 999),
                            EXCLUDED.coverage_pct),
                        updated_at = EXCLUDED.updated_at
                    """)
                    .setParameter(1, day)
                    .setParameter(2, intervalMinutes)
                    .setParameter(3, c.measuredBucket)
                    .setParameter(4, c.expected)
                    .setParameter(5, c.stored)
                    .setParameter(6, c.symbols)
                    .setParameter(7, c.expectedSymbols)
                    .setParameter(8, pct)
                    .setParameter(9, healthLevel)
                    .setParameter(10, healthMessage)
                    .setParameter(11, now)
                    .executeUpdate());
        } catch (Exception e) {
            log.debug("[LiveCandles] Coverage record not written: {}", e.getMessage());
        }
    }

    private static final class Coverage {
        int expected, stored, missing;
        /** Distinct symbols in the newest stored bucket. */
        int symbols;
        /** Symbols the feed says it is subscribed to. */
        int expectedSymbols;
        /** The bucket the symbol count was taken on, so a thin reading can be placed in time. */
        String measuredBucket;

        /** Whether the universe is measurable at all - no subscriptions, no judgement. */
        boolean symbolsMeasurable() { return expectedSymbols > 0 && stored > 0; }

        double symbolFraction() {
            return expectedSymbols > 0 ? (double) symbols / (double) expectedSymbols : 0.0;
        }
    }

    /**
     * Whether the newest bucket covers too little of the subscribed universe to be called
     * complete. Visible for testing.
     *
     * <p>Returns false when there is nothing to judge against. An unmeasurable universe is not a
     * short one, and reporting a fault because the subscription table is empty would be the same
     * class of mistake as the one this check exists to fix.
     */
    static boolean universeIsShort(int symbols, int expectedSymbols, int storedBuckets,
                                   double floor) {
        if (expectedSymbols <= 0 || storedBuckets <= 0) return false;
        return (double) symbols / (double) expectedSymbols < floor;
    }

    /**
     * Folds one tick into its bucket. Called on the feed thread, so it does no I/O - the write
     * happens later on the scheduler.
     */
    public void onTick(String symbol, String tradingSymbol, String securityId, String exchangeSegment,
                       double ltp, double cumulativeVolume) {
        onTick("dhan", symbol, tradingSymbol, securityId, exchangeSegment, ltp, cumulativeVolume);
    }

    /**
     * A tick from {@code broker}. The Dhan feed calls the overload above; the quote poller for any
     * other Market Data broker calls this one, so its bars are labelled with the broker that
     * actually supplied them.
     */
    public void onTick(String broker, String symbol, String tradingSymbol, String securityId,
                       String exchangeSegment, double ltp, double cumulativeVolume) {
        if (!enabled || ltp <= 0 || securityId == null || securityId.isBlank()) return;
        final String brokerKey = brokerSql(broker);

        ZonedDateTime now = ZonedDateTime.now(IST);
        LocalTime t = now.toLocalTime();
        if (t.isBefore(SESSION_OPEN) || t.isAfter(SESSION_CLOSE)) return;

        LocalDateTime bucket = bucketStart(now.toLocalDateTime());
        String instrumentKey = exchangeSegment + ":" + securityId;
        String barKey = instrumentKey + "@" + bucket;

        // Volume for this bar is the growth in the day's cumulative figure while the bar was open.
        double barVolume = 0;
        if (cumulativeVolume > 0) {
            Double prev = lastCumulativeVolume.put(instrumentKey, cumulativeVolume);
            if (prev != null && cumulativeVolume >= prev) barVolume = cumulativeVolume - prev;
        }

        final double addVolume = barVolume;
        final double cumulative = Math.max(cumulativeVolume, 0);
        openBars.compute(barKey, (k, bar) -> {
            if (bar == null) {
                Bar fresh = new Bar(symbol, tradingSymbol, securityId, exchangeSegment, bucket, ltp,
                                    addVolume, cumulative);
                fresh.broker = brokerKey;
                return fresh;
            }
            bar.accept(ltp, addVolume, cumulative);
            return bar;
        });
        ticksApplied.incrementAndGet();
        lastTickMillis = System.currentTimeMillis();
    }

    /**
     * Writes out every bucket that can no longer receive ticks. Runs a minute after each boundary
     * so a tick arriving slightly late still lands in the right bar.
     */
    @Scheduled(fixedDelayString = "${livecandle.flush.interval.ms:60000}", initialDelay = 45000)
    public void flushCompletedBars() {
        if (!enabled || openBars.isEmpty()) return;

        LocalDateTime cutoff = bucketStart(LocalDateTime.now(IST));
        List<Bar> ready = new ArrayList<>();
        for (String key : new ArrayList<>(openBars.keySet())) {
            Bar bar = openBars.get(key);
            if (bar != null && bar.bucket.isBefore(cutoff)) {
                Bar removed = openBars.remove(key);   // remove first so a late tick starts a new bar
                if (removed != null) ready.add(removed);
            }
        }
        if (ready.isEmpty()) return;

        List<Bar> failed = persistAll(ready, "flush");
        // Put failures back rather than lose the bars; the next flush retries them.
        for (Bar bar : failed) openBars.putIfAbsent(bar.key(), bar);
        int stored = ready.size() - failed.size();
        if (stored > 0) {
            long total = barsWritten.addAndGet(stored);
            log.info("[LiveCandles] Stored {} completed {}-minute bar(s) ({} total today, {} ticks folded).",
                stored, intervalMinutes, total, ticksApplied.get());
        }
    }

    /**
     * Writes equity bars and index bars in SEPARATE transactions and returns what failed.
     *
     * <p>One transaction for both meant any failure on the index side - a missing table on a
     * database Flyway had not reached, a bad row - rolled back every stock bar beside it, and
     * the retry failed the same way each minute: the stock candles would silently stop being
     * stored because of the indices. Indices can now fail alone.
     */
    private List<Bar> persistAll(List<Bar> bars, String when) {
        List<Bar> equities = new ArrayList<>(), indices = new ArrayList<>();
        for (Bar b : bars) (isIndexSegment(b.exchangeSegment) ? indices : equities).add(b);
        List<Bar> failed = new ArrayList<>();
        for (List<Bar> group : List.of(equities, indices)) {
            if (group.isEmpty()) continue;
            try {
                new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
                    for (Bar bar : group) persist(bar);
                });
            } catch (Exception e) {
                failed.addAll(group);
                log.warn("[LiveCandles] {}: could not store {} {} bar(s): {}", when, group.size(),
                    group == indices ? "index" : "stock", e.getMessage());
            }
        }
        return failed;
    }

    /** One bar straight to the table - for the integration test of the write itself. */
    void writeBarForTest(String symbol, String securityId, String exchangeSegment, LocalDateTime bucket,
                         double price, double volume, double cumulative) {
        persist(new Bar(symbol, symbol, securityId, exchangeSegment, bucket, price, volume, cumulative));
    }

    /** Clears in-memory state after the close so a new session starts clean. */
    @Scheduled(cron = "0 45 15 * * MON-FRI", zone = "Asia/Kolkata")
    public void endOfSessionFlush() {
        if (!enabled) return;
        List<Bar> remaining = new ArrayList<>(openBars.values());
        openBars.clear();
        if (!remaining.isEmpty()) {
            List<Bar> failed = persistAll(remaining, "session close");
            log.info("[LiveCandles] Session close: stored {} final bar(s).", remaining.size() - failed.size());
        }
        lastCumulativeVolume.clear();
    }

    /**
     * Writes out every bar still being built, on the way down.
     *
     * <p>An open bar lives only in {@link #openBars} until its bucket closes, so stopping the
     * application mid-bucket loses it. At a 5-minute width that cost at most five minutes of
     * ticks and nobody noticed. At 60 it is up to 59 minutes for every tracked symbol - stopping
     * at 14:50 would have discarded the whole 14:15 bar. Spring runs this on orderly shutdown,
     * which is why STOP.bat now asks the process to close before it forces it: a {@code taskkill /F}
     * reaches no shutdown hook, and whatever is open at that moment is simply gone.
     *
     * <p>Partial by definition - the bucket had not finished - but the upsert is keyed on
     * candle_time, so when the session resumes or a backfill runs, the full bar replaces this one.
     */
    @PreDestroy
    public void flushOnShutdown() {
        if (!enabled) return;
        List<Bar> remaining = new ArrayList<>(openBars.values());
        openBars.clear();
        if (remaining.isEmpty()) return;
        List<Bar> failed = persistAll(remaining, "shutdown");
        log.info("[LiveCandles] Shutdown: wrote {} partial {}-minute bar(s) before exit{}.",
            remaining.size() - failed.size(), intervalMinutes,
            failed.isEmpty() ? "" : " (" + failed.size() + " lost)");
    }

    /**
     * Upsert on the same unique key the backfill uses, so a later historical fetch replaces these
     * provisional bars with the broker's official values instead of colliding with them.
     */
    private void persist(Bar bar) {
        String candleTime = bar.bucket.format(CANDLE_TS);
        String tradeDate = bar.bucket.toLocalDate().toString();
        boolean index = isIndexSegment(bar.exchangeSegment);
        // Index bars go to their own table: see V72__broker_index_candles.sql for why they must
        // not sit among the equities. Same columns and conflict key, so one statement serves both.
        String table = index ? INDEX_TABLE : "broker_market_candles";
        String kind = index ? "INDEX" : "EQUITY";
        org.hibernate.query.NativeQuery<?> q = em.createNativeQuery(
            "INSERT INTO " + table + " " +
            "(broker_name,broker_security_id,exchange,exchange_segment,segment,instrument_type," +
            " symbol,trading_symbol,candle_mode,interval_key,interval_minutes," +
            " candle_time,trade_date,open,high,low,close,volume,total_volume,source,data_type) " +
            // Inlined (sanitised) so the positional parameters below keep their numbers.
            "VALUES ('" + brokerSql(bar.broker) + "',?,'NSE',?,'" + kind + "','" + kind + "',?,?,'INTRADAY',?,?,?,?,?,?,?,?,?,?,'LIVE',?) " +
            "ON CONFLICT (broker_name,broker_security_id,exchange_segment,candle_mode,interval_key,candle_time) " +
            "DO UPDATE SET high=GREATEST(" + table + ".high,EXCLUDED.high)," +
            "              low=LEAST(" + table + ".low,EXCLUDED.low)," +
            "              close=EXCLUDED.close," +
            "              volume=EXCLUDED.volume," +
            // GREATEST, not EXCLUDED: a cumulative figure only ever grows, so a late or re-sent
            // write carrying an older reading must not lower what is already stored.
            "              total_volume=GREATEST(COALESCE(" + table + ".total_volume,0)," +
            "                                    COALESCE(EXCLUDED.total_volume,0))")
            .unwrap(org.hibernate.query.NativeQuery.class)
            .setParameter(1, bar.securityId)
            .setParameter(2, bar.exchangeSegment)
            .setParameter(3, bar.symbol)
            .setParameter(4, bar.tradingSymbol)
            .setParameter(5, intervalMinutes)
            .setParameter(6, intervalMinutes)
            .setParameter(7, candleTime)
            .setParameter(8, tradeDate)
            .setParameter(9, bar.open)
            .setParameter(10, bar.high)
            .setParameter(11, bar.low)
            .setParameter(12, bar.close)
            // An index has no traded volume on the feed. NULL says "not measured"; a 0 would
            // read as a measured session with nothing traded. Bound with an explicit type,
            // because an untyped null reaches PostgreSQL without one and the REAL column rejects it.
            .setParameter(13, index ? null : bar.volume, org.hibernate.type.StandardBasicTypes.DOUBLE)
            // volume = this bar's own slice; total_volume = the day's running total. They were
            // both the slice, which made total_volume a duplicate of a column beside it and left
            // the cumulative reading - the only one that survives a late connect - unstored.
            .setParameter(14, index ? null : bar.cumulativeVolume, org.hibernate.type.StandardBasicTypes.DOUBLE)
            .setParameter(15, (index ? "Live index " : "Live ") + intervalMinutes + "-minute candles");
        q.executeUpdate();
    }

    /**
     * Floors a timestamp to the start of its interval bucket, anchored at {@link #SESSION_OPEN}.
     *
     * <p>This used to floor on the minute-of-hour: {@code withMinute((getMinute()/step)*step)}.
     * At a 5-minute step that happened to agree with the exchange, because 09:15 is itself a
     * multiple of 5. At 60 it does not - it produces 09:00, 10:00, 11:00, while the session opens
     * at 09:15 and Dhan's own 60-minute candles are stamped 09:15, 10:15 ... 15:15. Two costs,
     * both silent: our bars would no longer share a candle_time with the broker's, so the upsert
     * key would stop matching and every day would hold two parallel sets of hourly rows instead
     * of one; and the price lookups seek FORWARD to the first bar at or after a time, so a 15:15
     * buy would find no bar at all (the last :00 bucket starts at 15:00, before it) and every
     * trade would be skipped. Anchoring on the session open makes both exact.
     */
    LocalDateTime bucketStart(LocalDateTime ts) {   // package-private: see LiveCandleBucketTest
        int step = intervalMinutes <= 0 ? 60 : intervalMinutes;
        LocalDateTime open = ts.toLocalDate().atTime(SESSION_OPEN);
        if (ts.isBefore(open)) return open;
        long since = java.time.Duration.between(open, ts).toMinutes();
        return open.plusMinutes((since / step) * step);
    }

    /** Snapshot for health/diagnostics. */
    public Map<String, Object> stats() {
        return Map.of(
            "enabled", enabled,
            "interval_minutes", intervalMinutes,
            "bucket_anchor", SESSION_OPEN.toString(),
            "open_bars", openBars.size(),
            "bars_written", barsWritten.get(),
            "ticks_folded", ticksApplied.get(),
            "health", healthLevel,
            "message", healthMessage);
    }

    /** One bar being built. Guarded by ConcurrentHashMap.compute, so mutation is single-threaded. */
    /** Broker key for inlining into SQL: only [a-z0-9_] survives. */
    static String brokerSql(String broker) {
        String k = broker == null ? "dhan" : broker.toLowerCase().replaceAll("[^a-z0-9_]", "");
        return k.isEmpty() ? "dhan" : k;
    }

    private static final class Bar {
        final String symbol, tradingSymbol, securityId, exchangeSegment;
        /** The broker whose ticks built this bar; written as broker_name. Was always 'dhan'. */
        String broker = "dhan";
        final LocalDateTime bucket;
        final double open;
        double high, low, close, volume;
        /**
         * The day's running total as of this bar's last tick.
         *
         * <p>The feed reports volume cumulatively, so this is an absolute figure rather than a
         * sum of anything - and that is precisely what makes it survivable. A bar's own volume
         * is a DIFFERENCE between two readings, so the first reading after the socket connects
         * has nothing to subtract from and contributes zero: connect at 09:50 and every share
         * traded before then is simply absent from the deltas, with nothing to say so. The
         * cumulative figure already contains that turnover, so the day's last reading is the
         * day's true volume no matter when this process started listening.
         */
        double cumulativeVolume;

        Bar(String symbol, String tradingSymbol, String securityId, String exchangeSegment,
            LocalDateTime bucket, double price, double volume, double cumulativeVolume) {
            this.symbol = symbol;
            this.tradingSymbol = tradingSymbol;
            this.securityId = securityId;
            this.exchangeSegment = exchangeSegment;
            this.bucket = bucket;
            this.open = price;
            this.high = price;
            this.low = price;
            this.close = price;
            this.volume = volume;
            this.cumulativeVolume = cumulativeVolume;
        }

        void accept(double price, double addVolume, double cumulative) {
            if (price > high) high = price;
            if (price < low) low = price;
            close = price;
            volume += addVolume;
            // Monotonic in the feed, but a re-sent or out-of-order packet must never walk the
            // day's total backwards - that would under-report the session on the daily fold.
            if (cumulative > cumulativeVolume) cumulativeVolume = cumulative;
        }

        String key() { return exchangeSegment + ":" + securityId + "@" + bucket; }
    }
    // ══ End-of-day daily candle ═════════════════════════════════════════════
    //
    // Nothing wrote a DAILY candle for today. The only writer of daily bars was the historical
    // backfill, so a session existed as intraday bars and nothing else until somebody ran a
    // fetch - and if nobody did, that session simply had no daily candle, ever.
    //
    // Everything downstream reads daily bars: the entry tests, the 20-session volume average,
    // the previous close, the charts. So a live session the platform had watched tick by tick
    // was still unscreenable the next morning. The read-time fold that papers over this
    // (StockTrackerService.gapBars) rebuilds the same bar on every request, holds it in memory
    // only, and cannot be backfilled against or audited.
    //
    // This closes the loop: once the session is over, the day's intraday bars are aggregated
    // into one daily candle and stored. Written with source LIVE_EOD and the same upsert key
    // the backfill uses, so an official fetch later overwrites it with the broker's own values -
    // these are a stand-in until that happens, never a replacement for it.

    /**
     * Fold today's intraday bars into one daily candle per symbol, after the close.
     *
     * <p>Runs every ten minutes from 15:40 to 18:00 IST on weekdays rather than once, because a
     * single shot at a fixed minute is one restart away from being missed for that day and a
     * missed day is exactly what this exists to prevent. The write is an upsert, so repeating it
     * costs nothing and corrects itself if late ticks landed after the first run.
     */
    @Scheduled(cron = "0 40/10 15-18 * * MON-FRI", zone = "Asia/Kolkata")
    public void writeDailyCloseCandles() {
        if (!dailyCloseEnabled) return;
        try {
            String today = LocalDate.now(IST).toString();
            int written = writeDailyCandlesFor(today);
            if (written > 0) {
                log.info("[EodCandle] Daily candle stored for {} symbol(s) on {}", written, today);
            }
        } catch (Exception e) {
            log.warn("[EodCandle] Daily close write failed: {}", e.getMessage());
        }
    }

    /**
     * Aggregate one session's intraday bars into a daily candle per symbol.
     *
     * <p>Open is the first bar's open, close the last bar's close, high and low the extremes,
     * volume the sum - the same arithmetic a broker applies, over the bars this process built
     * itself. Returns how many symbols were written.
     *
     * <p>Grouped by bar width as well as symbol, and only one width is kept: a day holding both
     * 60- and 120-minute bars would otherwise report roughly twice the volume it traded. The
     * width currently being written wins; failing that, the finest the session has.
     */
    /**
     * Fold a session's intraday candles into one daily bar.
     *
     * <p>A stand-in, not the authority: it exists so a session that has closed has SOMETHING
     * before the broker's own daily bars arrive the next morning. The upsert below refuses to
     * overwrite a real bar, and the official backfill overwrites these.
     *
     * <p>Volume is written as NULL when the ticks summed to nothing, never as 0.
     *
     * <p>That distinction decides whether a strategy is right or quietly wrong. The live feed
     * does not always carry volume, and a zero written into a real-looking bar is not "no volume
     * recorded" to any rule that reads it - it is a measured zero. Every "Current Day Volume >
     * 20-day average" test then fails, correctly by arithmetic and wrongly in fact, and the
     * screen shows a thin list with nothing to say why. Measured on 27 Nov 2026: 1,304 bars
     * written with a genuine close and a volume of zero. NULL makes the same bar visibly
     * unmeasurable, which the fallback in the uploaded-stock view already knows how to report.
     */
    /**
     * Marks a daily bar as folded from intraday rather than fetched from the broker.
     *
     * <p>Must stay identical to StartupSyncService.DERIVED_DAILY_TYPE, which is what the
     * gap-filling fetch tests to decide which sessions it has REALLY got.
     *
     * <p>These rows used to be written as plain 'CANDLE', indistinguishable from an official
     * bar. newestBrokerDailySession() therefore counted a tick-folded session as fetched, and
     * the next morning's gap fill started AFTER it - so any earlier session that also only had
     * a folded bar was never asked for again, and kept its partial coverage and missing volume
     * indefinitely. That is precisely the hole the gap fill was widened to close, defeated by a
     * row that merely looked official.
     */
    static final String DERIVED_DAILY_TYPE = "Daily Candles (derived from intraday)";

    /**
     * The fold statement, hoisted so a test can read it.
     *
     * <p>It was unreadable from a test and therefore untested, and it was WRONG: it wrote the
     * string 'DAY' into interval_key, an INTEGER column, so every execution threw
     * "invalid input syntax for type integer" straight into the catch below. The fold never
     * wrote a row in its entire life, and nothing said so - the only trace was a warn line.
     */
    static final String DAILY_FOLD_SQL =
    "INSERT INTO broker_market_candles "
        + "(broker_name,broker_security_id,exchange,exchange_segment,segment,instrument_type,"
        + " symbol,trading_symbol,candle_mode,interval_key,interval_minutes,"
        + " candle_time,trade_date,open,high,low,close,volume,total_volume,source,data_type) "
        + "SELECT z.broker_name, z.security_id, 'NSE', z.exchange_segment, 'EQUITY', 'EQUITY', "
        // interval_key is an INTEGER column and this wrote the string 'DAY', so every
        // execution failed with "invalid input syntax for type integer" and was swallowed
        // by the catch below. This fold has therefore never written a single row. 0 is
        // what every daily bar in the table already carries.
        //
        // candle_time was 'T15:30:00' while the broker's own daily bars are stamped
        // 'T00:00:00'. Both are part of the conflict key, so even once the cast was fixed
        // a folded bar could not COLLIDE with the official one - it would have inserted a
        // SECOND daily row for the same symbol and date, and the DO NOTHING below, whose
        // whole purpose is "never overwrite the broker's own bar", would never have fired.
        // Sharing the stamp is what makes that guard work.
        + "       z.symbol, z.trading_symbol, 'DAILY', 0, 1440, "
        + "       z.trade_date || 'T00:00:00', z.trade_date, "
        + "       z.open, z.high, z.low, z.close, z.vol, z.vol, 'LIVE_EOD', "
        + "       '" + DERIVED_DAILY_TYPE + "' "
        + "FROM ("
        + "  SELECT broker_name, broker_security_id AS security_id, exchange_segment, symbol, "
        + "         trading_symbol, trade_date, "
        + "         (ARRAY_AGG(open  ORDER BY candle_time ASC))[1]  AS open, "
        + "         (ARRAY_AGG(close ORDER BY candle_time DESC))[1] AS close, "
        + "         MAX(high) AS high, MIN(low) AS low, "
        // The day's volume is the LAST cumulative reading, not the sum of the bars'
        // deltas. Summing deltas silently omits everything traded before the feed's
        // first tick for that instrument, because a delta needs a previous reading to
        // subtract from and the first one has none. Only rows this class wrote carry a
        // cumulative total_volume (source='LIVE'); the broker's own intraday bars hold
        // a per-bar figure there, so those still have to be summed.
        + "         NULLIF(COALESCE("
        + "           MAX(CASE WHEN source = 'LIVE' THEN NULLIF(total_volume, 0) END), "
        + "           SUM(COALESCE(total_volume, volume))"
        + "         ), 0) AS vol, "
        + "         ROW_NUMBER() OVER (PARTITION BY broker_security_id, exchange_segment "
        + "           ORDER BY (COALESCE(interval_minutes,0) = :pref) DESC, "
        + "                    COALESCE(interval_minutes,0) ASC) AS pick "
        + "  FROM broker_market_candles "
        + "  WHERE UPPER(COALESCE(candle_mode,'')) = 'INTRADAY' "
        + "    AND trade_date = :d AND close IS NOT NULL AND close > 0 "
        + "  GROUP BY broker_name, broker_security_id, exchange_segment, symbol, trading_symbol, "
        + "           trade_date, COALESCE(interval_minutes,0)"
        + ") z WHERE z.pick = 1 "
        // Never overwrite the broker's own daily bar with one built from ticks. A row
        // already here from the backfill is the authority; this only fills a hole.
        + "ON CONFLICT (broker_name,broker_security_id,exchange_segment,candle_mode,"
        + "interval_key,candle_time) DO NOTHING";

    /** Live NSE index bars - kept out of broker_market_candles (V72). */
    static final String INDEX_TABLE = "broker_index_candles";

    /** Dhan's live-feed segment for indices; NSE_I is the same thing as the instrument master spells it. */
    static boolean isIndexSegment(String exchangeSegment) {
        return "IDX_I".equalsIgnoreCase(exchangeSegment) || "NSE_I".equalsIgnoreCase(exchangeSegment);
    }

    /**
     * The same fold over the index table. Index bars have no volume, so the day's volume stays
     * NULL - the official figure, with turnover, arrives from NSE's all-index file into index_data.
     */
    static final String INDEX_DAILY_FOLD_SQL = DAILY_FOLD_SQL
        .replace("broker_market_candles", INDEX_TABLE)
        .replace("'NSE', z.exchange_segment, 'EQUITY', 'EQUITY'", "'NSE', z.exchange_segment, 'INDEX', 'INDEX'");

    /** Weekly and monthly bars are derived here too; kept distinct from the daily marker. */
    static final String DERIVED_PERIOD_TYPE = "Period Candles (derived from daily)";

    /**
     * Fold a run of daily bars into one WEEKLY or MONTHLY candle.
     *
     * <p>Built from DAILY rows rather than from intraday, so a period candle inherits whatever
     * the daily layer holds - the broker's own bars where they exist, the derived ones where
     * they do not - instead of being limited to the symbols the live feed happened to tick.
     *
     * <p>Volume is SUMMED across the period, unlike the daily fold which takes the last
     * cumulative reading. A daily bar's volume is already that session's total, so adding them
     * is the whole-period figure; taking a maximum would report the busiest single day as the
     * week's volume.
     *
     * <p>DO UPDATE, not DO NOTHING - the opposite of the daily fold, and deliberately. A daily
     * bar from the broker is an authority that must never be overwritten by one built from
     * ticks. A period bar has no such authority: it is a summary of rows that may still be
     * backfilled, so a later run has to be able to correct it. The guard in the WHERE clause
     * keeps that from reaching anything the broker supplied.
     */
    static final String PERIOD_FOLD_SQL =
    "INSERT INTO broker_market_candles "
        + "(broker_name,broker_security_id,exchange,exchange_segment,segment,instrument_type,"
        + " symbol,trading_symbol,candle_mode,interval_key,interval_minutes,"
        + " candle_time,trade_date,open,high,low,close,volume,total_volume,source,data_type) "
        + "SELECT z.broker_name, z.security_id, 'NSE', z.exchange_segment, 'EQUITY', 'EQUITY', "
        + "       z.symbol, z.trading_symbol, :mode, 0, :mins, "
        // Stamped on the period's CLOSING session, so a weekly bar sorts and joins beside the
        // daily bar of the day it closed on rather than floating at the start of the week.
        + "       :to || 'T00:00:00', :to, "
        + "       z.open, z.high, z.low, z.close, z.vol, z.vol, 'LIVE_PERIOD', "
        + "       '" + DERIVED_PERIOD_TYPE + "' "
        + "FROM ("
        + "  SELECT broker_name, broker_security_id AS security_id, exchange_segment, symbol, trading_symbol, "
        + "         (ARRAY_AGG(open  ORDER BY trade_date ASC))[1]  AS open, "
        + "         (ARRAY_AGG(close ORDER BY trade_date DESC))[1] AS close, "
        + "         MAX(high) AS high, MIN(low) AS low, "
        + "         NULLIF(SUM(COALESCE(volume, 0)), 0) AS vol "
        + "    FROM broker_market_candles "
        + "   WHERE UPPER(COALESCE(candle_mode,'')) = 'DAILY' "
        + "     AND trade_date >= :from AND trade_date <= :to "
        + "     AND close IS NOT NULL AND close > 0 "
        + "   GROUP BY broker_name, broker_security_id, exchange_segment, symbol, trading_symbol"
        + ") z "
        + "ON CONFLICT (broker_name,broker_security_id,exchange_segment,candle_mode,"
        + "interval_key,candle_time) DO UPDATE SET "
        + "  open = EXCLUDED.open, high = EXCLUDED.high, low = EXCLUDED.low, "
        + "  close = EXCLUDED.close, volume = EXCLUDED.volume, "
        + "  total_volume = EXCLUDED.total_volume "
        // Only ever correct a row this fold wrote. Anything the broker supplied stays as it is.
        + "WHERE broker_market_candles.data_type = '" + DERIVED_PERIOD_TYPE + "'";

    /**
     * Whether {@code d} is the last trading day of its calendar week.
     *
     * <p>Static and taking the calendar as a predicate so it can be tested without a database.
     * The point of asking rather than hard-coding Friday: when Friday is an exchange holiday the
     * week closes on Thursday, and a weekly candle written on a day the market never opened -
     * or not written at all - is a hole that only shows up weeks later.
     */
    static boolean isLastTradingDayOfWeek(java.util.function.Predicate<LocalDate> isTradingDay,
                                          LocalDate d) {
        LocalDate end = d.with(java.time.DayOfWeek.SUNDAY);
        for (LocalDate x = d.plusDays(1); !x.isAfter(end); x = x.plusDays(1)) {
            if (isTradingDay.test(x)) return false;
        }
        return true;
    }

    /** Whether {@code d} is the last trading day of its calendar month. Same reasoning. */
    static boolean isLastTradingDayOfMonth(java.util.function.Predicate<LocalDate> isTradingDay,
                                           LocalDate d) {
        LocalDate end = d.withDayOfMonth(d.lengthOfMonth());
        for (LocalDate x = d.plusDays(1); !x.isAfter(end); x = x.plusDays(1)) {
            if (isTradingDay.test(x)) return false;
        }
        return true;
    }

    /**
     * Write the weekly and monthly bars on the sessions that close those periods.
     *
     * <p>Runs on the same repeating schedule as the daily fold and for the same reason: one shot
     * at a fixed minute is one restart away from losing that period, and a missing weekly bar is
     * not noticed until something reads it. The write is an upsert, so repetition is free.
     *
     * <p>Ordered after the daily fold within the hour - 15:50 against 15:40 - because a weekly
     * bar built before today's daily bar exists would close on yesterday.
     */
    @Scheduled(cron = "0 50/10 15-18 * * MON-FRI", zone = "Asia/Kolkata")
    public void writePeriodCloseCandles() {
        if (!dailyCloseEnabled) return;
        try {
            MarketCalendarService cal = calendarProvider.getIfAvailable();
            if (cal == null) return;
            LocalDate today = LocalDate.now(IST);
            if (!cal.isTradingDay(today)) return;

            if (isLastTradingDayOfWeek(cal::isTradingDay, today)) {
                LocalDate from = today.with(java.time.DayOfWeek.MONDAY);
                int n = writePeriodCandlesFor("WEEKLY", 7 * 1440, from, today);
                if (n > 0) log.info("[EodCandle] Weekly candle stored for {} symbol(s), {} to {}",
                    n, from, today);
            }
            if (isLastTradingDayOfMonth(cal::isTradingDay, today)) {
                LocalDate from = today.withDayOfMonth(1);
                int n = writePeriodCandlesFor("MONTHLY", 30 * 1440, from, today);
                if (n > 0) log.info("[EodCandle] Monthly candle stored for {} symbol(s), {} to {}",
                    n, from, today);
            }
        } catch (Exception e) {
            log.warn("[EodCandle] Period close write failed: {}", e.getMessage());
        }
    }

    /** Visible for operations: rebuild one period's candle by hand. */
    public int writePeriodCandlesFor(String mode, int nominalMinutes, LocalDate from, LocalDate to) {
        if (mode == null || from == null || to == null || from.isAfter(to)) return 0;
        try {
            return new TransactionTemplate(transactionManager).execute(status ->
                em.createNativeQuery(PERIOD_FOLD_SQL)
                    .setParameter("mode", mode)
                    .setParameter("mins", nominalMinutes)
                    .setParameter("from", from.toString())
                    .setParameter("to", to.toString())
                    .executeUpdate());
        } catch (Exception e) {
            log.warn("[EodCandle] Could not write {} candles for {}..{}: {}",
                mode, from, to, e.getMessage());
            return 0;
        }
    }

    public int writeDailyCandlesFor(String tradeDate) {
        if (tradeDate == null || tradeDate.isBlank()) return 0;
        writeIndexDailyCandlesFor(tradeDate);
        try {
            return new TransactionTemplate(transactionManager).execute(status ->
                em.createNativeQuery(
                DAILY_FOLD_SQL)
                .setParameter("d", tradeDate)
                .setParameter("pref", intervalMinutes)
                .executeUpdate());
        } catch (Exception e) {
            log.warn("[EodCandle] Could not write daily candles for {}: {}", tradeDate, e.getMessage());
            return 0;
        }
    }

    /** Index daily bars from the day's live index bars. Separate count: never mixed into the equity one. */
    int writeIndexDailyCandlesFor(String tradeDate) {
        try {
            Integer n = new TransactionTemplate(transactionManager).execute(status ->
                em.createNativeQuery(INDEX_DAILY_FOLD_SQL)
                .setParameter("d", tradeDate)
                .setParameter("pref", intervalMinutes)
                .executeUpdate());
            if (n != null && n > 0) log.info("[EodCandle] Index daily candle stored for {} index(es) on {}", n, tradeDate);
            return n == null ? 0 : n;
        } catch (Exception e) {
            log.warn("[EodCandle] Could not write index daily candles for {}: {}", tradeDate, e.getMessage());
            return 0;
        }
    }

    /**
     * Warn when a configured trade time does not land on a bar start.
     *
     * <p>The class note says the bar width "is not a free number", because every intraday price
     * lookup seeks the first bar at or AFTER the time it is given. A time that is not a bar
     * start therefore does not fail - it silently resolves to the next one, and the chart shows
     * a trade entered or exited at a different moment from the one configured. With 60-minute
     * bars every :15 time happened to work; at 120 minutes only every other one does.
     *
     * <p>Reported at startup, once, naming the times that do not fit and what they resolve to.
     */
    @jakarta.annotation.PostConstruct
    public void checkTradeTimesAlignToBars() {
        if (!enabled || intervalMinutes <= 0) return;
        try {
            java.time.LocalTime open = java.time.LocalTime.of(9, 15);
            java.util.List<String> starts = new ArrayList<>();
            for (java.time.LocalTime t = open; !t.isAfter(java.time.LocalTime.of(15, 30));
                 t = t.plusMinutes(intervalMinutes)) {
                starts.add(t.toString().substring(0, 5));
            }
            log.info("[LiveCandles] {}-minute bars start at {}", intervalMinutes,
                     String.join(", ", starts));

            for (String[] cfg : new String[][]{
                    {"top10.trade.buy_time",  appConfig.getString("top10.trade.buy_time", "15:15")},
                    {"top10.trade.sell_time", appConfig.getString("top10.trade.sell_time", "15:15")},
                    {"volbreakout.finalize.time",
                     appConfig.getString("volbreakout.finalize.time", "15:15")}}) {
                String value = cfg[1];
                if (value == null || value.length() != 5 || value.charAt(2) != ':') continue;
                if (starts.contains(value)) continue;
                String lands = starts.stream().filter(x -> x.compareTo(value) >= 0)
                    .findFirst().orElse("after the close - no bar at all");
                log.warn("[LiveCandles] {} is {}, which is not a {}-minute bar start. "
                       + "A price lookup at that time resolves to {}. Either move the setting to "
                       + "a bar start or change livecandle.interval.minutes.",
                       cfg[0], value, intervalMinutes, lands);
            }
        } catch (Exception e) {
            log.debug("[LiveCandles] Trade-time alignment check skipped: {}", e.getMessage());
        }
    }

}
