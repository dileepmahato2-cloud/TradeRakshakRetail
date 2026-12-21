package com.traderakshak.service;

import com.traderakshak.broker.BrokerAccounts;
import com.traderakshak.broker.BrokerModels;
import com.traderakshak.broker.BrokerModels.OptionLeg;
import com.traderakshak.broker.BrokerRole;
import com.traderakshak.broker.MarketDataProvider;
import com.traderakshak.util.DateUtil;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.ToIntFunction;

/**
 * F&amp;O Volume Sell Signals: the scan of the F&amp;O stocks, and the figures shown beside a signal.
 *
 * <p>For every NSE F&amp;O stock, on the daily candle, the first three of the four conditions:
 * <ol>
 *   <li>today's cumulative volume &gt; the average volume of the previous 20 full sessions,</li>
 *   <li>today's cumulative volume &gt; the previous session's full volume,</li>
 *   <li>the price &lt; the previous session's close.</li>
 * </ol>
 * {@link FnoStochSellService} adds the Stochastic RSI condition and owns the section: it decides and
 * stores every signal. This class finds the candidates, and for a signal picks the first listed
 * PUT strike below its price, in the current month's expiry - or the next month's when fewer than
 * {@value #MIN_TRADING_DAYS_TO_EXPIRY} trading days are left - with premium and OI from an option
 * chain read in the background.
 *
 * <p>Until 2026-12-14 the three conditions alone were a second list with its own 15:15 lock
 * (tables fno_volume_sell_*). It is no longer written; what it stored is still there.
 *
 * <p><b>Brokers.</b> Live quotes and option chains come from the broker selected for the Market
 * Data role, with its failover order - not from Dhan by name. The F&amp;O stock list, expiries,
 * lot sizes and listed strikes are exchange facts read from the NSE contract list
 * ({@code dhan_instruments}, filled from the public scrip master; no login involved).
 */
@Slf4j
@Service
public class FnoVolumeSellService {

    static final LocalTime MARKET_OPEN = LocalTime.of(9, 15);
    static final LocalTime MARKET_CLOSE = LocalTime.of(15, 30);
    static final int LOOKBACK = 20;
    static final int MIN_TRADING_DAYS_TO_EXPIRY = 5;
    /** A contract list older than this is flagged on screen: lot sizes and expiries move. */
    static final int CONTRACT_LIST_STALE_DAYS = 7;

    @PersistenceContext
    private EntityManager em;

    private final MarketCalendarService calendar;
    private final BrokerAccounts accounts;
    private final TransactionTemplate tx;

