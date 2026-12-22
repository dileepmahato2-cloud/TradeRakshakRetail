package com.traderakshak.service;

import jakarta.persistence.EntityManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.traderakshak.util.DateUtil;
import java.time.LocalDate;
import java.util.*;

/**
 * The two conditions added on top of Eligible Stocks (0% to 5%).
 *
 * <p>The existing eligibility test is untouched: this reads the list
 * {@link StockTrackerService#getEligibleStocks} already produces - the base-price crossing, the
 * 0-5% return band and the volume rule - and removes from it the stocks that fail either of two
 * further conditions:
 *
 * <ul>
 *   <li><b>Daily RSI(14) between 45 and 65, inclusive.</b> Read from the same indicator the rest
 *       of the application uses, computed on completed daily candles.</li>
 *   <li><b>Current month return strictly above 0% and strictly below 10%</b>, measured from the
 *       close of the last trading session of the PREVIOUS month to the latest completed close.</li>
 * </ul>
 *
 * <h2>Trading sessions, not calendar dates</h2>
 *
 * <p>"The previous month's last trading session" is found by asking the stored candles for the
 * newest session strictly before the first of the qualification month - never by taking the 31st,
 * or the last weekday, or subtracting a month. October 2026 ended on a Friday; a month ending on
 * a Saturday, or on an exchange holiday, would quietly give the wrong reference price to every
 * stock at once, and a uniformly wrong denominator is the kind of error that looks like a market
 * move rather than a bug.
 *
 * <p>The same applies to "the previous trading day": it is the session before the one being
 * qualified, taken from the sessions that exist, so a Monday's previous day is the Friday.
 *
 * <h2>Boundaries</h2>
 *
 * <p>RSI is inclusive at both ends (45 and 65 both pass) and the monthly return is exclusive at
 * both (0% and 10% both fail), because that is what the specification says. They differ, so they
 * are written out separately rather than through one shared helper that would invite them to
 * drift together.
 */
@Service
public class EligibleStockQualificationService {

    private static final Logger log = LoggerFactory.getLogger(EligibleStockQualificationService.class);

    static final double RSI_MIN = 45.0;
    static final double RSI_MAX = 65.0;
    static final double MONTH_RETURN_MIN = 0.0;
    static final double MONTH_RETURN_MAX = 10.0;

    /** Eligibility Return %, Base Price to Live Price: 0% to 5%, inclusive at both ends. */
    static final double RETURN_MIN = 0.0;
    static final double RETURN_MAX = 5.0;
    /** Completed sessions the volume average is taken over (the current session excluded). */
    static final int VOLUME_SESSIONS = 20;
    /**
     * Stochastic RSI (user's rule of 2026-12-13, replacing the price stochastic): RSI 14, length
     * 28, %K smoothing 3, %D 3. Its own constants - the RSI 45 sections keep the price
     * stochastic, and changing one must not move the other.
     */
    static final int STOCH_RSI_PERIOD = 14;
    static final int STOCH_LEN = 28;
    static final int STOCH_K = 3;
    static final int STOCH_D = 3;
    /**
     * Calendar days of completed history loaded per candidate: about 175 sessions. The Stochastic
     * RSI reads the RSI line 33 sessions back, and Wilder smoothing needs about 100 sessions
     * before that to settle on the value a chart with full history shows.
     */
    static final int HISTORY_CALENDAR_DAYS = 260;
    /**
     * SMA 50 (user's rule of 2026-12-22, added to all the others): the average of the closes of the
     * last 50 COMPLETED trading sessions. While the market is open today's running bar is not one of
     * them. Current Price must be at or above it, compared unrounded. 260 calendar days of history
     * already cover it (about 175 sessions; the rule needs at least 90 calendar days).
     */
    static final int SMA_SESSIONS = 50;

    /**
     * The simple average of the closes of {@code n} completed sessions, newest first, skipping the
     * first {@code skip} bars (today's running bar while live). Null when fewer than {@code n}
     * completed closes are stored: such a stock is not qualified, "Insufficient data".
     */
    static Double smaOfCompleted(List<StockTrackerService.DayBar> bars, int skip, int n) {
        if (bars == null || bars.size() - skip < n) return null;
        double sum = 0;
        for (int i = skip; i < skip + n; i++) {
            double c = bars.get(i).close();
            if (!(c > 0)) return null;
            sum += c;
        }
        return sum / n;
    }

    /** Current Price at or above SMA 50, unrounded. A missing SMA never passes. */
    static boolean smaQualifies(double price, Double sma) {
        return sma != null && price >= sma;
    }

    private final EntityManager em;
    private final StockTrackerService tracker;
    private final TechnicalIndicatorEngine indicator;

    public EligibleStockQualificationService(EntityManager em, StockTrackerService tracker,
                                             TechnicalIndicatorEngine indicator) {
        this.em = em;
        this.tracker = tracker;
        this.indicator = indicator;
    }

    /** Inclusive at both ends: 45.0 and 65.0 qualify. */
    static boolean rsiQualifies(Double rsi) {
        return rsi != null && rsi >= RSI_MIN && rsi <= RSI_MAX;
    }

    /** Exclusive at both ends: exactly 0% or exactly 10% does NOT qualify. */
    static boolean monthReturnQualifies(Double pct) {
        return pct != null && pct > MONTH_RETURN_MIN && pct < MONTH_RETURN_MAX;
    }

    /**
     * The close of the last trading session before {@code monthStart}, per symbol.
     *
     * <p>Asked of the sessions that actually exist, so a month ending on a weekend or a holiday
     * resolves to the last day the exchange really traded.
     */
    @SuppressWarnings("unchecked")
    static Map<String, Double> previousMonthEndCloses(EntityManager em,
                                                      Collection<String> symbols,
                                                      LocalDate monthStart) {
        Map<String, Double> out = new HashMap<>();
        if (symbols == null || symbols.isEmpty()) return out;
        try {
            List<Object[]> rows = em.createNativeQuery(
                "SELECT sym, close FROM ("
              + "  SELECT UPPER(TRIM(symbol)) AS sym, close,"
              + "         ROW_NUMBER() OVER (PARTITION BY UPPER(TRIM(symbol))"
              + "                            ORDER BY trade_date DESC) AS rn"
              + "  FROM broker_market_candles"
              + "  WHERE UPPER(COALESCE(candle_mode,'')) = 'DAILY' AND close > 0"
              + "    AND trade_date < :monthStart"
              + "    AND UPPER(TRIM(symbol)) IN (:syms)"
              + ") z WHERE rn = 1")
                .setParameter("monthStart", monthStart.toString())
                .setParameter("syms", symbols)
                .getResultList();
            for (Object[] r : rows) {
                if (r[0] == null || !(r[1] instanceof Number n)) continue;
                double v = n.doubleValue();
                if (v > 0) out.put(String.valueOf(r[0]), v);
            }
        } catch (Exception e) {
            log.warn("[Eligible] Previous month-end close lookup failed: {}", e.getMessage());
        }
        return out;
    }

    /**
     * Company names for the symbols being qualified.
     *
     * <p>Same sources, in the same order, as the tracker's own name attachment:
     * {@code tracked_stocks.company_name} first, then the broker instrument master. The uploaded
     * list is frequently blank in that column, so without the fallback the Stock Name column is
     * empty on every row - which is what the export shipped with until this was added.
     */
    @SuppressWarnings("unchecked")
    static Map<String, String> stockNames(EntityManager em, Collection<String> symbols) {
        Map<String, String> out = new HashMap<>();
        if (symbols == null || symbols.isEmpty()) return out;
        try {
            List<Object[]> rows = em.createNativeQuery(
                "SELECT UPPER(TRIM(t.symbol)), "
              + "COALESCE(NULLIF(TRIM(t.company_name),''), NULLIF(TRIM(d.display_name),''), "
              + "         NULLIF(TRIM(d.symbol_name),''), NULLIF(TRIM(d.trading_symbol),''), '') "
              + "FROM tracked_stocks t "
              // Equity rows only. Grouped over EVERY instrument of the underlying, MIN(display_name)
              // picked an option contract whenever one sorted first - "PIDILITIND 23 FEB 1040 CALL"
              // sorts before "Pidilite Industries" - and that contract name was shown and stored as
              // the stock's name (2026-12-10). NSE first, BSE when NSE has no row.
              + "LEFT JOIN (SELECT DISTINCT ON (UPPER(TRIM(underlying_symbol))) UPPER(TRIM(underlying_symbol)) sym, "
              + "                  display_name, symbol_name, trading_symbol "
              + "           FROM dhan_instruments "
              + "           WHERE UPPER(COALESCE(exchange_segment,'')) IN ('NSE_EQ','BSE_EQ') "
              + "             AND UPPER(COALESCE(instrument,'')) = 'EQUITY' "
              + "           ORDER BY UPPER(TRIM(underlying_symbol)), "
              + "                    CASE WHEN UPPER(exchange_segment) = 'NSE_EQ' THEN 0 ELSE 1 END) d "
              + "  ON d.sym = UPPER(TRIM(t.symbol)) "
              + "WHERE UPPER(TRIM(t.symbol)) IN (:syms)")
                .setParameter("syms", symbols).getResultList();
            for (Object[] r : rows) {
                if (r[0] == null) continue;
                String n = r[1] == null ? "" : String.valueOf(r[1]).trim();
                if (!n.isEmpty()) out.put(String.valueOf(r[0]), n);
            }
        } catch (Exception e) {
            log.debug("[Eligible] Stock name lookup failed: {}", e.getMessage());
        }
        return out;
    }

