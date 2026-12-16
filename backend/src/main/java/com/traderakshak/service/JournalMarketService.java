package com.traderakshak.service;

import com.traderakshak.broker.BrokerAccounts;
import com.traderakshak.broker.BrokerModels;
import com.traderakshak.broker.BrokerRole;
import com.traderakshak.broker.HistoricalDataProvider;
import com.traderakshak.broker.MarketDataProvider;
import com.traderakshak.util.DateUtil;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What the Trade Journal needs from the market: the charges on each leg, the price of a position
 * now and on any past day, an F&amp;O contract's daily closes, and the instrument master's lot
 * sizes, expiries and strikes.
 *
 * <p>Prices are addressed by a key: the NSE symbol for an equity, and
 * {@code FNO:UNDERLYING|expiry|FUT/CE/PE|strike} for a contract - the exchange's own description,
 * which every broker can resolve, rather than one broker's instrument id.
 *
 * <p>Contracts come through the Market Data role (live) and the Backfill role (history), never a
 * broker named in code.
 */
@Service
public class JournalMarketService {

    private static final Logger log = LoggerFactory.getLogger(JournalMarketService.class);

    /** A contract's live price is fetched at most this often; the screens refresh far more. */
    private static final long LIVE_TTL_MS = 60_000;

    /** NSE index option/future underlyings, with the names their closes are stored under. */
    static final Map<String, List<String>> INDEX_NAMES = Map.of(
        "NIFTY",      List.of("NIFTY50", "NIFTY 50", "NIFTY"),
        "BANKNIFTY",  List.of("NIFTYBANK", "NIFTY BANK", "BANKNIFTY"),
        "FINNIFTY",   List.of("NIFTYFINANCIALSERVICES", "NIFTY FINANCIAL SERVICES", "FINNIFTY"),
        "MIDCPNIFTY", List.of("NIFTYMIDCAPSELECT", "NIFTY MIDCAP SELECT", "MIDCPNIFTY"),
        "NIFTYNXT50", List.of("NIFTYNEXT50", "NIFTY NEXT 50", "NIFTYNXT50"));

    @PersistenceContext
    private EntityManager em;

    private final BrokerageCalculator charges;
    private final StockTrackerService tracker;
    private final BrokerAccounts accounts;
    private final TransactionTemplate tx;

    private record Cached(long at, Double price) {}
    private final Map<String, Cached> liveContracts = new ConcurrentHashMap<>();

    public JournalMarketService(BrokerageCalculator charges, StockTrackerService tracker,
                                BrokerAccounts accounts, TransactionTemplate tx) {
        this.charges = charges;
        this.tracker = tracker;
        this.accounts = accounts;
        this.tx = tx;
    }

    // ── Keys ──────────────────────────────────────────────────────────────────

    public static String priceKey(String segment, String symbol, String instrumentType,
                                  String expiry, Double strike) {
        String u = symbol == null ? "" : symbol.trim().toUpperCase(Locale.ROOT);
        if (!isDerivative(segment)) return u;
        String t = instrumentType == null ? "" : instrumentType.trim().toUpperCase(Locale.ROOT);
        return "FNO:" + u + "|" + (expiry == null ? "" : expiry.trim()) + "|" + t + "|"
            + ("FUT".equals(t) ? "" : JournalPnl.strikeText(strike));
    }

    public static boolean isDerivative(String segment) {
        String s = segment == null ? "" : segment.trim().toUpperCase(Locale.ROOT);
        return "FUTURES".equals(s) || "OPTIONS".equals(s);
    }

    static BrokerModels.ContractRef contractOf(String key) {
        if (key == null || !key.startsWith("FNO:")) return null;
        String[] p = key.substring(4).split("\\|", -1);
        if (p.length < 4) return null;
        try {
            Double strike = p[3].isBlank() ? null : Double.parseDouble(p[3]);
            return new BrokerModels.ContractRef(p[0], LocalDate.parse(p[1]), p[2], strike);
        } catch (Exception e) {
            return null;
        }
    }