    /**
     * Option chains of today's signals, by symbol|expiry. A chain is one broker request per stock
     * (Dhan: one every 3 s), far too slow to read inside a page request, so a background job keeps
     * these fresh and the screen reads them.
     */
    private record CachedChain(long fetchedMs, BrokerModels.OptionChain chain, String broker, String error) {}
    private final Map<String, CachedChain> liveChains = new ConcurrentHashMap<>();
    private volatile LocalDate liveChainsDay = null;
    /** Today's signals, as {@link FnoStochSellService} last reported them: what the job below reads chains for. */
    private record Watched(LocalDate day, List<Candidate> list) {}
    private volatile Watched watched = new Watched(LocalDate.MIN, List.of());
    /** Older than this, a live chain is re-read; older than {@link #LIVE_CHAIN_MAX_AGE_MS}, not shown. */
    static final long LIVE_CHAIN_REFRESH_MS = 3 * 60_000L;
    static final long LIVE_CHAIN_MAX_AGE_MS = 15 * 60_000L;
    /** Chains read per background pass: with Dhan's 3 s spacing, about 40 s of requests. */
    static final int LIVE_CHAINS_PER_PASS = 12;
    private final AtomicBoolean liveRefreshing = new AtomicBoolean(false);
    /** Own thread: the default scheduler has one, and a 40 s pass would hold up every other job. */
    private final ExecutorService liveExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "fno-live-chains");
        t.setDaemon(true);
        return t;
    });

    /**
     * The secondary layer (OI buildup, confidence score, PE suggestion, outcome). It is handed
     * the rows this service has already decided on and only adds keys to them; see FnoSellRules.
     */
    private final FnoSellEnrichmentService enricher;

    public FnoVolumeSellService(MarketCalendarService calendar, BrokerAccounts accounts, TransactionTemplate tx,
                                FnoSellEnrichmentService enricher) {
        this.calendar = calendar;
        this.accounts = accounts;
        this.tx = tx;
        this.enricher = enricher;
    }

    /** The option chain read in the last few minutes for "SYMBOL|expiry", or null. */
    private BrokerModels.OptionChain recentChain(String key) {
        CachedChain hit = liveChains.get(key);
        return hit == null || hit.chain() == null || System.currentTimeMillis() - hit.fetchedMs() >= LIVE_CHAIN_MAX_AGE_MS
            ? null : hit.chain();
    }

    /** Secondary layer on rows the existing rule produced. A failure here never touches the rows' own fields. */
    private void addSecondaryLayer(LocalDate day, LocalDateTime now, List<Map<String, Object>> rows) {
        try {
            enricher.observe(day, rows.stream().map(r -> String.valueOf(r.get("symbol"))).toList(), now.toLocalTime());
            enricher.enrich(day, now, rows, this::recentChain);
        } catch (Exception e) {
            log.debug("[FnoVolumeSell] Secondary layer skipped: {}", e.getMessage());
        }
    }

    // ── Pure rules (unit-tested) ─────────────────────────────────────────────

    /** One stock that passed all three conditions. */
    public record Candidate(String symbol, String sector, double price, double prevClose, double changePct,
                            double volume, double prevVolume, double avgVolume20, double relativeVolume,
                            String quoteTime) {}

    /**
     * The three conditions. {@code pastNewestFirst} holds [close, volume] of the previous full
     * sessions, newest first; it needs {@value #LOOKBACK} of them. Returns null when the stock does
     * not qualify or cannot be judged.
     */
    public static Candidate evaluate(String symbol, String sector, double price, double volume,
                              List<double[]> pastNewestFirst, String quoteTime) {
        if (price <= 0 || volume <= 0 || pastNewestFirst == null || pastNewestFirst.size() < LOOKBACK) return null;
        double sum = 0;
        for (int i = 0; i < LOOKBACK; i++) {
            double v = pastNewestFirst.get(i)[1];
            if (v <= 0) return null;               // a session with no recorded volume cannot be averaged
            sum += v;
        }
        double avg20 = sum / LOOKBACK;
        double prevClose = pastNewestFirst.get(0)[0];
        double prevVolume = pastNewestFirst.get(0)[1];
        if (prevClose <= 0) return null;
        boolean rvol = volume > avg20;
        boolean moreThanYesterday = volume > prevVolume;
        boolean lowerClose = price < prevClose;
        if (!(rvol && moreThanYesterday && lowerClose)) return null;
        return new Candidate(symbol, sector, price, prevClose, round2((price - prevClose) / prevClose * 100.0),
            volume, prevVolume, Math.round(avg20), round2(volume / avg20), quoteTime);
    }

    /**
     * The current month's expiry - the first on or after {@code today} - unless fewer than
     * {@value #MIN_TRADING_DAYS_TO_EXPIRY} trading days are left to it, then the next one.
     * Trading days left counts the sessions after today up to and including expiry day.
     */
    static LocalDate chooseExpiry(List<LocalDate> expiries, LocalDate today, ToIntFunction<LocalDate> tradingDaysLeft) {
        List<LocalDate> upcoming = expiries.stream().filter(d -> !d.isBefore(today)).sorted().distinct().toList();
        if (upcoming.isEmpty()) return null;
        LocalDate current = upcoming.get(0);
        if (tradingDaysLeft.applyAsInt(current) >= MIN_TRADING_DAYS_TO_EXPIRY) return current;
        return upcoming.size() > 1 ? upcoming.get(1) : null;
    }

    /** The highest listed strike strictly below {@code spot}: the first OTM put. */
    static Double firstStrikeBelow(java.util.Collection<Double> strikes, double spot) {
        Double best = null;
        for (Double s : strikes) if (s != null && s < spot && (best == null || s > best)) best = s;
        return best;
    }

    /** The PE leg at the first listed strike below {@code spot}, from the broker's chain. */
    static OptionLeg firstOtmPut(List<OptionLeg> legs, double spot) {
        OptionLeg best = null;
        for (OptionLeg l : legs) {
            if (!"PE".equals(l.optionType()) || l.strike() >= spot) continue;
            if (best == null || l.strike() > best.strike()) best = l;
        }
        return best;
    }

    // ── Market data of today's signals ───────────────────────────────────────

    void watch(LocalDate day, List<Candidate> signals) { watched = new Watched(day, List.copyOf(signals)); }

    /**
     * Every minute in market hours: read the option chain of each of today's signals whose chain is
     * missing or older than three minutes, and the quotes behind the secondary layer. Hands off to
     * its own thread at once.
     */
    @Scheduled(fixedDelay = 60_000, initialDelay = 120_000)
    public void refreshLiveChains() {
        LocalDateTime now = LocalDateTime.now(DateUtil.IST);
        LocalDate today = now.toLocalDate();
        if (now.toLocalTime().isBefore(MARKET_OPEN) || !now.toLocalTime().isBefore(MARKET_CLOSE)) return;
        Watched w = watched;
        if (!w.day().equals(today) || w.list().isEmpty() || !calendar.isTradingDay(today)) return;
        if (!liveRefreshing.compareAndSet(false, true)) return;
        try {
            liveExecutor.submit(() -> {
                try {
                    readLiveChains(today, w.list());
                } catch (Exception e) {
                    log.debug("[FnoVolumeSell] Live option chains not refreshed: {}", e.getMessage());
                } finally {
                    liveRefreshing.set(false);
                }
            });
        } catch (Exception e) {
            liveRefreshing.set(false);
        }
    }

    void readLiveChains(LocalDate today, List<Candidate> signals) {
        if (!today.equals(liveChainsDay)) {
            liveChains.clear();
            liveChainsDay = today;
        }
        List<String> listed = signals.stream().map(Candidate::symbol).distinct().toList();
        try {
            enricher.refreshMarket(today, listed);
        } catch (Exception e) {
            log.debug("[FnoVolumeSell] Secondary-layer market data skipped: {}", e.getMessage());
        }
        Map<String, ContractInfo> contracts = tx.execute(st -> contracts(listed, today));
        long nowMs = System.currentTimeMillis();
        // Never read first, then the stalest; ties in the given order.
        List<String[]> due = new ArrayList<>();
        for (String symbol : listed) {
            LocalDate expiry = expiryFor(contracts == null ? null : contracts.get(symbol), today);
            if (expiry == null) continue;
            CachedChain hit = liveChains.get(symbol + "|" + expiry);
            if (hit != null && nowMs - hit.fetchedMs() < LIVE_CHAIN_REFRESH_MS) continue;
            due.add(new String[]{symbol, expiry.toString(), String.valueOf(hit == null ? 0 : hit.fetchedMs())});
        }
        due.sort(Comparator.comparingLong(a -> Long.parseLong(a[2])));
        int n = 0;
        for (String[] d : due) {
            if (n++ >= LIVE_CHAINS_PER_PASS || !LocalTime.now(DateUtil.IST).isBefore(MARKET_CLOSE)) break;
            LocalDate expiry = LocalDate.parse(d[1]);
            try {
                final String[] servedBy = new String[1];
                BrokerModels.OptionChain chain = accounts.registry().call(BrokerAccounts.SYSTEM_USER_ID, BrokerRole.MARKET_DATA,
                    MarketDataProvider.class, "fno-volume-sell-live-chain", p -> {
                        servedBy[0] = p.key();
                        return p.optionChain(accounts.active(BrokerAccounts.SYSTEM_USER_ID, p.key()), d[0], expiry);
                    });
                liveChains.put(d[0] + "|" + d[1], new CachedChain(System.currentTimeMillis(), chain, servedBy[0], null));
            } catch (Exception e) {
                liveChains.put(d[0] + "|" + d[1], new CachedChain(System.currentTimeMillis(), null, null, e.getMessage()));
            }
        }
    }

    /**
     * The option columns and the secondary layer for signals of {@code day}, in the given order,
     * worked out on the price and volume each candidate carries. No broker is called.
     */
    List<Map<String, Object>> describe(LocalDate day, LocalDateTime now, List<Candidate> signals) {
        if (signals.isEmpty()) return List.of();
        Map<String, ContractInfo> contracts = contracts(signals.stream().map(Candidate::symbol).toList(), day);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Candidate c : signals) rows.add(optionFields(c, contracts.get(c.symbol()), day));
        addSecondaryLayer(day, now, rows);
        return rows;
    }

    /** As {@link #describe} for a day that is over: the strike only. Premium, OI and the score need that day's live data. */
    List<Map<String, Object>> describeRebuilt(LocalDate day, List<Candidate> signals) {
        if (signals.isEmpty()) return List.of();
        Map<String, ContractInfo> contracts = contracts(signals.stream().map(Candidate::symbol).toList(), day);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Candidate c : signals) {
            ContractInfo info = contracts.get(c.symbol());
            Map<String, Object> row = baseRow(c);
            LocalDate expiry = expiryFor(info, day);
            row.put("option_type", "PE");
            if (expiry != null) {
                row.put("expiry", expiry.toString());
                row.put("trading_days_left", calendar.tradingDays(day.plusDays(1), expiry).size());
                row.put("lot_size", info.lotSize().get(expiry));
                row.put("strike", firstStrikeBelow(info.putStrikes().get(expiry), c.price()));
            }
            row.put("option_status", "This day was worked out later from stored candles: premium, OI and score were not recorded.");
            rows.add(row);
        }
        return rows;
    }

    /** The expiry the rules choose for a stock today, or null when its contract list has none. */
    private LocalDate expiryFor(ContractInfo info, LocalDate today) {
        if (info == null || info.putStrikes().isEmpty()) return null;
        return chooseExpiry(new ArrayList<>(info.putStrikes().keySet()), today,
            d -> calendar.tradingDays(today.plusDays(1), d).size());
    }

    // ── Scan ─────────────────────────────────────────────────────────────────

    static final class Scan {
        int universe;
        int evaluated;
        final List<Candidate> candidates = new ArrayList<>();
        /** Today's usable quotes, and stocks whose daily closes step like an unadjusted split (FnoStochSellService). */
        final Map<String, BrokerModels.Quote> quotes = new HashMap<>();
        final java.util.Set<String> priceSteps = new java.util.HashSet<>();
        final List<String> notes = new ArrayList<>();
    }

    /** Evaluates every F&O stock on its live quote against its previous 20 stored daily candles. */
    @SuppressWarnings("unchecked")
    Scan scan(LocalDate today) {
        Scan scan = new Scan();
        List<String> universe = fnoUniverse(today);
        scan.universe = universe.size();
        if (universe.isEmpty()) {
            scan.notes.add("No F&O stock list: fetch the stock list on the Data page.");
            return scan;
        }

        // Previous full sessions, newest first. One row per day even if the table holds a day twice.
        Map<String, List<double[]>> past = new HashMap<>();
        Map<String, String> newestDay = new HashMap<>();
        List<Object[]> rows = em.createNativeQuery(
            "SELECT sym, td, close, vol FROM ("
          + "  SELECT sym, td, close, vol, ROW_NUMBER() OVER (PARTITION BY sym ORDER BY td DESC) AS rn FROM ("
          + "    SELECT DISTINCT ON (UPPER(TRIM(symbol)), trade_date) UPPER(TRIM(symbol)) AS sym, trade_date AS td,"
          + "           close, COALESCE(total_volume, volume) AS vol"
          + "    FROM broker_market_candles"
          + "    WHERE UPPER(COALESCE(candle_mode,'')) = 'DAILY' AND close > 0 AND trade_date < :today"
          + "      AND UPPER(TRIM(symbol)) IN (:syms)"
          + "    ORDER BY UPPER(TRIM(symbol)), trade_date, updated_at DESC NULLS LAST"
          + "  ) d"
          + ") z WHERE rn <= " + LOOKBACK + " ORDER BY sym, rn")
            .setParameter("today", today.toString())
            .setParameter("syms", universe)
            .getResultList();
        for (Object[] r : rows) {
            String sym = String.valueOf(r[0]);
            past.computeIfAbsent(sym, k -> new ArrayList<>()).add(new double[]{num(r[2]), num(r[3])});
            newestDay.putIfAbsent(sym, String.valueOf(r[1]));
        }

        // The previous session has to be the one the store's newest candle describes; otherwise
        // "yesterday's close" would silently be an older day's.
        LocalDate prevSession = previousTradingDay(today);
        Map<String, BrokerModels.Quote> quotes = liveQuotes(universe, scan);
        Map<String, String> sectors = sectors();
        int noQuote = 0, noHistory = 0, stale = 0;
        for (String sym : universe) {
            List<double[]> p = past.get(sym);
            if (p == null || p.size() < LOOKBACK) { noHistory++; continue; }
            if (prevSession != null && !prevSession.toString().equals(newestDay.get(sym))) { stale++; continue; }
            BrokerModels.Quote q = quotes.get(sym);
            if (q == null || q.ltp() <= 0 || q.volume() <= 0 || !isToday(q.updatedAt(), today)) { noQuote++; continue; }
            scan.evaluated++;
            scan.quotes.put(sym, q);
            Candidate c = evaluate(sym, sectors.get(sym), q.ltp(), q.volume(), p, q.updatedAt());
            if (c != null) {
                scan.candidates.add(c);
                double later = q.ltp();
                for (int i = 0; i < LOOKBACK; i++) {
                    if (FnoStochSellRules.priceStep(p.get(i)[0], later)) scan.priceSteps.add(sym);
                    later = p.get(i)[0];
                }
            }
        }
        scan.candidates.sort(Comparator.comparingDouble(Candidate::relativeVolume).reversed().thenComparing(Candidate::symbol));
        if (noQuote > 0) scan.notes.add(noQuote + " F&O stocks had no live quote from today and were not judged.");
        if (noHistory > 0) scan.notes.add(noHistory + " had fewer than " + LOOKBACK + " stored daily candles.");
        if (stale > 0) scan.notes.add(stale + " had no stored daily candle for the previous session (" + prevSession + ").");
        return scan;
    }

    private Map<String, BrokerModels.Quote> liveQuotes(List<String> universe, Scan scan) {
        try {
            return accounts.registry().call(BrokerAccounts.SYSTEM_USER_ID, BrokerRole.MARKET_DATA,
                MarketDataProvider.class, "fno-volume-sell-quotes", p -> {
                    Map<String, BrokerModels.Quote> m = p.latestQuotes(universe);
                    if (m == null || m.isEmpty()) {
                        throw new BrokerModels.BrokerException("MARKET-DATA-EMPTY", p.displayName() + " returned no quotes.");
                    }
                    return m;
                });
        } catch (Exception e) {
            scan.notes.add("Live quotes unavailable from the Market Data broker: " + e.getMessage());
            return Map.of();
        }
    }

    // ── Options ──────────────────────────────────────────────────────────────

    /** Expiries, listed PUT strikes per expiry and lot size per expiry, from the NSE contract list. */
    record ContractInfo(TreeMap<LocalDate, TreeSet<Double>> putStrikes, Map<LocalDate, Integer> lotSize) {}

    /**
     * The option columns of one row: strike, premium and OI from the chain the background job read in
     * the last few minutes, or the strike alone, from the strikes NSE lists, until it has.
     */
    private Map<String, Object> optionFields(Candidate c, ContractInfo info, LocalDate today) {
        Map<String, Object> row = baseRow(c);
        row.put("option_type", "PE");
        if (info == null || info.putStrikes().isEmpty()) {
            row.put("option_status", "No stock options for " + c.symbol() + " in the F&O contract list.");
            return row;
        }
        LocalDate expiry = chooseExpiry(new ArrayList<>(info.putStrikes().keySet()), today,
            d -> calendar.tradingDays(today.plusDays(1), d).size());
        if (expiry == null) {
            row.put("option_status", "No usable expiry in the F&O contract list; refresh the stock list on the Data page.");
            return row;
        }
        row.put("expiry", expiry.toString());
        row.put("trading_days_left", calendar.tradingDays(today.plusDays(1), expiry).size());
        row.put("lot_size", info.lotSize().get(expiry));
        Double listed = firstStrikeBelow(info.putStrikes().get(expiry), c.price());
        // The chain the background job read in the last few minutes, with the strike chosen against
        // the price given. Nothing read yet: the listed strike, and say so.
        CachedChain hit = liveChains.get(c.symbol() + "|" + expiry);
        long age = hit == null ? Long.MAX_VALUE : System.currentTimeMillis() - hit.fetchedMs();
        if (hit != null && hit.chain() != null && age < LIVE_CHAIN_MAX_AGE_MS) {
            OptionLeg put = firstOtmPut(hit.chain().legs(), c.price());
            if (put != null) {
                row.put("broker", hit.broker());
                row.put("strike", put.strike());
                row.put("premium", put.ltp());
                row.put("oi", put.openInterest());
                row.put("option_security_id", put.securityId());
                row.put("option_fetched_at", hit.chain().fetchedAt());
                row.put("option_status", "Live: premium and OI from the option chain read at "
                    + hit.chain().fetchedAt() + "; refreshed every few minutes.");
                return row;
            }
        }
        row.put("strike", listed);
        if (listed == null) {
            row.put("option_status", "No listed put strike below the price.");
        } else if (hit != null && hit.error() != null && age < LIVE_CHAIN_MAX_AGE_MS) {
            row.put("option_status", "Option chain unavailable (" + hit.error() + "); strike from the NSE contract list.");
        } else {
            row.put("option_status", "Premium and OI are being read from the option chain; they appear within a few minutes.");
        }
        return row;
    }

    private static Map<String, Object> baseRow(Candidate c) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("symbol", c.symbol());
        row.put("sector", c.sector());
        row.put("close", c.price());
        row.put("prev_close", c.prevClose());
        row.put("change_pct", c.changePct());
        row.put("volume", c.volume());
        row.put("prev_volume", c.prevVolume());
        row.put("avg_volume_20", c.avgVolume20());
        row.put("relative_volume", c.relativeVolume());
        row.put("quote_time", c.quoteTime());
        row.put("expiry", null);
        row.put("trading_days_left", null);
        row.put("strike", null);
        row.put("premium", null);
        row.put("lot_size", null);
        row.put("oi", null);
        return row;
    }

    @SuppressWarnings("unchecked")
    private Map<String, ContractInfo> contracts(List<String> symbols, LocalDate today) {
        Map<String, ContractInfo> out = new HashMap<>();
        if (symbols.isEmpty()) return out;
        List<Object[]> rows = em.createNativeQuery(
            "SELECT UPPER(TRIM(underlying_symbol)), expiry_date, strike_price, lot_size FROM dhan_instruments "
          + "WHERE exchange_segment = 'NSE_FNO' AND instrument = 'OPTSTK' AND UPPER(COALESCE(option_type,'')) = 'PE' "
          + "AND expiry_date >= :today AND UPPER(TRIM(underlying_symbol)) IN (:syms)")
            .setParameter("today", today.toString())
            .setParameter("syms", symbols)
            .getResultList();
        for (Object[] r : rows) {
            LocalDate exp;
            try { exp = LocalDate.parse(String.valueOf(r[1]).substring(0, 10)); } catch (Exception e) { continue; }
            ContractInfo ci = out.computeIfAbsent(String.valueOf(r[0]), k -> new ContractInfo(new TreeMap<>(), new HashMap<>()));
            if (r[2] != null) ci.putStrikes().computeIfAbsent(exp, k -> new TreeSet<>()).add(num(r[2]));
            if (r[3] != null && num(r[3]) > 0) ci.lotSize().putIfAbsent(exp, (int) Math.round(num(r[3])));
        }
        return out;
    }

    // ── Lookups ──────────────────────────────────────────────────────────────

    /**
     * The NSE F&O stocks on a day: the only stocks this module scans, stores or shows.
     */
    List<String> fnoUniverse(LocalDate day) { return eligible(contractRows(em, day)); }

    /** [underlying, FUTSTK|OPTSTK, last listed at] for every stock with a contract live on {@code day}. */
    @SuppressWarnings("unchecked")
    public static List<Object[]> contractRows(EntityManager em, LocalDate day) {
        List<Object[]> rows = em.createNativeQuery(
            "SELECT UPPER(TRIM(underlying_symbol)), instrument, MAX(updated_at) FROM dhan_instruments "
          + "WHERE exchange_segment = 'NSE_FNO' AND instrument IN ('FUTSTK','OPTSTK') AND expiry_date >= :day "
          + "AND COALESCE(TRIM(underlying_symbol),'') <> '' GROUP BY 1, 2")
            .setParameter("day", day.toString()).getResultList();
        return rows == null ? List.of() : rows;
    }

    /** A contract this many days older than the newest one was left out of the latest list: NSE dropped it. */
    static final int DELISTED_AFTER_DAYS = 3;

    /**
     * F&O stocks from rows of [underlying, FUTSTK|OPTSTK, last listed at].
     *
     * <p>A stock future alone is not enough. The contract list also carries NSE's own test symbols
     * (011NSETEST ... with a 2036 future and no options), and a refresh adds and updates contracts
     * but never removes one, so a stock NSE has taken out of F&O kept its old future. A stock
     * counts when it has BOTH a live future and live options, and the latest refresh still lists it.
     *
     * <p>If that last test would remove more than a tenth of the stocks, the refresh itself was cut
     * short, and it is not used: a half-read list must not shrink the scan.
     */
    public static List<String> eligible(List<Object[]> rows) {
        Map<String, LocalDate> fut = new HashMap<>(), opt = new HashMap<>();
        LocalDate newest = null;
        for (Object[] r : rows) {
            LocalDate seen;
            try { seen = LocalDate.parse(String.valueOf(r[2]).substring(0, 10)); } catch (Exception e) { seen = LocalDate.MIN; }
            ("FUTSTK".equals(String.valueOf(r[1])) ? fut : opt).put(String.valueOf(r[0]), seen);
            if (newest == null || seen.isAfter(newest)) newest = seen;
        }
        List<String> both = fut.keySet().stream().filter(opt::containsKey).sorted().toList();
        if (both.isEmpty() || newest == null || newest.equals(LocalDate.MIN)) return both;
        LocalDate oldest = newest.minusDays(DELISTED_AFTER_DAYS);
        List<String> listed = both.stream()
            .filter(s -> !fut.get(s).isBefore(oldest) && !opt.get(s).isBefore(oldest)).toList();
        return listed.size() * 10 < both.size() * 9 ? both : listed;
    }

    /**
     * Removes from a stored day's rows any stock that had no live F&O contract on that day, so a
     * list stored before the rule above existed does not go on showing one. Nothing is removed
     * when the contract list holds nothing for that day.
     */
    void keepFnoOnly(LocalDate day, List<Map<String, Object>> rows) {
        if (rows.isEmpty()) return;
        // Without the listed-at test: a stock that left F&O since was still an F&O stock that day.
        java.util.Set<String> ok = new java.util.HashSet<>(eligible(contractRows(em, day).stream()
            .map(r -> new Object[]{r[0], r[1], ""}).toList()));
        if (!ok.isEmpty()) rows.removeIf(r -> !ok.contains(String.valueOf(r.get("symbol")).trim().toUpperCase(java.util.Locale.ROOT)));
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> contractListStatus(LocalDate today) {
        Map<String, Object> m = new LinkedHashMap<>();
        try {
            Object last = em.createNativeQuery(
                "SELECT MAX(updated_at) FROM dhan_instruments WHERE exchange_segment = 'NSE_FNO'").getSingleResult();
            m.put("updated_at", last);
            int count = fnoUniverse(today).size();
            m.put("fno_stocks", count);
            boolean stale = last == null || count == 0;
            if (!stale) {
                try {
                    LocalDate d = LocalDate.parse(String.valueOf(last).substring(0, 10));
                    stale = d.plusDays(CONTRACT_LIST_STALE_DAYS).isBefore(today);
                } catch (Exception ignored) { /* unreadable date: leave as is */ }
            }
            m.put("stale", stale);
            if (stale) {
                m.put("message", count == 0
                    ? "The F&O contract list has no unexpired stock futures. Fetch the stock list on the Data page."
                    : "The F&O contract list was last fetched " + last + ". Lot sizes and expiries may have changed; "
                    + "fetch the stock list on the Data page.");
            }
        } catch (Exception e) {
            m.put("stale", true);
            m.put("message", "F&O contract list unavailable: " + e.getMessage());
        }
        return m;
    }

    /** Constituent -> industry, the sector source the Opportunity Scanner uses too. */
    @SuppressWarnings("unchecked")
    Map<String, String> sectors() {
        Map<String, String> out = new HashMap<>();
        try {
            List<Object[]> rows = em.createNativeQuery(
                "SELECT UPPER(TRIM(symbol)), NULLIF(TRIM(COALESCE(industry,'')),'') FROM stock_index_membership "
              + "WHERE index_key = 'NIFTY_500' AND COALESCE(is_active,1) = 1").getResultList();
            for (Object[] r : rows) if (r[0] != null && r[1] != null) out.put(String.valueOf(r[0]), String.valueOf(r[1]));
        } catch (Exception e) {
            log.debug("[FnoVolumeSell] Sector lookup unavailable: {}", e.getMessage());
        }
        return out;
    }

    private LocalDate previousTradingDay(LocalDate today) {
        LocalDate d = today.minusDays(1);
        for (int i = 0; i < 15; i++, d = d.minusDays(1)) if (calendar.isTradingDay(d)) return d;
        return null;
    }

    static boolean isToday(String stamp, LocalDate today) {
        return stamp != null && stamp.length() >= 10 && stamp.substring(0, 10).equals(today.toString());
    }

    private static double num(Object o) {
        if (o instanceof Number n) return n.doubleValue();
        try { return o == null ? 0 : Double.parseDouble(String.valueOf(o)); } catch (Exception e) { return 0; }
    }

    private static double round2(double v) { return Math.round(v * 100.0) / 100.0; }
}