    /**
     * The symbols that trade in F&amp;O: an NSE stock future exists for them in the instrument
     * master. Shown as "F&amp;O Stock", every other symbol as "Equity Stock".
     */
    @SuppressWarnings("unchecked")
    static java.util.Set<String> fnoSymbols(EntityManager em, Collection<String> symbols) {
        java.util.Set<String> out = new java.util.HashSet<>();
        if (symbols == null || symbols.isEmpty()) return out;
        try {
            List<Object> rows = em.createNativeQuery(
                "SELECT DISTINCT UPPER(TRIM(underlying_symbol)) FROM dhan_instruments "
              + "WHERE UPPER(COALESCE(exchange_segment,'')) = 'NSE_FNO' "
              + "  AND UPPER(COALESCE(instrument,'')) = 'FUTSTK' "
              + "  AND UPPER(TRIM(underlying_symbol)) IN (:syms)")
                .setParameter("syms", symbols.stream().map(x -> String.valueOf(x).trim().toUpperCase(java.util.Locale.ROOT)).toList())
                .getResultList();
            for (Object r : rows) if (r != null) out.add(String.valueOf(r));
        } catch (Exception e) {
            log.debug("[Eligible] F&O lookup failed: {}", e.getMessage());
        }
        return out;
    }

    /** Adds stock_type ("F&amp;O Stock" / "Equity Stock") and fno_stock to each row. */
    static void markStockType(EntityManager em, List<Map<String, Object>> rows) {
        if (rows == null || rows.isEmpty()) return;
        java.util.Set<String> fno = fnoSymbols(em, rows.stream().map(r -> String.valueOf(r.get("symbol"))).toList());
        for (Map<String, Object> r : rows) {
            boolean f = fno.contains(String.valueOf(r.get("symbol")).trim().toUpperCase(java.util.Locale.ROOT));
            r.put("fno_stock", f);
            r.put("stock_type", f ? "F&O Stock" : "Equity Stock");
        }
    }

    /** The session before {@code date}, taken from sessions that exist. */
    String previousTradingSession(String date) {
        try {
            Object v = em.createNativeQuery(
                "SELECT MAX(trade_date) FROM broker_market_candles "
              + "WHERE UPPER(COALESCE(candle_mode,'')) = 'DAILY' AND close > 0 "
              + "AND trade_date < :d")
                .setParameter("d", date).getSingleResult();
            return v == null ? null : String.valueOf(v).substring(0, 10);
        } catch (Exception e) {
            log.debug("[Eligible] Previous session lookup failed: {}", e.getMessage());
            return null;
        }
    }

    /** The newest session that has stored closes. */
    /**
     * The session these verdicts belong to.
     *
     * <p>Taken from the screening path, NOT from MAX(trade_date). Those differ whenever the
     * newest stored session is too thin to screen on: the candles held 2026-11-27 with about
     * 1,300 symbols while the screens evaluated 2026-11-26, so labelling by the newest row
     * dated every verdict to a day that was never screened - and wrote that wrong date into the
     * permanent qualification record, where it would outlast the mistake.
     */
    String latestCompletedSession() {
        try {
            String usable = tracker.usableScreeningSession();
            if (usable != null && !usable.isBlank()) return usable;
            Object v = em.createNativeQuery(
                "SELECT MAX(trade_date) FROM broker_market_candles "
              + "WHERE UPPER(COALESCE(candle_mode,'')) = 'DAILY' AND close > 0").getSingleResult();
            return v == null ? null : String.valueOf(v).substring(0, 10);
        } catch (Exception e) {
            log.debug("[Eligible] Latest session lookup failed: {}", e.getMessage());
            return null;
        }
    }

    // ── qualification (rules of 2026-12-07) ──────────────────────────────────

    /** Universe: every active uploaded stock with a base price. Short-lived, it is a 20 ms read. */
    private record Universe(long at, List<Object[]> rows) {}
    private static final long UNIVERSE_TTL_MS = 60_000L;
    private final Map<String, Universe> universeCache = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Completed sessions' bars and closes. They cannot change once stored, so a refresh fetches
     * only the live quotes and the symbols it has not seen; a newer stored session (or a
     * backfill) starts the cache again.
     */
    private volatile String cacheGeneration = "";
    private final Map<String, List<StockTrackerService.DayBar>> historyCache =
        new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, Map<String, Double>> closeCache =
        new java.util.concurrent.ConcurrentHashMap<>();

    @org.springframework.context.event.EventListener
    public void onDailyCandlesChanged(DhanHistoricalBackfillService.DailyCandlesChangedEvent e) {
        cacheGeneration = "";
        historyCache.clear();
        closeCache.clear();
        coveredCache.clear();
    }

    private record Covered(long at, String newestStored, String session) {}
    private final Map<String, Covered> coveredCache = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * The newest day whose daily prices are stored for at least 80% of these stocks, or null when
     * none of the last 30 days is. Measured on the stocks of the list alone: the market-wide rule
     * (2,000 symbols) ignored a day fetched for the 1,300 uploaded stocks only, and the list stayed
     * on the day before that fetch without a word. Volume is needed too: 27 November was once stored
     * with prices alone.
     */
    @SuppressWarnings("unchecked")
    private String newestCoveredSession(String owner, List<String> syms, String newestStored) {
        if (syms.isEmpty() || newestStored == null) return null;
        String key = owner + "|" + syms.size();
        Covered hit = coveredCache.get(key);
        long now = System.currentTimeMillis();
        if (hit != null && now - hit.at() < UNIVERSE_TTL_MS && newestStored.equals(hit.newestStored())) return hit.session();
        String session = null;
        try {
            List<Object> days = em.createNativeQuery(
                "SELECT trade_date FROM broker_market_candles WHERE UPPER(COALESCE(candle_mode,'')) = 'DAILY' AND close > 0 AND volume > 0 "
              + "AND trade_date >= :from AND UPPER(symbol) IN (:syms) GROUP BY trade_date "
              + "HAVING COUNT(DISTINCT UPPER(symbol)) >= :least ORDER BY trade_date DESC LIMIT 1")
                .setParameter("from", LocalDate.parse(DateUtil.today()).minusDays(30).toString())
                .setParameter("syms", syms)
                .setParameter("least", (long) Math.ceil(syms.size() * 0.8)).getResultList();
            if (!days.isEmpty()) session = String.valueOf(days.get(0));
        } catch (Exception e) {
            log.warn("[Eligible] Could not find the newest day with prices: {}", e.getMessage());
        }
        coveredCache.put(key, new Covered(now, newestStored, session));
        return session;
    }

    private void syncCacheGeneration(String newestStored) {
        String gen = String.valueOf(newestStored);
        if (!gen.equals(cacheGeneration)) {
            historyCache.clear();
            closeCache.clear();
            cacheGeneration = gen;
        }
    }

    @SuppressWarnings("unchecked")
    private List<Object[]> universe(Long userId, Long institutionId) {
        String key = userId + "|" + institutionId;
        Universe hit = universeCache.get(key);
        long now = System.currentTimeMillis();
        if (hit != null && now - hit.at() < UNIVERSE_TTL_MS) return hit.rows();
        List<Object[]> rows = em.createNativeQuery(
            "SELECT DISTINCT ON (UPPER(TRIM(symbol))) UPPER(TRIM(symbol)), base_price, "
          + "COALESCE(sector,''), COALESCE(company_name,'') FROM tracked_stocks "
          + "WHERE institution_id = ?1 AND is_active = 1 AND COALESCE(is_deleted,0) = 0 "
          + "AND base_price IS NOT NULL AND base_price > 0"
          + (userId != null ? " AND user_id = ?2" : "")
          + " ORDER BY UPPER(TRIM(symbol)), updated_at DESC NULLS LAST, id DESC")
            .setParameter(1, institutionId)
            .setParameter(2, userId == null ? 0L : userId)
            .getResultList();
        universeCache.put(key, new Universe(now, rows));
        return rows;
    }