    // ── Charges: one leg of any segment ──────────────────────────────────────

    /**
     * Charges on the entry or exit leg. A long trade enters with a buy and exits with a sell; a
     * short one the other way round, so the sell-side taxes land on the right leg.
     */
    public BrokerageCalculator.Charges leg(String segment, String product, boolean entryLeg,
                                           JournalPnl.Side side, double price, int quantity) {
        boolean buy = entryLeg == (side == JournalPnl.Side.LONG);
        BrokerageCalculator.Side s = buy ? BrokerageCalculator.Side.BUY : BrokerageCalculator.Side.SELL;
        String seg = segment == null ? "EQUITY" : segment.toUpperCase(Locale.ROOT);
        if ("FUTURES".equals(seg)) return charges.derivativeCharges(false, s, price, quantity);
        if ("OPTIONS".equals(seg)) return charges.derivativeCharges(true, s, price, quantity);
        var p = "INTRADAY".equalsIgnoreCase(product) ? BrokerageCalculator.Product.INTRADAY
              : "MTF".equalsIgnoreCase(product) ? BrokerageCalculator.Product.MTF
              : BrokerageCalculator.Product.DELIVERY;
        return charges.charges(p, s, "NSE", price, quantity, !buy);
    }

    /** The exit charge an open position would still pay at this price - the shared estimate. */
    public double exitEstimate(JournalPnl.CurveTrade t, double price) {
        try {
            return leg(t.segment(), t.product(), false, t.side(), price, t.quantity()).total();
        } catch (Exception e) {
            return 0;
        }
    }

    // ── Prices now ───────────────────────────────────────────────────────────

    /** A price with the session it belongs to. */
    public record Mark(double price, String asOf, String source) {}

    /**
     * The freshest price per key. Equities come from the tracker's executable price (live today,
     * else the newest close, with its date); contracts from the Market Data broker, else the
     * newest stored close or live mark. Keys with no price at all are absent.
     */
    public Map<String, Mark> currentPrices(Collection<String> keys) {
        Map<String, Mark> out = new HashMap<>();
        if (keys == null || keys.isEmpty()) return out;
        List<String> equities = new ArrayList<>();
        List<String> contracts = new ArrayList<>();
        for (String k : new LinkedHashSet<>(keys)) {
            if (k == null || k.isBlank()) continue;
            if (k.startsWith("FNO:")) contracts.add(k); else equities.add(k);
        }
        if (!equities.isEmpty()) {
            try {
                var pts = tracker.executablePricePoints(equities);
                for (String k : equities) {
                    var pp = pts.get(tracker.normalizeSymbol(k));
                    if (pp != null && pp.price() > 0) out.put(k, new Mark(pp.price(), pp.asOf(), pp.source()));
                }
            } catch (Exception e) {
                log.debug("[JournalMarket] Equity prices skipped: {}", e.getMessage());
            }
        }
        var lagged = DataView.current();
        if (!contracts.isEmpty() && lagged.isPresent()) {
            // Institute request: the contract's last stored close on or before the cut-off; no broker call.
            LocalDate cut = lagged.get().cutoff().cutOff();
            Map<String, Map<LocalDate, Double>> past = closes(contracts, cut.minusDays(DataLagService.CLOSE_LOOKBACK_DAYS), cut);
            for (String k : contracts) {
                var days = past.get(k);
                if (days == null || days.isEmpty()) continue;
                LocalDate last = java.util.Collections.max(days.keySet());
                out.put(k, new Mark(days.get(last), last.toString(), "DELAYED_CLOSE"));
            }
        } else if (!contracts.isEmpty()) {
            String today = DateUtil.today();
            Map<String, Double> live = liveContractPrices(contracts);
            Map<String, Mark> stored = latestStored(contracts);
            for (String k : contracts) {
                Double p = live.get(k);
                if (p != null && p > 0) out.put(k, new Mark(p, today, "BROKER_LIVE"));
                else if (stored.containsKey(k)) out.put(k, stored.get(k));
            }
        }
        return out;
    }