    private Map<String, Double> closesOnCached(List<String> syms, String date) {
        // Remembered per stock, not per day. Kept as "the closes of this day", the answer to whoever
        // asked first was given to everybody: a login without uploaded stocks opened the list, an
        // empty set was kept, and the owner of 1,300 stocks was shown no list either (2026-12-14).
        // NaN: asked, and not stored.
        Map<String, Double> known = closeCache.computeIfAbsent(date, d -> new java.util.concurrent.ConcurrentHashMap<>());
        List<String> missing = syms.stream().filter(s -> !known.containsKey(s)).toList();
        if (!missing.isEmpty()) {
            Map<String, Double> loaded = tracker.closesOn(missing, date);
            for (String s : missing) known.put(s, loaded.getOrDefault(s, Double.NaN));
        }
        Map<String, Double> out = new HashMap<>();
        for (String s : syms) if (!known.get(s).isNaN()) out.put(s, known.get(s));
        return out;
    }

    private Map<String, List<StockTrackerService.DayBar>> history(List<String> syms, String asOf) {
        List<String> missing = syms.stream().filter(x -> !historyCache.containsKey(asOf + "|" + x)).toList();
        if (!missing.isEmpty()) {
            Map<String, List<StockTrackerService.DayBar>> loaded =
                tracker.dailyBarsUpTo(missing, asOf, HISTORY_CALENDAR_DAYS);
            for (String x : missing) {
                List<StockTrackerService.DayBar> b = loaded.get(tracker.normalizeSymbol(x));
                historyCache.put(asOf + "|" + x, b == null ? List.of() : List.copyOf(b));
            }
        }
        Map<String, List<StockTrackerService.DayBar>> out = new HashMap<>();
        for (String x : syms) out.put(x, historyCache.getOrDefault(asOf + "|" + x, List.of()));
        return out;
    }

    /**
     * Eligible Stocks (0% to 5%), qualified. All of these must hold, judged in this order:
     *
     * <ol>
     *   <li>Previous Close &lt; Base Price</li>
     *   <li>Current (live) Price &gt;= Base Price</li>
     *   <li>Eligibility Return % = (Live - Base) / Base x 100, between 0% and 5% inclusive</li>
     *   <li>Current cumulative volume &gt; the average of the previous 20 COMPLETED sessions,
     *       the current session excluded. A stock without 20 completed sessions cannot be
     *       measured and does not qualify - nothing is waved through as "not measurable".</li>
     *   <li>Daily RSI(14) 45.0 to 65.0 inclusive, AND current-month return above 0% and below
     *       10%, from the previous month's last trading session close to the live price</li>
     *   <li>Stochastic RSI (RSI 14; 28, 3, 3): %K crossed above %D on the current session, or on
     *       the session before it and is still above (user's decision of 2026-12-14)</li>
     * </ol>
     *
     * <p>While the market is open every figure is live: the price and cumulative volume are the
     * feed's, and RSI and the Stochastic RSI are computed with today's running bar as the newest one.
     * Qualifiers are then ordered by RS vs Nifty 500 over 55 sessions, volume ratio breaking
     * ties. RS never rejects a stock.
     *
     * <p>Every stock is counted at the step it failed, so the funnel says where the universe went.
     * Rows are returned for every stock that reached the volume test (that is, passed the three
     * price conditions), passing or not; earlier failures are counted only.
     *
     * @param qualificationDate null for the current session (live during the market); a past
     *        session's date to judge that session on its stored closes.
     */
    public Map<String, Object> qualify(Long userId, Long institutionId, String qualificationDate) {
        long t0 = System.currentTimeMillis();
        Map<String, Object> out = new LinkedHashMap<>();
        long uid = userId == null ? 1L : userId;
        long inst = institutionId == null ? 1L : institutionId;

        List<Object[]> uni = universe(uid, inst);
        List<String> allSyms = uni.stream().map(r -> String.valueOf(r[0])).toList();
        Session at = resolve(qualificationDate, uid + "|" + inst, allSyms);
        String newest = at.newest(), session = at.date();
        boolean asked = at.asked(), live = at.live();

        out.put("qualification_date", session);
        out.put("live_session", live);
        out.put("market_open", tracker.isTradingSessionLive());
        out.put("price_basis", live ? "LIVE" : "DAILY_CLOSE");
        out.put("return_band", RETURN_MIN + "% to " + RETURN_MAX + "% inclusive");
        out.put("rsi_band", RSI_MIN + " to " + RSI_MAX + " inclusive");
        out.put("month_return_band", "above " + MONTH_RETURN_MIN + "% and below " + MONTH_RETURN_MAX + "%");
        out.put("stochastic", "Stochastic RSI (RSI " + STOCH_RSI_PERIOD + ") " + STOCH_LEN + "," + STOCH_K
            + "," + STOCH_D + " - %K crossed above %D on the session or the one before");
        out.put("sma_rule", "Current Price >= SMA 50 (average close of the last " + SMA_SESSIONS + " completed sessions)");

        if (session == null) {
            out.put("tested", 0);
            out.put("qualified", 0);
            out.put("stocks", List.of());
            out.put("message", "No trading session is stored, so there is nothing to qualify.");
            return out;
        }

        // Nobody asked for this day: it is simply the newest one with prices. Left unsaid, a list of
        // 4 December looked on the 13th like the list of the 11th, and stocks of the 11th "missing".
        if (!asked && !live) {
            String expected = String.valueOf(tracker.lastMarketDay());
            if (session.compareTo(expected) < 0)
                out.put("behind", "These are the prices of " + session + ". Daily prices up to the last market day, " + expected
                    + ", are not stored yet for most of your stocks, so stocks that qualified after " + session + " cannot appear. Fetch the missing days on the Data page.");
        }

        if (at.missingDay() != null) {
            out.put("missing_day", at.missingDay());
            if (live) {
                // The newest stored close is not yesterday's, so "previous close below base", the 20
                // sessions and the Stochastic RSI would all be of the wrong days. A stock that crossed
                // days ago would be listed as crossing now. No list is better than that one.
                out.put("scanned", 0);
                out.put("qualified", 0);
                out.put("stocks", List.of());
                out.put("message", "Today's list cannot be judged: daily prices are stored only up to " + newest + ", and the close of "
                    + at.missingDay() + " is needed. Fetch the missing days on the Data page; the list then appears by itself.");
                return out;
            }
            out.put("behind", (out.get("behind") == null ? "" : out.get("behind") + " ") + "The prices of " + at.missingDay()
                + ", the market day before " + session + ", are not stored, so stocks may be missing or listed by mistake.");
        }

        // ── 1-3: price conditions, across the whole universe ─────────────────────────────
        long tU = System.currentTimeMillis();
        Map<String, Double> prevClose;
        Map<String, Double> price = new HashMap<>();
        Map<String, StockTrackerService.DayBar> liveBars = Map.of();
        if (live) {
            prevClose = closesOnCached(allSyms, newest);
            liveBars = tracker.liveSessionBars(allSyms, newest);
            for (Map.Entry<String, StockTrackerService.DayBar> e : liveBars.entrySet()) {
                price.put(e.getKey(), e.getValue().close());
            }
        } else {
            String prevSession = at.previous();
            prevClose = prevSession == null ? Map.of() : closesOnCached(allSyms, prevSession);
            price.putAll(closesOnCached(allSyms, session));
        }
        long priceMs = System.currentTimeMillis() - tU;

        int scanned = uni.size();
        int noPrev = 0, failPrev = 0, noPrice = 0, failCross = 0, failBand = 0;
        List<Object[]> survivors = new ArrayList<>();          // {sym, base, sector, name, price, prev, ret}
        for (Object[] r : uni) {
            String sym = String.valueOf(r[0]);
            String key = tracker.normalizeSymbol(sym);
            double base = r[1] instanceof Number n ? n.doubleValue() : 0;
            Double pc = prevClose.get(sym);
            if (pc == null) pc = prevClose.get(key);
            if (pc == null || pc <= 0) { noPrev++; continue; }
            if (pc >= base) { failPrev++; continue; }                       // 1
            Double px = price.get(key);
            if (px == null) px = price.get(sym);
            if (px == null || px <= 0) { noPrice++; continue; }
            if (px < base) { failCross++; continue; }                        // 2
            double ret = Math.round(((px - base) / base) * 10000.0) / 100.0;
            if (ret < RETURN_MIN || ret > RETURN_MAX) { failBand++; continue; }  // 3
            survivors.add(new Object[]{sym, base, r[2], r[3], px, pc, ret});
        }

        // ── 4-6: indicators, for the few that passed the price conditions ────────────────
        long tH = System.currentTimeMillis();
        String asOf = live ? newest : session;
        List<String> survSyms = survivors.stream().map(x -> (String) x[0]).toList();
        Map<String, List<StockTrackerService.DayBar>> hist = history(survSyms, asOf);
        long historyMs = System.currentTimeMillis() - tH;
        LocalDate monthStart = LocalDate.parse(session).withDayOfMonth(1);
        final Map<String, StockTrackerService.DayBar> liveFinal = liveBars;

        long tI = System.currentTimeMillis();
        List<Map<String, Object>> rows = survivors.parallelStream().map(x -> {
            String sym = (String) x[0];
            List<StockTrackerService.DayBar> completed = hist.getOrDefault(sym, List.of());
            List<StockTrackerService.DayBar> bars = new ArrayList<>(completed.size() + 1);
            if (live) {
                StockTrackerService.DayBar lb = liveFinal.get(tracker.normalizeSymbol(sym));
                if (lb != null) bars.add(lb);
                bars.addAll(completed);
            } else if (!completed.isEmpty() && session.equals(completed.get(0).date())) {
                bars.addAll(completed);
            }
            boolean running = live && !bars.isEmpty() && bars.size() > completed.size();
            return evaluate(sym, (double) x[1], (double) x[4], (double) x[5], (double) x[6],
                            bars, monthStart, indicator, session, running);
        }).collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        long indicatorMs = System.currentTimeMillis() - tI;

        Map<String, String> names = stockNames(em, survSyms);
        for (int i = 0; i < rows.size(); i++) {
            Object[] x = survivors.get(i);
            Map<String, Object> r = rows.get(i);
            String nm = names.get(String.valueOf(x[0]));
            r.put("stock_name", nm != null ? nm : (String.valueOf(x[3]).isBlank() ? null : x[3]));
            r.put("sector", x[2]);
        }
        markStockType(em, rows);

        int failVol = 0, failRsi = 0, failMonth = 0, failStoch = 0, failSma = 0;
        List<Map<String, Object>> finals = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            switch (String.valueOf(r.get("failed_condition"))) {
                case "VOLUME" -> failVol++;
                case "RSI" -> failRsi++;
                case "MONTH_RETURN" -> failMonth++;
                case "STOCHASTIC" -> failStoch++;
                case "SMA50" -> failSma++;
                default -> finals.add(r);
            }
        }

        // ── RS: ranking only, after every condition has passed ───────────────────────────
        long tR = System.currentTimeMillis();
        if (!finals.isEmpty()) {
            out.putAll(tracker.attachRelativeStrength(finals, session, "current_price"));
            finals.sort(StockTrackerService.RS_ORDER);
        }
        for (int i = 0; i < finals.size(); i++) finals.get(i).put("rank", i + 1);
        long rsMs = System.currentTimeMillis() - tR;

        List<Map<String, Object>> ordered = new ArrayList<>(finals);
        rows.stream().filter(r -> !"ELIGIBLE".equals(r.get("final_eligibility_status")))
            .sorted(Comparator.comparing(r -> String.valueOf(r.get("symbol"))))
            .forEach(ordered::add);

        // ── diagnostics: each count is what survived that step and every one before it ──
        int passPrev = scanned - noPrev - failPrev;
        int passCross = passPrev - noPrice - failCross;
        int passBand = passCross - failBand;
        int passVol = passBand - failVol;
        int passRsi = passVol - failRsi;
        int passMonth = passRsi - failMonth;
        int passStoch = passMonth - failStoch;
        int passSma = passStoch - failSma;
        List<Map<String, Object>> funnel = new ArrayList<>();
        funnel.add(step("Total Stocks Scanned", scanned, scanned, 0, 0,
            "Active uploaded stocks with a base price"));
        funnel.add(step("Passed Previous Close < Base Price", scanned, passPrev, failPrev, noPrev,
            noPrev + " had no stored previous close"));
        funnel.add(step("Passed Price Crossing (Live Price >= Base Price)", passPrev, passCross,
            failCross, noPrice, live ? noPrice + " have no live quote today yet"
                                     : noPrice + " have no close on " + session));
        funnel.add(step("Passed Eligibility Return 0% to 5%", passCross, passBand, failBand, 0,
            "(Live - Base) / Base x 100, inclusive"));
        funnel.add(step("Passed Volume Condition", passBand, passVol, failVol, 0,
            "Cumulative volume > average of the previous 20 completed sessions"));
        funnel.add(step("Passed RSI Condition", passVol, passRsi, failRsi, 0,
            "Daily RSI(14) 45.0 to 65.0 inclusive"));
        funnel.add(step("Passed Month Return Condition", passRsi, passMonth, failMonth, 0,
            "Above 0% and below 10% from the previous month's last session close"));
        funnel.add(step("Passed Stochastic RSI Condition", passMonth, passStoch, failStoch, 0,
            "Stochastic RSI (RSI 14) 28,3,3: %K crossed above %D on the current session, or on the one before and is still above"));
        funnel.add(step("Passed SMA 50 Condition", passStoch, passSma, failSma, 0,
            "Current Price >= SMA 50, the average close of the last 50 completed sessions"));
        funnel.add(step("Final Eligible Stocks", passSma, finals.size(), 0, 0,
            "Ordered by RS vs Nifty 500, volume ratio breaking ties"));
        out.put("diagnostics", funnel);

        Map<String, Object> timing = new LinkedHashMap<>();
        timing.put("prices_ms", priceMs);
        timing.put("history_ms", historyMs);
        timing.put("indicators_ms", indicatorMs);
        timing.put("rs_ms", rsMs);
        timing.put("total_ms", System.currentTimeMillis() - t0);
        out.put("timing", timing);