    private Map<String, Double> liveContractPrices(List<String> keys) {
        Map<String, Double> out = new HashMap<>();
        long now = System.currentTimeMillis();
        List<BrokerModels.ContractRef> ask = new ArrayList<>();
        Map<BrokerModels.ContractRef, String> back = new HashMap<>();
        for (String k : keys) {
            Cached c = liveContracts.get(k);
            if (c != null && now - c.at() < LIVE_TTL_MS) {
                if (c.price() != null) out.put(k, c.price());
                continue;
            }
            BrokerModels.ContractRef ref = contractOf(k);
            if (ref == null || ref.expiry().isBefore(DateUtil.todayDate())) continue;   // expired: no quote
            ask.add(ref);
            back.put(ref, k);
        }
        if (ask.isEmpty()) return out;
        try {
            Map<BrokerModels.ContractRef, Double> got = accounts.registry().call(
                BrokerAccounts.SYSTEM_USER_ID, BrokerRole.MARKET_DATA, MarketDataProvider.class,
                "journal-contract-prices",
                p -> p.contractPrices(accounts.active(BrokerAccounts.SYSTEM_USER_ID, p.key()), ask));
            for (var ref : ask) {
                Double p = got.get(ref);
                liveContracts.put(back.get(ref), new Cached(now, p));
                if (p != null) out.put(back.get(ref), p);
            }
        } catch (Exception e) {
            // Remembered briefly, so a dead token is not asked again on every screen refresh.
            for (var ref : ask) liveContracts.put(back.get(ref), new Cached(now, null));
            log.debug("[JournalMarket] Contract prices unavailable: {}", e.getMessage());
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Mark> latestStored(List<String> keys) {
        Map<String, Mark> out = new HashMap<>();
        try {
            List<Object[]> rows = em.createNativeQuery(
                "SELECT DISTINCT ON (instrument_key) instrument_key, price, trade_date, source "
              + "FROM journal_mark_prices WHERE instrument_key IN (:k) "
              + "ORDER BY instrument_key, trade_date DESC")
                .setParameter("k", keys).getResultList();
            for (Object[] r : rows) {
                out.put(str(r[0]), new Mark(num(r[1]), str(r[2]), "STORED_" + str(r[3])));
            }
        } catch (Exception e) {
            log.debug("[JournalMarket] Stored marks skipped: {}", e.getMessage());
        }
        return out;
    }

    // ── Prices on past days ──────────────────────────────────────────────────

    /**
     * Each key's close per day in [from, to]. Equities: the stored daily candle. Contracts: the
     * contract's stored daily close. Either: the day's last live refresh, when no close is stored.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Map<LocalDate, Double>> closes(Collection<String> keys, LocalDate from, LocalDate to) {
        Map<String, Map<LocalDate, Double>> out = new HashMap<>();
        var lagged = DataView.current();
        if (lagged.isPresent() && to != null && to.isAfter(lagged.get().cutoff().cutOff()))
            to = lagged.get().cutoff().cutOff();   // institute request: nothing after the cut-off
        if (keys == null || keys.isEmpty() || from == null || to == null || from.isAfter(to)) return out;
        List<String> equities = keys.stream().filter(k -> k != null && !k.startsWith("FNO:") && !k.isBlank())
            .map(k -> k.toUpperCase(Locale.ROOT)).distinct().toList();
        if (!equities.isEmpty()) {
            try {
                List<Object[]> rows = em.createNativeQuery(
                    "SELECT DISTINCT ON (UPPER(COALESCE(symbol,'')), trade_date) UPPER(COALESCE(symbol,'')), "
                  + "trade_date, close FROM broker_market_candles "
                  + "WHERE UPPER(COALESCE(candle_mode,''))='DAILY' AND UPPER(COALESCE(symbol,'')) IN (:s) "
                  + "AND trade_date BETWEEN :f AND :t AND close > 0 "
                  + "ORDER BY UPPER(COALESCE(symbol,'')), trade_date, updated_at DESC NULLS LAST")
                    .setParameter("s", equities).setParameter("f", from.toString())
                    .setParameter("t", to.toString()).getResultList();
                for (Object[] r : rows) put(out, str(r[0]), str(r[1]), num(r[2]));
            } catch (Exception e) {
                log.debug("[JournalMarket] Equity closes skipped: {}", e.getMessage());
            }
        }
        try {
            List<Object[]> rows = em.createNativeQuery(
                "SELECT instrument_key, trade_date, price FROM journal_mark_prices "
              + "WHERE instrument_key IN (:k) AND trade_date BETWEEN :f AND :t")
                .setParameter("k", new ArrayList<>(keys)).setParameter("f", from.toString())
                .setParameter("t", to.toString()).getResultList();
            for (Object[] r : rows) {
                String k = str(r[0]);
                LocalDate d = LocalDate.parse(str(r[1]));
                out.computeIfAbsent(k.startsWith("FNO:") ? k : k.toUpperCase(Locale.ROOT), x -> new HashMap<>())
                   .putIfAbsent(d, num(r[2]));   // a stored candle close wins over a live mark
            }
        } catch (Exception e) {
            log.debug("[JournalMarket] Stored marks skipped: {}", e.getMessage());
        }
        return out;
    }

    private static void put(Map<String, Map<LocalDate, Double>> out, String key, String day, double v) {
        if (v <= 0 || day.length() < 10) return;
        out.computeIfAbsent(key, x -> new HashMap<>()).put(LocalDate.parse(day.substring(0, 10)), v);
    }

    /** The day's live refresh, kept as that day's close unless an official close is stored. */
    public void recordLive(Map<String, Double> prices, LocalDate day) {
        if (prices == null || prices.isEmpty() || DataView.current().isPresent()) return;   // a delayed close is not a live mark
        String now = DateUtil.now();
        try {
            tx.executeWithoutResult(s -> {
                for (var e : prices.entrySet()) {
                    if (e.getValue() == null || e.getValue() <= 0) continue;
                    em.createNativeQuery(
                        "INSERT INTO journal_mark_prices(instrument_key,trade_date,price,source,updated_at) "
                      + "VALUES(?,?,?,'LIVE',?) ON CONFLICT (instrument_key,trade_date) DO UPDATE "
                      + "SET price=EXCLUDED.price, updated_at=EXCLUDED.updated_at "
                      + "WHERE journal_mark_prices.source='LIVE'")
                        .setParameter(1, e.getKey()).setParameter(2, day.toString())
                        .setParameter(3, e.getValue()).setParameter(4, now).executeUpdate();
                }
            });
        } catch (Exception e) {
            log.debug("[JournalMarket] Live marks not stored: {}", e.getMessage());
        }
    }

    /**
     * Fetches a contract's daily closes from the Backfill broker and stores them. Returns the
     * number of days stored, or -1 when the broker could not serve it (an expired contract, no
     * login). Never invents a close.
     */
    public int fetchContractHistory(String key, LocalDate from, LocalDate to) {
        BrokerModels.ContractRef ref = contractOf(key);
        if (ref == null || from == null || to == null || from.isAfter(to)) return 0;
        LocalDate end = to.isAfter(ref.expiry()) ? ref.expiry() : to;
        if (from.isAfter(end)) return 0;
        try {
            List<BrokerModels.Candle> bars = accounts.registry().call(
                BrokerAccounts.SYSTEM_USER_ID, BrokerRole.BACKFILL, HistoricalDataProvider.class,
                "journal-contract-history",
                p -> p.contractDailyCandles(accounts.active(BrokerAccounts.SYSTEM_USER_ID, p.key()), ref, from, end));
            String now = DateUtil.now();
            final int[] n = {0};
            tx.executeWithoutResult(s -> {
                for (var b : bars) {
                    if (b.close() <= 0 || b.time() == null || b.time().length() < 10) continue;
                    n[0] += em.createNativeQuery(
                        "INSERT INTO journal_mark_prices(instrument_key,trade_date,price,source,updated_at) "
                      + "VALUES(?,?,?,'CLOSE',?) ON CONFLICT (instrument_key,trade_date) DO UPDATE "
                      + "SET price=EXCLUDED.price, source='CLOSE', updated_at=EXCLUDED.updated_at")
                        .setParameter(1, key).setParameter(2, b.time().substring(0, 10))
                        .setParameter(3, b.close()).setParameter(4, now).executeUpdate();
                }
            });
            return n[0];
        } catch (Exception e) {
            log.info("[JournalMarket] No history for {}: {}", key, e.getMessage());
            return -1;
        }
    }

    /** A contract's stored close on one day, or null. */
    public Double storedClose(String key, LocalDate day) {
        Map<LocalDate, Double> m = closes(List.of(key), day, day).get(key);
        return m == null ? null : m.get(day);
    }

    /**
     * The underlying's close on a day: the stock's daily candle, or the index's close for an index
     * underlying. Null when no close is stored - an expiry is then left unsettled, not guessed.
     */
    @SuppressWarnings("unchecked")
    public Double underlyingClose(String underlying, LocalDate day) {
        String u = underlying == null ? "" : underlying.trim().toUpperCase(Locale.ROOT);
        if (u.isBlank() || day == null) return null;
        List<String> idx = INDEX_NAMES.get(u);
        if (idx == null) {
            Map<LocalDate, Double> m = closes(List.of(u), day, day).get(u);
            return m == null ? null : m.get(day);
        }
        List<String> names = idx.stream().map(n -> n.replace(" ", "")).toList();
        try {
            List<Object> v = em.createNativeQuery(
                "SELECT close FROM index_data WHERE trade_date=:d AND close > 0 AND "
              + "(UPPER(REPLACE(COALESCE(symbol,''),' ','')) IN (:n) OR UPPER(REPLACE(COALESCE(index_name,''),' ','')) IN (:n)) "
              + "LIMIT 1").setParameter("d", day.toString()).setParameter("n", names).getResultList();
            if (!v.isEmpty()) return num(v.get(0));
            v = em.createNativeQuery(
                "SELECT close FROM broker_index_candles WHERE trade_date=:d AND close > 0 "
              + "AND UPPER(COALESCE(candle_mode,''))='DAILY' AND "
              + "(UPPER(REPLACE(COALESCE(symbol,''),' ','')) IN (:n) OR UPPER(REPLACE(COALESCE(trading_symbol,''),' ','')) IN (:n)) "
              + "ORDER BY updated_at DESC NULLS LAST LIMIT 1")
                .setParameter("d", day.toString()).setParameter("n", names).getResultList();
            if (!v.isEmpty()) return num(v.get(0));
        } catch (Exception e) {
            log.debug("[JournalMarket] Index close skipped for {}: {}", u, e.getMessage());
        }
        return null;
    }

    // ── Instrument master ────────────────────────────────────────────────────

    /** F&amp;O underlyings matching a search, prefix matches first. */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> searchUnderlyings(String query, int limit) {
        List<Map<String, Object>> out = new ArrayList<>();
        String q = query == null ? "" : query.trim().toUpperCase(Locale.ROOT);
        if (q.isEmpty()) return out;
        try {
            List<Object[]> rows = em.createNativeQuery(
                "SELECT sym, MAX(kind) FROM (SELECT UPPER(TRIM(underlying_symbol)) sym, "
              + "CASE WHEN UPPER(instrument) LIKE '%IDX' THEN 'Index' ELSE 'Stock' END kind FROM dhan_instruments "
              + "WHERE UPPER(COALESCE(exchange_segment,''))='NSE_FNO' AND UPPER(TRIM(COALESCE(underlying_symbol,''))) LIKE ?1) t "
              + "GROUP BY sym ORDER BY CASE WHEN sym LIKE ?2 THEN 0 ELSE 1 END, LENGTH(sym), sym LIMIT "
              + Math.max(1, Math.min(limit, 50)))
                .setParameter(1, "%" + q + "%").setParameter(2, q + "%").getResultList();
            for (Object[] r : rows) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("symbol", str(r[0]));
                m.put("name", str(r[1]) + " F&O");
                m.put("segment", "NSE_FNO");
                out.add(m);
            }
        } catch (Exception e) {
            log.debug("[JournalMarket] Underlying search skipped: {}", e.getMessage());
        }
        return out;
    }

    /**
     * Lot size and listed expiries of an underlying, from the instrument master. An underlying the
     * master does not list returns found=false, and the form then takes typed values.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> fnoMeta(String underlying) {
        Map<String, Object> out = new LinkedHashMap<>();
        String u = underlying == null ? "" : underlying.trim().toUpperCase(Locale.ROOT);
        out.put("underlying", u);
        List<String> fut = new ArrayList<>(), opt = new ArrayList<>();
        Map<String, Integer> lotByExpiry = new LinkedHashMap<>();
        try {
            List<Object[]> rows = em.createNativeQuery(
                "SELECT SUBSTRING(expiry_date,1,10) e, CASE WHEN UPPER(instrument) LIKE 'FUT%' THEN 'FUT' ELSE 'OPT' END k, "
              + "MAX(lot_size) FROM dhan_instruments WHERE UPPER(COALESCE(exchange_segment,''))='NSE_FNO' "
              + "AND UPPER(TRIM(COALESCE(underlying_symbol,'')))=?1 AND COALESCE(expiry_date,'')<>'' "
              + "GROUP BY 1,2 ORDER BY 1").setParameter(1, u).getResultList();
            for (Object[] r : rows) {
                String e = str(r[0]);
                if ("FUT".equals(str(r[1]))) fut.add(e); else opt.add(e);
                int lot = (int) num(r[2]);
                if (lot > 0) lotByExpiry.putIfAbsent(e, lot);
            }
        } catch (Exception e) {
            log.debug("[JournalMarket] F&O meta skipped for {}: {}", u, e.getMessage());
        }
        // The lot size of the nearest expiry not yet past: NSE revises lot sizes, and the current
        // series is the one a new trade is most likely in.
        String today = DateUtil.today();
        Integer lot = lotByExpiry.entrySet().stream().filter(x -> x.getKey().compareTo(today) >= 0)
            .map(Map.Entry::getValue).findFirst()
            .orElse(lotByExpiry.isEmpty() ? null : new ArrayList<>(lotByExpiry.values()).get(lotByExpiry.size() - 1));
        out.put("found", !lotByExpiry.isEmpty());
        out.put("lotSize", lot);
        out.put("lotSizeByExpiry", lotByExpiry);
        out.put("futureExpiries", fut);
        out.put("optionExpiries", opt);
        return out;
    }

    /** Strikes listed for an underlying's option expiry, ascending. */
    @SuppressWarnings("unchecked")
    public List<Double> strikes(String underlying, String expiry) {
        List<Double> out = new ArrayList<>();
        try {
            List<Object> rows = em.createNativeQuery(
                "SELECT DISTINCT strike_price FROM dhan_instruments WHERE UPPER(COALESCE(exchange_segment,''))='NSE_FNO' "
              + "AND UPPER(TRIM(COALESCE(underlying_symbol,'')))=?1 AND SUBSTRING(COALESCE(expiry_date,''),1,10)=?2 "
              + "AND UPPER(COALESCE(instrument,'')) LIKE 'OPT%' AND strike_price > 0 ORDER BY 1")
                .setParameter(1, underlying == null ? "" : underlying.trim().toUpperCase(Locale.ROOT))
                .setParameter(2, expiry == null ? "" : expiry.trim()).getResultList();
            for (Object v : rows) out.add(Math.round(num(v) * 100.0) / 100.0);
        } catch (Exception e) {
            log.debug("[JournalMarket] Strikes skipped: {}", e.getMessage());
        }
        return out;
    }

    static String str(Object v) { return v == null ? "" : String.valueOf(v).trim(); }

    static double num(Object v) {
        if (v instanceof Number n) return n.doubleValue();
        try { return v == null ? 0 : Double.parseDouble(String.valueOf(v)); } catch (Exception e) { return 0; }
    }
}