        out.put("tested", rows.size());
        out.put("scanned", scanned);
        out.put("qualified", finals.size());
        out.put("failed_volume", failVol);
        out.put("failed_rsi", failRsi);
        out.put("failed_month_return", failMonth);
        out.put("failed_stochastic", failStoch);
        out.put("stocks", ordered);
        if (live) out.put("live_quotes", liveBars.size());
        if (live && liveBars.isEmpty() && !uni.isEmpty()) {
            // Not "nothing qualified": nothing could be judged. Saying so points at the feed (a
            // lapsed broker token, the live service stopped) instead of at the strategy.
            out.put("message", "The market session has started but no live quote has been received today, "
                + "so the price crossing cannot be tested for any stock. Check the broker connection "
                + "and the live price service; the list fills in as soon as quotes arrive.");
        } else if (finals.isEmpty()) {
            out.put("message", live
                ? uni.isEmpty() ? NOTHING_UPLOADED : "No stock satisfies every condition on live prices yet. The diagnostics show where each one stopped."
                : uni.isEmpty() ? NOTHING_UPLOADED
                : price.isEmpty() ? "No daily prices are stored for " + session + ". It may be a day the market was closed, or a day still to be fetched on the Data page."
                : "No stock satisfied every condition on " + session + ". The diagnostics show where each one stopped.");
        }
        log.info("[Eligible] {} {}: scanned {}, price-qualified {}, eligible {} in {} ms",
            live ? "LIVE" : "session", session, scanned, rows.size(), finals.size(),
            timing.get("total_ms"));
        return out;
    }

    /**
     * The session a question is about.
     *
     * @param previous   the stored session before it, whose close is the "previous close"
     * @param missingDay the market day before it when that day's prices are not stored, else null
     */
    private record Session(String date, boolean live, boolean asked, String newest, String previous, String missingDay) {}

    private Session resolve(String date, String owner, List<String> syms) {
        String stored = tracker.newestStoredSession();
        syncCacheGeneration(stored);
        String covered = newestCoveredSession(owner, syms, stored);
        String newest = covered == null ? stored : covered;
        String today = DateUtil.today();
        boolean asked = date != null && !date.isBlank();
        boolean live = (!asked || today.equals(date.trim()))
            && newest != null && newest.compareTo(today) < 0 && tracker.todaySessionStarted();
        String session = live ? today : asked ? date.trim() : covered != null ? covered : latestCompletedSession();
        if (session == null) return new Session(null, false, asked, newest, null, null);
        String previous = live ? newest : previousTradingSession(session);
        LocalDate d = LocalDate.parse(session).minusDays(1);
        for (int i = 0; i < 15 && !tracker.isTradingDay(d); i++) d = d.minusDays(1);
        boolean missing = previous == null || previous.compareTo(d.toString()) < 0;
        return new Session(session, live, asked, newest, previous, missing ? d.toString() : null);
    }

    /**
     * Why one stock is, or is not, in the list of a session: every rule with its figure, also for a
     * stock the price rules stopped, which the list itself only counts. Same figures, same
     * {@link #evaluate} as the list.
     */
    public Map<String, Object> check(Long userId, Long institutionId, String symbol, String date) {
        Map<String, Object> out = new LinkedHashMap<>();
        String key = tracker.normalizeSymbol(symbol);
        out.put("symbol", key);
        long uid = userId == null ? 1L : userId, inst = institutionId == null ? 1L : institutionId;
        List<Object[]> mine = universe(uid, inst);
        Session at = resolve(date, uid + "|" + inst, mine.stream().map(r -> String.valueOf(r[0])).toList());
        out.put("qualification_date", at.date());
        out.put("live_session", at.live());
        if (mine.isEmpty()) return stopped(out, NOTHING_UPLOADED);
        Object[] u = mine.stream()
            .filter(r -> key.equals(tracker.normalizeSymbol(String.valueOf(r[0])))).findFirst().orElse(null);
        if (u == null) return stopped(out, key + " is not in your uploaded stocks with a base price, so it is never tested.");
        if (at.date() == null) return stopped(out, "No daily prices are stored.");
        if (at.missingDay() != null) {
            out.put("missing_day", at.missingDay());
            if (at.live()) return stopped(out, "Daily prices are stored only up to " + at.newest() + "; the close of " + at.missingDay() + " is needed first.");
        }
        String sym = String.valueOf(u[0]);
        double base = ((Number) u[1]).doubleValue();
        Double prev = at.previous() == null ? null : tracker.closesOn(List.of(sym), at.previous()).get(sym);
        StockTrackerService.DayBar quote = at.live() ? tracker.liveSessionBars(List.of(sym), at.newest()).get(key) : null;
        Double price = at.live() ? (quote == null ? null : quote.close()) : tracker.closesOn(List.of(sym), at.date()).get(sym);
        out.put("base_price", base);
        if (price == null) return stopped(out, at.live() ? "No live price has been received today for " + key + "."
            : "No closing price of " + key + " is stored for " + at.date() + ".");

        List<StockTrackerService.DayBar> bars = new ArrayList<>();
        List<StockTrackerService.DayBar> stored = history(List.of(sym), at.live() ? at.newest() : at.date()).getOrDefault(sym, List.of());
        if (quote != null) bars.add(quote);
        if (at.live() || (!stored.isEmpty() && at.date().equals(stored.get(0).date()))) bars.addAll(stored);
        double ret = Math.round(((price - base) / base) * 10000.0) / 100.0;
        Map<String, Object> e = evaluate(sym, base, price, prev == null ? 0 : prev, ret, bars,
            LocalDate.parse(at.date()).withDayOfMonth(1), indicator, at.date(), quote != null);

        out.put("stoch_k", e.get("stoch_k"));
        out.put("stoch_d", e.get("stoch_d"));

        List<Map<String, Object>> rules = new ArrayList<>();
        rules.add(rule("Previous close below base price", prev == null ? "No close stored for " + at.previous()
            : money(prev) + " on " + at.previous() + ", base " + money(base), prev == null ? null : prev < base));
        rules.add(rule((at.live() ? "Live price" : "Close") + " at or above base price", money(price) + ", base " + money(base), price >= base));
        rules.add(rule("0% to 5% above base price", ret + "%", ret >= RETURN_MIN && ret <= RETURN_MAX));
        rules.add(rule("Volume above the 20-day average", String.format("%,d, average %,d", e.get("volume"), e.get("avg_20d_volume")), verdict(e, "volume_condition_status")));
        rules.add(rule("RSI(14) from 45 to 65", shown(e.get("rsi14")), verdict(e, "rsi_condition_status")));
        rules.add(rule("Month return above 0% and below 10%", e.get("current_month_return_pct") == null ? "-" : e.get("current_month_return_pct") + "%", verdict(e, "month_return_condition_status")));
        rules.add(rule("Stochastic RSI (RSI 14) 28,3,3: %K crossed above %D on this day, or the day before and still above", e.get("stoch_k") == null ? "-"
            : "%K " + e.get("stoch_k") + " / %D " + e.get("stoch_d") + "; day before " + e.get("stoch_k_prev") + " / " + e.get("stoch_d_prev")
                + (e.get("stoch_last_cross") == null ? "" : "; last crossed on " + e.get("stoch_last_cross")), verdict(e, "stoch_condition_status")));
        rules.add(rule("Current Price at or above SMA 50 (last 50 completed sessions)", e.get("sma_50") == null
            ? "Insufficient data: " + e.get("sma50_sessions") + " of 50 completed sessions stored"
            : money(price) + ", SMA 50 " + e.get("sma_50") + " (" + e.get("price_vs_sma50_pct") + "%)",
            "INSUFFICIENT_DATA".equals(e.get("sma50_condition_status")) ? Boolean.FALSE : verdict(e, "sma50_condition_status")));
        boolean all = rules.stream().allMatch(r -> "PASS".equals(r.get("result")));
        out.put("rules", rules);
        out.put("eligible", all);
        out.put("message", all ? key + " meets all eight conditions on " + at.date() + "." : key + " is not in the list of " + at.date() + ": "
            + rules.stream().filter(r -> !"PASS".equals(r.get("result"))).count() + " of " + rules.size() + " conditions not met.");
        return out;
    }

    /**
     * Search Stock: Stochastic RSI (RSI 14) 28,3,3 of any symbol, uploaded or not, over its stored daily
     * closes up to the newest one. Empty when nothing is stored; no %K / %D when there are too few closes.
     * The same indicator and settings as the list, so the figures agree with it on a completed session.
     */
    public Map<String, Object> stochOnStoredCloses(String symbol) {
        String key = tracker.normalizeSymbol(symbol);
        List<StockTrackerService.DayBar> bars = tracker.dailyBarsUpTo(List.of(key), DateUtil.today(), HISTORY_CALENDAR_DAYS)
            .getOrDefault(key, List.of());
        Map<String, Object> out = new LinkedHashMap<>();
        if (bars.isEmpty()) return out;
        List<Double> closes = new ArrayList<>(bars.size());
        for (int i = bars.size() - 1; i >= 0; i--) closes.add(bars.get(i).close());
        out.put("as_of", bars.get(0).date());
        out.put("close", bars.get(0).close());
        double[] sr = indicator.stochasticRsi(closes, STOCH_RSI_PERIOD, STOCH_LEN, STOCH_K, STOCH_D);
        if (sr != null) { out.put("stoch_k", round2(sr[0])); out.put("stoch_d", round2(sr[1])); }
        return out;
    }

    /** Search Stock: true when the symbol has NSE futures and options (the list's "F&amp;O Stock"). */
    public boolean isFno(String symbol) {
        String key = tracker.normalizeSymbol(symbol);
        return fnoSymbols(em, List.of(key)).contains(key);
    }

    /** The list is judged from the stocks of the login that looks at it; another login sees none of them. */
    private static final String NOTHING_UPLOADED = "This login has no uploaded stocks with a base price, so there is nothing to test. "
        + "Uploaded stocks belong to the login that uploaded them: sign in with that login, or upload the list here.";

    private static Map<String, Object> stopped(Map<String, Object> out, String why) {
        out.put("rules", List.of());
        out.put("eligible", false);
        out.put("message", why);
        return out;
    }

    private static Map<String, Object> rule(String name, String value, Boolean ok) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("rule", name);
        m.put("value", value);
        m.put("result", ok == null ? "NOT_MEASURABLE" : ok ? "PASS" : "FAIL");
        return m;
    }

    private static Boolean verdict(Map<String, Object> e, String status) {
        return switch (String.valueOf(e.get(status))) { case "PASS" -> true; case "FAIL" -> false; default -> null; };
    }

    private static String shown(Object v) { return v == null ? "-" : String.valueOf(v); }
    private static String money(double v) { return String.format(Locale.ROOT, "%.2f", v); }

    /** The newest of the ten sessions before {@code bars[0]} on which %K crossed above %D, or null. */
    private static String lastCross(List<StockTrackerService.DayBar> bars, List<Double> closes, TechnicalIndicatorEngine indicator) {
        for (int back = 1; back <= 10 && back < bars.size(); back++) {
            double[] s = indicator.stochasticRsi(closes.subList(0, closes.size() - back), STOCH_RSI_PERIOD, STOCH_LEN, STOCH_K, STOCH_D);
            if (s == null) return null;
            if (s[2] <= s[3] && s[0] > s[1]) return bars.get(back).date();
        }
        return null;
    }

    private static Map<String, Object> step(String label, int tested, int passed, int failed,
                                            int notMeasurable, String note) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("condition", label);
        m.put("tested", tested);
        m.put("passed", passed);
        m.put("failed", failed);
        m.put("not_measurable", notMeasurable);
        m.put("note", note);
        return m;
    }

    /**
     * Conditions 4-6 for one stock that has passed the three price conditions. Pure - no
     * database - so it runs in parallel and can be tested on its own.
     *
     * @param bars newest first, {@code bars[0]} being the session judged (today's live bar while
     *        the market is open). Empty when that session has no bar for the stock.
     */
    static Map<String, Object> evaluate(String sym, double base, double price, double prevClose,
                                        double eligibilityReturn,
                                        List<StockTrackerService.DayBar> bars,
                                        LocalDate monthStart, TechnicalIndicatorEngine indicator,
                                        String session) {
        return evaluate(sym, base, price, prevClose, eligibilityReturn, bars, monthStart, indicator, session, false);
    }

    /** @param runningBarFirst true while live: bars.get(0) is today's running bar, not a completed session. */
    static Map<String, Object> evaluate(String sym, double base, double price, double prevClose,
                                        double eligibilityReturn,
                                        List<StockTrackerService.DayBar> bars,
                                        LocalDate monthStart, TechnicalIndicatorEngine indicator,
                                        String session, boolean runningBarFirst) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("symbol", sym);
        r.put("qualification_date", session);
        r.put("base_price", base);
        r.put("previous_close", prevClose);
        r.put("current_price", price);
        r.put("close_price", price);
        r.put("return_pct", eligibilityReturn);

        // 4. Volume: cumulative today against the previous 20 completed sessions.
        StockTrackerService.VolumeProfile vol =
            StockTrackerService.volumeProfile(bars, VOLUME_SESSIONS);
        boolean volOk = vol.full() && vol.todayVolume() > 0 && vol.todayVolume() > vol.average();
        r.put("volume", Math.round(vol.todayVolume()));
        r.put("avg_20d_volume", Math.round(vol.average()));
        r.put("volume_ratio", vol.ratio());
        r.put("volume_sessions", vol.sessionsUsed());
        r.put("volume_condition_status", volOk ? "PASS"
            : (!vol.full() || vol.todayVolume() <= 0) ? "NOT_MEASURABLE" : "FAIL");

        List<Double> closes = new ArrayList<>(bars.size());
        for (int i = bars.size() - 1; i >= 0; i--) closes.add(bars.get(i).close());

        // 5a. RSI(14), the session bar included, over all the history loaded. Over the last 60 closes
        // only, as until 2026-12-14, Wilder's average had not settled: up to 3.9 points off a chart,
        // and J&KBANK was refused on 19 October at 44.4 when its RSI was 45.04. Nor is it rounded to
        // one decimal any more, which let 65.04 through as 65.0.
        Double rsi = indicator.rsiExact(closes, 14);
        if (rsi != null) rsi = Math.round(rsi * 100.0) / 100.0;
        boolean rsiOk = rsiQualifies(rsi);
        r.put("daily_rsi14", rsi);
        r.put("rsi14", rsi);
        r.put("rsi_condition_status", rsi == null ? "NOT_MEASURABLE" : rsiOk ? "PASS" : "FAIL");

        // 5b. Month return: previous month's last session close -> live price.
        Double ref = null;
        String refDate = null;
        for (int i = 1; i < bars.size(); i++) {
            if (bars.get(i).date().compareTo(monthStart.toString()) < 0 && bars.get(i).close() > 0) {
                ref = bars.get(i).close();
                refDate = bars.get(i).date();
                break;
            }
        }
        Double monthRet = ref == null ? null : Math.round(((price - ref) / ref) * 10000.0) / 100.0;
        boolean monthOk = monthReturnQualifies(monthRet);
        r.put("prev_month_end_close", ref);
        r.put("prev_month_end_reference", refDate);
        r.put("current_month_return_pct", monthRet);
        r.put("month_return_condition_status",
            ref == null ? "NO_REFERENCE_PRICE" : monthOk ? "PASS" : "FAIL");

        // 6. Stochastic RSI (RSI 14) 28,3,3: %K crossed above %D on this session, or on the one before
        // and is still above. HLEGLAS passed the other six on 11 December having crossed on the 10th by
        // a third of a point; the user decided on 2026-12-14 that such a cross counts.
        boolean stochOk = false;
        String crossed = null;
        Double k = null, d = null, kPrev = null, dPrev = null;
        double[] sr = indicator.stochasticRsi(closes, STOCH_RSI_PERIOD, STOCH_LEN, STOCH_K, STOCH_D);
        if (sr != null) {
            k = round2(sr[0]); d = round2(sr[1]); kPrev = round2(sr[2]); dPrev = round2(sr[3]);
            boolean now = sr[2] <= sr[3] && sr[0] > sr[1];
            crossed = now ? bars.get(0).date() : lastCross(bars, closes, indicator);
            stochOk = now || (sr[0] > sr[1] && crossed != null && crossed.equals(bars.get(1).date()));
        }
        r.put("stoch_k", k);
        r.put("stoch_d", d);
        r.put("stoch_k_prev", kPrev);
        r.put("stoch_d_prev", dPrev);
        // "It did cross" is the usual answer to this verdict, and it did: on another day.
        r.put("stoch_last_cross", crossed);
        r.put("stoch_condition_status", k == null ? "NOT_MEASURABLE" : stochOk ? "PASS" : "FAIL");

        // 7. SMA 50 (added 2026-12-22): Current Price >= the average of the last 50 completed
        // sessions' closes. Compared unrounded; the two figures are rounded for display only.
        int completedSessions = Math.max(0, bars.size() - (runningBarFirst ? 1 : 0));
        Double sma50 = smaOfCompleted(bars, runningBarFirst ? 1 : 0, SMA_SESSIONS);
        boolean smaOk = smaQualifies(price, sma50);
        r.put("sma_50", sma50 == null ? null : round2(sma50));
        r.put("price_vs_sma50_pct", sma50 == null ? null : round2((price - sma50) / sma50 * 100.0));
        r.put("sma50_sessions", Math.min(completedSessions, SMA_SESSIONS));
        r.put("sma50_condition_status", sma50 == null ? "INSUFFICIENT_DATA" : smaOk ? "PASS" : "FAIL");

        // Judged in the order of the rules: the first condition missed is the reason.
        String failed = !volOk ? "VOLUME" : !rsiOk ? "RSI" : !monthOk ? "MONTH_RETURN"
            : !stochOk ? "STOCHASTIC" : !smaOk ? "SMA50" : null;
        r.put("failed_condition", failed);
        r.put("existing_conditions_status", volOk ? "PASS" : "FAIL");
        r.put("final_eligibility_status", failed == null ? "ELIGIBLE" : "NOT_ELIGIBLE");
        r.put("rs_55d", null);
        r.put("qualification_reason", failed == null
            ? crossed != null && !crossed.equals(bars.get(0).date())
                ? "All conditions passed. Stochastic RSI crossed the session before, on " + crossed + "." : "All conditions passed."
            : switch (failed) {
                case "VOLUME" -> !vol.full()
                    ? "Volume: only " + vol.sessionsUsed() + " completed session(s) stored; 20 are needed."
                    : "Volume " + Math.round(vol.todayVolume()) + " is not above the 20-session average "
                      + Math.round(vol.average()) + ".";
                case "RSI" -> rsi == null ? "RSI(14) could not be measured (too little history)."
                    : "RSI(14) " + rsi + " is outside 45-65.";
                case "MONTH_RETURN" -> ref == null
                    ? "No close stored for the previous month's last session."
                    : "Month return " + monthRet + "% is not above 0% and below 10%.";
                case "SMA50" -> sma50 == null
                    ? "Insufficient data: " + completedSessions + " completed session(s) stored; SMA 50 needs 50."
                    : "Current Price " + round2(price) + " is below SMA 50 " + round2(sma50) + ".";
                default -> k == null ? "Stochastic RSI could not be measured (too little history)."
                    : k > d && crossed != null
                    ? "Stochastic RSI: %K was already above %D. It crossed on " + crossed + ", earlier than the session before (%K " + k + " / %D " + d
                      + ", previous session " + kPrev + " / " + dPrev + ")."
                    : "Stochastic RSI %K " + k + (k > d ? " did not cross above %D " : " is not above %D ") + d + " (previous " + kPrev
                      + " / " + dPrev + ").";
            });
        return r;
    }

    private static double round2(double v) { return Math.round(v * 100.0) / 100.0; }


    // ── daily qualification record ───────────────────────────────────────────

    /**
     * Store one session's verdicts, so the day can be read back as it was judged.
     *
     * <p>Idempotent per session: re-running a date corrects that date's own rows and touches no
     * other. That is what lets a day be re-qualified after a data fix without destroying the
     * sessions around it - the specification's "do not overwrite previous trading day's results"
     * is enforced by the key, not by remembering to be careful.
     *
     * <p>Failures are stored alongside passes. A day where forty stocks were tested and all
     * failed on the monthly return is a different fact from a day where nothing was tested, and
     * storing only the winners makes the two indistinguishable forever after.
     */
    @Transactional
    public int record(Long userId, Long institutionId, Map<String, Object> qualification) {
        Object rows = qualification == null ? null : qualification.get("stocks");
        if (!(rows instanceof List<?> list) || list.isEmpty()) return 0;
        String date = String.valueOf(qualification.get("qualification_date"));
        if (date == null || date.isBlank() || "null".equals(date)) return 0;

        int written = 0;
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> m)) continue;
            try {
                em.createNativeQuery(
                    "INSERT INTO eligible_stock_qualification ("
                  + " user_id, institution_id, qualification_date, symbol, stock_name, sector,"
                  + " previous_close, current_close, base_price, eligibility_return_pct,"
                  + " daily_rsi14, prev_month_end_close, current_month_return_pct,"
                  + " existing_conditions_status, rsi_condition_status,"
                  + " month_return_condition_status, final_eligibility_status,"
                  + " qualification_reason, sma_50, price_vs_sma50_pct, sma50_condition_status, created_at, updated_at)"
                  + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)"
                  + " ON CONFLICT (COALESCE(user_id,-1), COALESCE(institution_id,-1), symbol,"
                  + "              qualification_date) DO UPDATE SET"
                  + " stock_name=EXCLUDED.stock_name, sector=EXCLUDED.sector,"
                  + " previous_close=EXCLUDED.previous_close, current_close=EXCLUDED.current_close,"
                  + " base_price=EXCLUDED.base_price,"
                  + " eligibility_return_pct=EXCLUDED.eligibility_return_pct,"
                  + " daily_rsi14=EXCLUDED.daily_rsi14,"
                  + " prev_month_end_close=EXCLUDED.prev_month_end_close,"
                  + " current_month_return_pct=EXCLUDED.current_month_return_pct,"
                  + " existing_conditions_status=EXCLUDED.existing_conditions_status,"
                  + " rsi_condition_status=EXCLUDED.rsi_condition_status,"
                  + " month_return_condition_status=EXCLUDED.month_return_condition_status,"
                  + " final_eligibility_status=EXCLUDED.final_eligibility_status,"
                  + " qualification_reason=EXCLUDED.qualification_reason,"
                  + " sma_50=EXCLUDED.sma_50, price_vs_sma50_pct=EXCLUDED.price_vs_sma50_pct,"
                  + " sma50_condition_status=EXCLUDED.sma50_condition_status,"
                  + " updated_at=CURRENT_TIMESTAMP")
                    .setParameter(1, userId)
                    .setParameter(2, institutionId)
                    .setParameter(3, date)
                    .setParameter(4, str(m.get("symbol")))
                    .setParameter(5, str(m.get("stock_name")))
                    .setParameter(6, str(m.get("sector")))
                    .setParameter(7, num(m.get("previous_close")))
                    .setParameter(8, num(m.get("current_price")))
                    .setParameter(9, num(m.get("base_price")))
                    .setParameter(10, num(m.get("return_pct")))
                    .setParameter(11, num(m.get("daily_rsi14")))
                    .setParameter(12, num(m.get("prev_month_end_close")))
                    .setParameter(13, num(m.get("current_month_return_pct")))
                    .setParameter(14, str(m.get("existing_conditions_status")))
                    .setParameter(15, str(m.get("rsi_condition_status")))
                    .setParameter(16, str(m.get("month_return_condition_status")))
                    .setParameter(17, str(m.get("final_eligibility_status")))
                    .setParameter(18, str(m.get("qualification_reason")))
                    .setParameter(19, num(m.get("sma_50")))
                    .setParameter(20, num(m.get("price_vs_sma50_pct")))
                    .setParameter(21, str(m.get("sma50_condition_status")))
                    .executeUpdate();
                written++;
            } catch (Exception e) {
                log.debug("[Eligible] Could not record {} for {}: {}",
                          m.get("symbol"), date, e.getMessage());
            }
        }
        return written;
    }

    /**
     * Read a stored session back.
     *
     * <p>This is the difference between history and a recomputation. The rows come back as that
     * day judged them, whatever has happened to prices since.
     */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> storedFor(Long userId, Long institutionId, String date,
                                               boolean eligibleOnly) {
        if (date == null || date.isBlank()) return List.of();
        try {
            List<Object[]> rows = em.createNativeQuery(
                "SELECT symbol, stock_name, sector, previous_close, current_close, base_price,"
              + " eligibility_return_pct, daily_rsi14, prev_month_end_close,"
              + " current_month_return_pct, existing_conditions_status, rsi_condition_status,"
              + " month_return_condition_status, final_eligibility_status, qualification_reason,"
              + " qualification_date, sma_50, price_vs_sma50_pct, sma50_condition_status"
              + " FROM eligible_stock_qualification"
              + " WHERE COALESCE(user_id,-1) = COALESCE(?,-1)"
              + "   AND COALESCE(institution_id,-1) = COALESCE(?,-1)"
              + "   AND qualification_date = ?"
              + (eligibleOnly ? " AND final_eligibility_status = 'ELIGIBLE'" : "")
              + " ORDER BY symbol")
                .setParameter(1, userId).setParameter(2, institutionId).setParameter(3, date)
                .getResultList();
            List<Map<String, Object>> out = new ArrayList<>(rows.size());
            for (Object[] r : rows) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("symbol", r[0]);
                m.put("stock_name", r[1]);
                m.put("sector", r[2]);
                m.put("previous_close", r[3]);
                m.put("current_price", r[4]);
                m.put("base_price", r[5]);
                m.put("return_pct", r[6]);
                m.put("daily_rsi14", r[7]);
                m.put("prev_month_end_close", r[8]);
                m.put("current_month_return_pct", r[9]);
                m.put("existing_conditions_status", r[10]);
                m.put("rsi_condition_status", r[11]);
                m.put("month_return_condition_status", r[12]);
                m.put("final_eligibility_status", r[13]);
                m.put("qualification_reason", r[14]);
                m.put("qualification_date", r[15]);
                // Null on a day recorded before SMA 50 was a rule (2026-12-22): not measured then.
                m.put("sma_50", r[16]);
                m.put("price_vs_sma50_pct", r[17]);
                m.put("sma50_condition_status", r[18]);
                out.add(m);
            }
            markStockType(em, out);
            return out;
        } catch (Exception e) {
            log.debug("[Eligible] Stored qualification read failed for {}: {}", date, e.getMessage());
            return List.of();
        }
    }

    /** Sessions that have a stored record, newest first. */
    @SuppressWarnings("unchecked")
    public List<String> recordedSessions(Long userId, Long institutionId, int limit) {
        try {
            return em.createNativeQuery(
                "SELECT DISTINCT qualification_date FROM eligible_stock_qualification"
              + " WHERE COALESCE(user_id,-1) = COALESCE(?,-1)"
              + "   AND COALESCE(institution_id,-1) = COALESCE(?,-1)"
              + " ORDER BY qualification_date DESC LIMIT " + Math.max(1, limit))
                .setParameter(1, userId).setParameter(2, institutionId).getResultList();
        } catch (Exception e) {
            return List.of();
        }
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }
    private static Double numOrNull(Object o) { return o instanceof Number n ? n.doubleValue() : null; }

    // ── export ───────────────────────────────────────────────────────────────

    /**
     * The qualified list for one session, as CSV.
     *
     * <p>Built from the same rows the screen renders - the stored record when the session has
     * one, otherwise a fresh qualification - so the file and the table cannot disagree. The
     * previous export answered a different question: it read live prices through the old path
     * and applied neither of the two added conditions, so it listed stocks the screen had
     * already rejected, with no date on it to say which session it meant.
     *
     * @param date the trading session to export; null or blank means the latest recorded one,
     *             falling back to the latest completed session.
     */
    public byte[] exportCsv(Long userId, Long institutionId, String date, boolean includeFailed) {
        String session = (date == null || date.isBlank()) ? null : date.trim();

        // No date: the current session, exactly as the screen shows it (live while the market
        // is open). A date: that session's stored record, or a fresh judgement of it.
        List<Map<String, Object>> rows = session == null ? List.of()
            : storedFor(userId, institutionId, session, false);
        String source = "stored record";
        Object untested = null;
        if (rows.isEmpty()) {
            Map<String, Object> computed = qualify(userId, institutionId, session);
            session = String.valueOf(computed.get("qualification_date"));
            Object list = computed.get("stocks");
            rows = list instanceof List<?> l
                ? l.stream().filter(Map.class::isInstance)
                   .map(x -> (Map<String, Object>) x).toList()
                : List.of();
            source = "computed now";
            untested = computed.get("missing_day") == null || !rows.isEmpty() ? null : computed.get("message");
        }
        if (!includeFailed) {
            rows = rows.stream()
                .filter(r -> "ELIGIBLE".equals(r.get("final_eligibility_status"))).toList();
        }

        StringBuilder csv = new StringBuilder();
        csv.append('\uFEFF');
        csv.append("TradeRakshak - Eligible Stocks (0% to 5%), qualified\n");
        // The session the verdicts belong to, not the moment the file was made. A file produced
        // on a Saturday from Friday's close is the normal case, and only one of those two dates
        // tells a reader which market day they are looking at.
        csv.append("Qualification Date (trading session): ")
           .append(session == null ? "unknown" : session).append("\n");
        csv.append("Source: ").append(source).append("\n");
        csv.append("Conditions: Previous Close < Base Price, AND Live Price >= Base Price, AND "
                 + "Eligibility Return 0%-5% inclusive, AND cumulative volume > average of the "
                 + "previous 20 completed sessions, AND daily RSI(14) 45-65 inclusive, AND current "
                 + "month return above 0% and below 10%, AND Stochastic RSI (RSI 14; 28,3,3) %K "
                 + "crossed above %D on the session, or on the one before and still above, AND Current Price >= SMA 50 "
                 + "(average close of the last 50 completed sessions). Qualified rows are ordered by RS vs Nifty 500 (55 sessions), volume ratio "
                 + "breaking ties.\n");
        csv.append("Rows: ").append(rows.size())
           .append(includeFailed ? " (qualified and failed)" : " (qualified only)").append("\n");
        csv.append("Generated: ").append(DateUtil.now()).append("\n");
        csv.append("DISCLAIMER: For educational purposes only. Not SEBI investment advice.\n\n");

        csv.append("Rank,Qualification Date,Symbol,Stock Type,Sector,Base Price,Previous Close,"
                 + "Current Price,Eligibility Return %,Volume,20D Avg Volume,Volume Ratio,"
                 + "Daily RSI(14),Previous Month End Close,Current Month Return %,Stoch RSI %K,"
                 + "Stoch RSI %D,RS 55D,Volume Condition,RSI Condition,Month Return Condition,"
                 + "Stochastic RSI Condition,SMA 50,Price vs SMA 50 (%),SMA 50 Condition,Final Status,Qualification Reason\n");

        for (Map<String, Object> r : rows) {
            csv.append(csvCell(r.get("rank"))).append(',')
               .append(csvCell(r.get("qualification_date"))).append(',')
               .append(csvCell(r.get("symbol"))).append(',')
               .append(csvCell(r.get("stock_type"))).append(',')
               .append(csvCell(r.get("sector"))).append(',')
               .append(csvCell(r.get("base_price"))).append(',')
               .append(csvCell(r.get("previous_close"))).append(',')
               .append(csvCell(r.get("current_price"))).append(',')
               .append(csvCell(r.get("return_pct"))).append(',')
               .append(csvCell(r.get("volume"))).append(',')
               .append(csvCell(r.get("avg_20d_volume"))).append(',')
               .append(csvCell(r.get("volume_ratio"))).append(',')
               .append(csvCell(r.get("daily_rsi14"))).append(',')
               .append(csvCell(r.get("prev_month_end_close"))).append(',')
               .append(csvCell(r.get("current_month_return_pct"))).append(',')
               .append(csvCell(r.get("stoch_k"))).append(',')
               .append(csvCell(r.get("stoch_d"))).append(',')
               .append(csvCell(r.get("rs_55d"))).append(',')
               .append(csvCell(r.get("volume_condition_status"))).append(',')
               .append(csvCell(r.get("rsi_condition_status"))).append(',')
               .append(csvCell(r.get("month_return_condition_status"))).append(',')
               .append(csvCell(r.get("stoch_condition_status"))).append(',')
               .append(csvCell(r.get("sma_50"))).append(',')
               .append(csvCell(r.get("price_vs_sma50_pct"))).append(',')
               .append(csvCell(r.get("sma50_condition_status"))).append(',')
               .append(csvCell(r.get("final_eligibility_status"))).append(',')
               .append(csvCell(r.get("qualification_reason"))).append('\n');
        }
        if (rows.isEmpty()) {
            csv.append(untested == null ? "No stock qualified on this session." : csvCell(untested));
            if (untested == null && !includeFailed) {
                csv.append(" Add includeFailed=true to see which condition each one missed.");
            }
            csv.append('\n');
        }
        return csv.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    /** A value is never allowed to break the row it sits in. */
    private static String csvCell(Object v) {
        if (v == null) return "";
        String t = String.valueOf(v);
        if (t.indexOf(',') < 0 && t.indexOf('"') < 0 && t.indexOf('\n') < 0) return t;
        return '"' + t.replace("\"", "\"\"") + '"';
    }

    /**
     * Remove one session's stored verdicts.
     *
     * <p>For correcting a record written under a wrong date - which happened once, when the
     * qualification date was taken from MAX(trade_date) instead of the session the screens
     * actually evaluate, filing 26 Nov's verdicts under 27 Nov. Scoped to one owner and one
     * date, and nothing is lost by using it: the session regenerates on the next read.
     */
    @Transactional
    public int deleteRecord(Long userId, Long institutionId, String date) {
        if (date == null || date.isBlank()) return 0;
        try {
            return em.createNativeQuery(
                "DELETE FROM eligible_stock_qualification"
              + " WHERE COALESCE(user_id,-1) = COALESCE(?,-1)"
              + "   AND COALESCE(institution_id,-1) = COALESCE(?,-1)"
              + "   AND qualification_date = ?")
                .setParameter(1, userId).setParameter(2, institutionId).setParameter(3, date)
                .executeUpdate();
        } catch (Exception e) {
            log.warn("[Eligible] Could not delete the record for {}: {}", date, e.getMessage());
            return 0;
        }
    }

    static String reason(Double rsi, boolean rsiOk, Double monthRet, boolean monthOk,
                         Double ref) {
        List<String> parts = new ArrayList<>();
        parts.add("Passed the existing Eligible Stocks test");
        if (rsi == null)      parts.add("daily RSI(14) could not be measured");
        else if (rsiOk)       parts.add("daily RSI(14) " + rsi + " is within 45-65");
        else                  parts.add("daily RSI(14) " + rsi + " is outside 45-65");
        if (ref == null)      parts.add("no previous month-end close is stored, so the monthly "
                                      + "return could not be measured");
        else if (monthRet == null) parts.add("the monthly return could not be measured");
        else if (monthOk)     parts.add("month return " + monthRet + "% is between 0% and 10%");
        else                  parts.add("month return " + monthRet + "% is outside 0%-10%");
        return String.join("; ", parts) + ".";
    }

    private static Double num(Object o) { return o instanceof Number n ? n.doubleValue() : null; }
    private static double dbl(Object o) { return o instanceof Number n ? n.doubleValue() : 0; }
}
