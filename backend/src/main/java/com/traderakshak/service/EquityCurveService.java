package com.traderakshak.service;

import com.traderakshak.util.DateUtil;
import jakarta.annotation.PreDestroy;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The Trade Journal's equity curve: one stored point per user, trading day, account (Manual =
 * real money, Paper = simulated) and segment, and {@link #getEquityCurve} to read it back.
 *
 * <p><b>One formula, history and live alike.</b> Every point - a day rebuilt from closing prices
 * and today's live point - is {@link JournalPnl#dayValue} over the same trades, so the last point
 * cannot jump away from the history because it was computed differently. The only thing that
 * differs between days is the price: the stored close for a past day, the live price today, and
 * the last live refresh of a day when no close was ever stored.
 *
 * <p><b>What it reads.</b> Every trade, each once: journal entries typed or uploaded (any segment,
 * real or paper), the paper simulator's positions, and real orders - placed here or brought in by
 * Sync with Broker. Those last are stored as separate buy and sell rows, so {@link JournalLegs}
 * pairs them into positions first. A paper order's own journal row is skipped: the same trade is
 * already in {@code paper_trades}.
 *
 * <p>Snapshots are rebuilt from a trade's entry date whenever it is added, edited, closed or
 * deleted, and again whenever the journal changes outside these screens (noticed by a
 * fingerprint of the trades) or a trading day has passed since the last point.
 */
@Service
public class EquityCurveService {

    private static final Logger log = LoggerFactory.getLogger(EquityCurveService.class);
    private static final LocalTime SESSION_START = LocalTime.of(9, 15);
    private static final LocalTime LIVE_END = LocalTime.of(15, 40);
    private static final long LIVE_STALE_MS = 5 * 60_000;
    private static final long HISTORY_RETRY_MS = 30 * 60_000;
    private static final DateTimeFormatter LABEL = DateTimeFormatter.ofPattern("dd MMM yy", Locale.ENGLISH);

    @PersistenceContext
    private EntityManager em;

    private final JournalMarketService market;
    private final MarketCalendarService calendar;
    private final TransactionTemplate tx;

    private final Map<Long, Object> locks = new ConcurrentHashMap<>();
    private final Map<String, Long> historyTried = new ConcurrentHashMap<>();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "equity-curve");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean liveRunning = new AtomicBoolean(false);

    public EquityCurveService(JournalMarketService market, MarketCalendarService calendar,
                              TransactionTemplate tx) {
        this.market = market;
        this.calendar = calendar;
        this.tx = tx;
    }

    @PreDestroy
    void stop() { worker.shutdownNow(); }

    // ── The trades ───────────────────────────────────────────────────────────

    /** Every position of a user, as the curve sees it. */
    @SuppressWarnings("unchecked")
    public List<JournalPnl.CurveTrade> trades(long userId) {
        List<JournalPnl.CurveTrade> out = new ArrayList<>();
        List<Object[]> rows = em.createNativeQuery(
            "SELECT id, UPPER(COALESCE(trading_mode,'')), UPPER(COALESCE(segment,'EQUITY')), "
          + "COALESCE(position_side,'LONG'), SUBSTRING(COALESCE(NULLIF(signal_at,''),NULLIF(order_placed_at,''),created_at),1,10), "
          + "CASE WHEN UPPER(COALESCE(position_status,'')) IN ('CLOSED','EXPIRED') OR COALESCE(sell_price,0) > 0 "
          + "     THEN SUBSTRING(COALESCE(NULLIF(executed_at,''),updated_at),1,10) END, "
          + "buy_price, sell_price, quantity, COALESCE(brokerage_charges,0), UPPER(COALESCE(charges_source,'')), "
          + "symbol, UPPER(COALESCE(instrument_type,'EQ')), expiry_date, strike, COALESCE(product_type,'DELIVERY') "
          + "FROM trading_journal WHERE user_id=?1 AND COALESCE(is_manual,0)=1 "
          + "AND LOWER(COALESCE(strategy_key,''))<>'broker_import' AND COALESCE(buy_price,0) > 0 AND COALESCE(quantity,0) > 0")
            .setParameter(1, userId).getResultList();
        for (Object[] r : rows) {
            String seg = str(r[2]);
            String exitDay = str(r[5]);
            String expiry = str(r[13]);
            Double strike = r[14] == null ? null : num(r[14]);
            out.add(new JournalPnl.CurveTrade(((Number) r[0]).longValue(), typeOf(str(r[1])), seg,
                JournalPnl.Side.of(str(r[3])), day(str(r[4])), exitDay.isBlank() ? null : day(exitDay),
                num(r[6]), exitDay.isBlank() ? null : num(r[7]), (int) num(r[8]), num(r[9]),
                "USER".equals(str(r[10])),
                JournalMarketService.priceKey(seg, str(r[11]), str(r[12]), expiry, strike),
                expiry.isBlank() ? null : day(expiry), str(r[15])));
        }
        List<Object[]> paper = em.createNativeQuery(
            "SELECT id, SUBSTRING(entry_date,1,10), CASE WHEN LOWER(COALESCE(status,''))<>'open' "
          + "THEN SUBSTRING(COALESCE(NULLIF(exit_date,''),entry_date),1,10) END, entry_price, exit_price, qty, "
          + "COALESCE(total_charges,0), symbol FROM paper_trades WHERE user_id=?1 AND COALESCE(entry_price,0) > 0 "
          + "AND COALESCE(qty,0) > 0")
            .setParameter(1, userId).getResultList();
        for (Object[] r : paper) {
            String exitDay = str(r[2]);
            out.add(new JournalPnl.CurveTrade(-((Number) r[0]).longValue(), "PAPER", "EQUITY",
                JournalPnl.Side.LONG, day(str(r[1])), exitDay.isBlank() ? null : day(exitDay),
                num(r[3]), exitDay.isBlank() ? null : num(r[4]), (int) num(r[5]), num(r[6]), false,
                str(r[7]).toUpperCase(Locale.ROOT), null, "DELIVERY"));
        }
        for (JournalLegs.Piece p : legBook(userId).pieces()) out.add(p.trade());
        // The journal's older table. It does not say whose money it was, so it counts as real.
        List<Object[]> older = em.createNativeQuery(
            "SELECT id, SUBSTRING(trade_date,1,10), CASE WHEN COALESCE(sell_price,0) > 0 "
          + "THEN SUBSTRING(COALESCE(NULLIF(sale_date,''),trade_date),1,10) END, purchase_price, sell_price, qty_buy, "
          + "COALESCE(brokerage_est,0), symbol FROM trade_journal WHERE user_id=?1 AND COALESCE(purchase_price,0) > 0 "
          + "AND COALESCE(qty_buy,0) > 0").setParameter(1, userId).getResultList();
        for (Object[] r : older) {
            String exitDay = str(r[2]);
            out.add(new JournalPnl.CurveTrade(((Number) r[0]).longValue(), "MANUAL", "EQUITY", JournalPnl.Side.LONG,
                day(str(r[1])), exitDay.isBlank() ? null : day(exitDay), num(r[3]), exitDay.isBlank() ? null : num(r[4]),
                (int) num(r[5]), num(r[6]), !exitDay.isBlank(), str(r[7]).toUpperCase(Locale.ROOT), null, "DELIVERY"));
        }
        out.removeIf(t -> t.entryDate() == null);
        return out;
    }

    /**
     * The user's real orders - from the Trading page and Sync with Broker - paired into positions.
     * Only what filled counts: a placed, rejected or cancelled order moved no money. A contract
     * still open past its expiry is settled at the expiry-day close, as a typed trade is.
     */
    @SuppressWarnings("unchecked")
    JournalLegs.Book legBook(long userId) {
        List<Object[]> rows = em.createNativeQuery(
            "SELECT id, UPPER(COALESCE(segment,'EQUITY')), UPPER(COALESCE(trade_type,'')), "
          + "SUBSTRING(COALESCE(NULLIF(executed_at,''),NULLIF(signal_at,''),created_at),1,19) AS at, buy_price, sell_price, "
          + "COALESCE(quantity,0), COALESCE(filled_qty,0), UPPER(COALESCE(trade_status,'PLACED')), COALESCE(brokerage_charges,0), "
          + "symbol, UPPER(COALESCE(instrument_type,'EQ')), expiry_date, strike, COALESCE(product_type,'DELIVERY') "
          + "FROM trading_journal WHERE user_id=?1 AND " + LEG_ROWS + " ORDER BY REPLACE(SUBSTRING(COALESCE("
          + "NULLIF(executed_at,''),NULLIF(signal_at,''),created_at),1,19),'T',' '), id")
            .setParameter(1, userId).getResultList();
        if (rows.isEmpty()) return new JournalLegs.Book(List.of(), Map.of());
        List<JournalLegs.Leg> legs = new ArrayList<>();
        Map<String, Object[]> contract = new HashMap<>();
        for (Object[] r : rows) {
            boolean buy = !str(r[2]).startsWith("S");
            int ordered = (int) num(r[6]), filled = (int) num(r[7]);
            int qty = filled > 0 ? filled
                : List.of("FILLED", "EXECUTED", "CLOSED", "OPEN").contains(str(r[8])) ? ordered : 0;
            if (qty <= 0) continue;
            double charges = ordered > qty ? num(r[9]) * qty / ordered : num(r[9]);
            String expiry = str(r[12]);
            String key = JournalMarketService.priceKey(str(r[1]), str(r[10]), str(r[11]), expiry,
                r[13] == null ? null : num(r[13]));
            contract.put(key, new Object[]{str(r[10]), str(r[11]), r[13] == null ? null : num(r[13])});
            legs.add(new JournalLegs.Leg(((Number) r[0]).longValue(), str(r[1]), buy, day(str(r[3])),
                num(buy ? r[4] : r[5]), qty, charges, key, expiry.isBlank() ? null : day(expiry), str(r[14])));
        }
        JournalLegs.Book book = JournalLegs.match(legs, DateUtil.todayDate());
        LocalDate today = DateUtil.todayDate();
        LocalTime now = LocalTime.now(DateUtil.IST);
        List<JournalLegs.Piece> pieces = new ArrayList<>();
        for (JournalLegs.Piece p : book.pieces()) {
            JournalPnl.CurveTrade t = p.trade();
            if (t.exitDate() == null && JournalPnl.expired(t.expiry(), today, now)) {
                Object[] c = contract.get(t.priceKey());
                Double price = JournalPnl.settlement((String) c[1], (Double) c[2], market.underlyingClose((String) c[0], t.expiry()),
                    "FUT".equals(c[1]) ? market.storedClose(t.priceKey(), t.expiry()) : null);
                if (price != null) {
                    double exit = market.leg(t.segment(), t.product(), false, t.side(), price, t.quantity()).total();
                    p = new JournalLegs.Piece(new JournalPnl.CurveTrade(t.id(), t.type(), t.segment(), t.side(), t.entryDate(),
                        t.expiry(), t.entryPrice(), price, t.quantity(), t.charges() + exit, false, t.priceKey(), t.expiry(),
                        t.product()), p.entryId(), null);
                }
            }
            pieces.add(p);
        }
        return new JournalLegs.Book(pieces, book.unmatched());
    }

    /** Journal rows that are one real order each, rather than a whole position. */
    static final String LEG_ROWS = "UPPER(COALESCE(trading_mode,'')) IN ('REAL','LIVE') "
        + "AND (COALESCE(is_manual,0)=0 OR LOWER(COALESCE(strategy_key,''))='broker_import')";

    static String typeOf(String tradingMode) {
        return "REAL".equals(tradingMode) || "LIVE".equals(tradingMode) ? "MANUAL" : "PAPER";
    }

    /** A cheap summary of everything the curve is built from; a change means a rebuild. */
    @SuppressWarnings("unchecked")
    String fingerprint(long userId) {
        Object[] a = (Object[]) em.createNativeQuery(
            "SELECT COUNT(*), COALESCE(SUM(quantity),0), COALESCE(SUM(buy_price),0), COALESCE(SUM(sell_price),0), "
          + "COALESCE(SUM(brokerage_charges),0), COALESCE(MAX(updated_at),''), "
          + "COUNT(*) FILTER (WHERE UPPER(COALESCE(position_status,''))='OPEN'), COALESCE(SUM(filled_qty),0) "
          + "FROM trading_journal WHERE user_id=?1")
            .setParameter(1, userId).getSingleResult();
        Object[] b = (Object[]) em.createNativeQuery(
            "SELECT COUNT(*), COALESCE(SUM(qty),0), COALESCE(SUM(entry_price),0), COALESCE(SUM(exit_price),0), "
          + "COALESCE(SUM(total_charges),0), COUNT(*) FILTER (WHERE LOWER(COALESCE(status,''))='open') "
          + "FROM paper_trades WHERE user_id=?1")
            .setParameter(1, userId).getSingleResult();
        Object[] c = (Object[]) em.createNativeQuery(
            "SELECT COUNT(*), COALESCE(SUM(qty_buy),0), COALESCE(SUM(purchase_price),0), COALESCE(SUM(sell_price),0) "
          + "FROM trade_journal WHERE user_id=?1").setParameter(1, userId).getSingleResult();
        // v2: real orders and the older table count too, so every stored curve is rebuilt once.
        StringBuilder sb = new StringBuilder("v2");
        for (Object o : a) sb.append('|').append(o);
        for (Object o : b) sb.append('|').append(o);
        for (Object o : c) sb.append('|').append(o);
        return sb.toString();
    }

    // ── Rebuild ──────────────────────────────────────────────────────────────

    /** The last day the curve should have a point for: today once the session has opened. */
    LocalDate lastDay() {
        LocalDate today = DateUtil.todayDate();
        if (calendar.isTradingDay(today) && !LocalTime.now(DateUtil.IST).isBefore(SESSION_START)) return today;
        LocalDate d = today.minusDays(1);
        for (int i = 0; i < 15 && !calendar.isTradingDay(d); i++) d = d.minusDays(1);
        return d;
    }

    /**
     * Recompute the user's points from {@code from} (null = from the first trade) to the last
     * day. Days before {@code from} are kept as stored.
     *
     * @return the number of trading days written
     */
    public int rebuild(long userId, LocalDate from) {
        synchronized (locks.computeIfAbsent(userId, k -> new Object())) {
            List<JournalPnl.CurveTrade> trades = trades(userId);
            String fp = fingerprint(userId);
            if (trades.isEmpty()) {
                tx.executeWithoutResult(s -> em.createNativeQuery(
                    "DELETE FROM journal_pnl_snapshot WHERE user_id=?1").setParameter(1, userId).executeUpdate());
                saveState(userId, fp, null);
                return 0;
            }
            LocalDate first = trades.stream().map(JournalPnl.CurveTrade::entryDate).min(LocalDate::compareTo).get();
            LocalDate start = from == null || from.isBefore(first) ? first : from;
            LocalDate end = lastDay();
            LocalDate today = DateUtil.todayDate();
            if (start.isAfter(end)) {
                saveState(userId, fp, null);
                return 0;
            }
            List<LocalDate> days = calendar.tradingDays(start, end);

            // Prices only for the positions open somewhere in the window.
            Set<String> keys = new LinkedHashSet<>();
            for (var t : trades) {
                boolean openInWindow = !t.entryDate().isAfter(end) && (t.exitDate() == null || t.exitDate().isAfter(start));
                if (openInWindow) keys.add(t.priceKey());
            }
            ensureContractHistory(trades, start, end);
            Map<String, Map<LocalDate, Double>> closes = market.closes(keys, start, end);

            // Today: the live price, recorded so the day keeps it as its close if no official one
            // is ever stored.
            Map<String, Double> live = new HashMap<>();
            if (end.equals(today) && !keys.isEmpty()) {
                Set<String> openToday = new LinkedHashSet<>();
                for (var t : trades) if (t.exitDate() == null && (t.expiry() == null || !t.expiry().isBefore(today))) openToday.add(t.priceKey());
                for (var e : market.currentPrices(openToday).entrySet()) {
                    if (today.toString().equals(e.getValue().asOf())) live.put(e.getKey(), e.getValue().price());
                }
                market.recordLive(live, today);
            }
            JournalPnl.PriceLookup prices = (key, d) -> {
                if (d.equals(today) && live.containsKey(key)) return live.get(key);
                Map<LocalDate, Double> m = closes.get(key.startsWith("FNO:") ? key : key.toUpperCase(Locale.ROOT));
                return m == null ? null : m.get(d);
            };

            LocalDate liveStart = liveStart(userId);
            String now = DateUtil.now();
            List<Object[]> out = new ArrayList<>();
            for (LocalDate d : days) {
                String source = liveStart != null && !d.isBefore(liveStart) ? "LIVE" : "REBUILT";
                for (var b : JournalPnl.dayValue(trades, d, prices, market::exitEstimate).values()) {
                    out.add(new Object[]{d.toString(), b.type(), b.segment(), b.realised(), b.openPl(),
                        b.total(), b.openTrades(), b.unpriced(), source});
                }
            }
            tx.executeWithoutResult(s -> {
                em.createNativeQuery("DELETE FROM journal_pnl_snapshot WHERE user_id=?1 AND snap_date >= ?2")
                    .setParameter(1, userId).setParameter(2, start.toString()).executeUpdate();
                for (Object[] r : out) {
                    em.createNativeQuery(
                        "INSERT INTO journal_pnl_snapshot(user_id,snap_date,trade_type,segment,realised,open_pl,"
                      + "total,open_trades,unpriced,source,updated_at) "
                      + "VALUES(?,?,?,?,?,CAST(? AS DOUBLE PRECISION),CAST(? AS DOUBLE PRECISION),?,?,?,?)")
                        .setParameter(1, userId).setParameter(2, r[0]).setParameter(3, r[1])
                        .setParameter(4, r[2]).setParameter(5, r[3])
                        .setParameter(6, r[4] == null ? null : String.valueOf(r[4]))
                        .setParameter(7, r[5] == null ? null : String.valueOf(r[5]))
                        .setParameter(8, r[6]).setParameter(9, r[7]).setParameter(10, r[8])
                        .setParameter(11, now).executeUpdate();
                }
            });
            saveState(userId, fp, null);
            return days.size();
        }
    }

    /** Fetch the daily closes of contracts that were open in the window and are not stored. */
    private void ensureContractHistory(List<JournalPnl.CurveTrade> trades, LocalDate start, LocalDate end) {
        long nowMs = System.currentTimeMillis();
        for (var t : trades) {
            if (!t.priceKey().startsWith("FNO:")) continue;
            LocalDate from = t.entryDate().isBefore(start) ? start : t.entryDate();
            LocalDate to = t.exitDate() == null ? end : (t.exitDate().isBefore(end) ? t.exitDate() : end);
            if (t.expiry() != null && t.expiry().isBefore(to)) to = t.expiry();
            if (from.isAfter(to)) continue;
            List<LocalDate> want = calendar.tradingDays(from, to);
            if (want.isEmpty()) continue;
            Map<LocalDate, Double> have = market.closes(List.of(t.priceKey()), from, to).get(t.priceKey());
            long missing = want.stream().filter(d -> d.isBefore(DateUtil.todayDate()) && (have == null || !have.containsKey(d))).count();
            if (missing == 0) continue;
            String memo = t.priceKey() + "|" + from + "|" + to;
            Long tried = historyTried.get(memo);
            if (tried != null && nowMs - tried < HISTORY_RETRY_MS) continue;
            historyTried.put(memo, nowMs);
            market.fetchContractHistory(t.priceKey(), from, to);
        }
    }

    @SuppressWarnings("unchecked")
    private LocalDate liveStart(long userId) {
        List<Object> v = em.createNativeQuery("SELECT live_start_date FROM journal_pnl_state WHERE user_id=?1")
            .setParameter(1, userId).getResultList();
        String s = v.isEmpty() ? "" : str(v.get(0));
        return s.isBlank() ? null : day(s);
    }

    private void saveState(long userId, String fingerprint, LocalDate liveStart) {
        tx.executeWithoutResult(s -> em.createNativeQuery(
            "INSERT INTO journal_pnl_state(user_id,fingerprint,rebuilt_at,live_start_date) VALUES(?1,?2,?3,CAST(?4 AS TEXT)) "
          + "ON CONFLICT (user_id) DO UPDATE SET fingerprint=EXCLUDED.fingerprint, rebuilt_at=EXCLUDED.rebuilt_at, "
          + "live_start_date=COALESCE(NULLIF(journal_pnl_state.live_start_date,''), NULLIF(EXCLUDED.live_start_date,''))")
            .setParameter(1, userId).setParameter(2, fingerprint).setParameter(3, DateUtil.now())
            .setParameter(4, liveStart == null ? "" : liveStart.toString()).executeUpdate());
    }

    /**
     * After a trade was added, edited, closed or deleted: settle anything expired, then rebuild
     * from the earliest date the change touches. Failures are logged, never thrown - the trade
     * itself was saved, and the next view rebuilds.
     */
    public void onTradeChanged(long userId, LocalDate from) {
        try {
            settleExpired(userId);
            rebuild(userId, from);
        } catch (Exception e) {
            log.warn("[EquityCurve] Rebuild after a trade change failed for user {}: {}", userId, e.getMessage());
        }
    }

    // ── Expiry settlement ────────────────────────────────────────────────────

    /**
     * Marks open F&amp;O trades past their expiry as EXPIRED, settled at the expiry-day close
     * (an out-of-the-money option at 0). A trade whose close is not stored yet stays open and is
     * tried again later - it is never settled at a guessed price.
     *
     * @param userId one user, or null for everyone
     * @return how many trades were settled
     */
    @SuppressWarnings("unchecked")
    public int settleExpired(Long userId) {
        LocalDate today = DateUtil.todayDate();
        LocalTime now = LocalTime.now(DateUtil.IST);
        var q = em.createNativeQuery(
            "SELECT id, symbol, UPPER(COALESCE(instrument_type,'')), expiry_date, strike, buy_price, quantity, "
          + "COALESCE(position_side,'LONG'), COALESCE(brokerage_charges,0), UPPER(COALESCE(charges_source,'')), "
          + "UPPER(COALESCE(segment,'')), user_id FROM trading_journal "
          + "WHERE UPPER(COALESCE(segment,'')) IN ('FUTURES','OPTIONS') AND UPPER(COALESCE(position_status,''))='OPEN' "
          + "AND COALESCE(expiry_date,'') <> '' AND COALESCE(is_manual,0)=1 AND expiry_date <= ?1"
          + (userId == null ? "" : " AND user_id=?2"))
            .setParameter(1, today.toString());
        if (userId != null) q.setParameter(2, userId);
        List<Object[]> rows = q.getResultList();
        int settled = 0;
        for (Object[] r : rows) {
            LocalDate expiry = day(str(r[3]));
            if (expiry == null || !JournalPnl.expired(expiry, today, now)) continue;
            String type = str(r[2]);
            Double strike = r[4] == null ? null : num(r[4]);
            String key = JournalMarketService.priceKey(str(r[10]), str(r[1]), type, str(r[3]), strike);
            Double underlying = market.underlyingClose(str(r[1]), expiry);
            Double own = "FUT".equals(type) ? market.storedClose(key, expiry) : null;
            Double price = JournalPnl.settlement(type, strike, underlying, own);
            if (price == null) continue;
            JournalPnl.Side side = JournalPnl.Side.of(str(r[7]));
            int qty = (int) num(r[6]);
            double entry = num(r[5]);
            boolean typed = "USER".equals(str(r[9]));
            double charges = num(r[8]) + (typed ? 0
                : market.leg(str(r[10]), "INTRADAY", false, side, price, qty).total());
            double gross = JournalPnl.gross(side, entry, price, qty);
            double net = JournalPnl.pnl(side, entry, price, qty, charges);
            long id = ((Number) r[0]).longValue();
            tx.executeWithoutResult(s -> em.createNativeQuery(
                "UPDATE trading_journal SET sell_price=?1, trade_status='CLOSED', position_status='EXPIRED', "
              + "trade_type=CASE WHEN UPPER(COALESCE(position_side,'LONG'))='SHORT' THEN 'BUY' ELSE 'SELL' END, "
              + "gross_pnl=?2, brokerage_charges=?3, net_profit_loss=?4, outcome=?5, "
              + "exit_reason='Expired - settled at the expiry-day close', executed_at=?6, updated_at=?7 "
              + "WHERE id=?8 AND UPPER(COALESCE(position_status,''))='OPEN'")
                .setParameter(1, price).setParameter(2, gross).setParameter(3, JournalPnl.round(charges))
                .setParameter(4, net).setParameter(5, net > 0 ? "Win" : net < 0 ? "Loss" : "Scratch")
                .setParameter(6, expiry + " 15:30:00").setParameter(7, DateUtil.now())
                .setParameter(8, id).executeUpdate());
            settled++;
            log.info("[EquityCurve] Trade {} expired {} and settled at {} (net {}).", id, expiry, price, net);
        }
        return settled;
    }

    // ── Live refresh ─────────────────────────────────────────────────────────

    /** Users the live refresh keeps current: anyone with an open position or a curve. */
    @SuppressWarnings("unchecked")
    List<Long> liveUsers() {
        List<Object> v = em.createNativeQuery(
            "SELECT user_id FROM trading_journal WHERE COALESCE(is_manual,0)=1 AND UPPER(COALESCE(position_status,''))='OPEN' "
          + "UNION SELECT user_id FROM paper_trades WHERE LOWER(COALESCE(status,''))='open' "
          + "UNION SELECT user_id FROM journal_pnl_state").getResultList();
        List<Long> out = new ArrayList<>();
        for (Object o : v) if (o != null) out.add(((Number) o).longValue());
        return out;
    }

    /** Refresh today's point with live prices. The first refresh fixes the user's live start. */
    public void refreshToday(long userId) {
        LocalDate today = DateUtil.todayDate();
        saveState(userId, fingerprint(userId), today);
        rebuild(userId, today);
    }

    /** Every five minutes in the session. Runs on its own thread, never the shared scheduler. */
    @Scheduled(fixedDelay = 300_000, initialDelay = 180_000)
    public void liveTick() {
        LocalDate today = DateUtil.todayDate();
        LocalTime now = LocalTime.now(DateUtil.IST);
        if (!calendar.isTradingDay(today) || now.isBefore(SESSION_START) || now.isAfter(LIVE_END)) return;
        if (!liveRunning.compareAndSet(false, true)) return;
        worker.submit(() -> {
            try {
                for (Long u : liveUsers()) {
                    try { refreshToday(u); }
                    catch (Exception e) { log.warn("[EquityCurve] Live refresh failed for user {}: {}", u, e.getMessage()); }
                }
            } finally {
                liveRunning.set(false);
            }
        });
    }

    /**
     * After the close and again in the evening: settle expiries and rebuild the last week, so
     * official closes stored since replace the day's live marks.
     */
    @Scheduled(cron = "0 5 16,20 * * MON-FRI", zone = "Asia/Kolkata")
    public void afterClose() {
        worker.submit(() -> {
            try {
                settleExpired(null);
                LocalDate from = DateUtil.todayDate().minusDays(7);
                for (Long u : liveUsers()) {
                    try { rebuild(u, from); }
                    catch (Exception e) { log.warn("[EquityCurve] Evening rebuild failed for user {}: {}", u, e.getMessage()); }
                }
            } catch (Exception e) {
                log.warn("[EquityCurve] Evening pass failed: {}", e.getMessage());
            }
        });
    }

    /**
     * Brings a user's points up to date before they are read: a full rebuild when the trades
     * changed outside the journal screens, the missing days when trading days have passed, and a
     * fresh live point when today's is more than five minutes old in the session. Tests whether
     * the stored points are usable, not merely whether some exist.
     */
    @SuppressWarnings("unchecked")
    public void ensureFresh(long userId) {
        List<Object[]> st = em.createNativeQuery(
            "SELECT fingerprint, live_start_date FROM journal_pnl_state WHERE user_id=?1")
            .setParameter(1, userId).getResultList();
        String fp = fingerprint(userId);
        if (st.isEmpty() || !fp.equals(str(st.get(0)[0]))) {
            settleExpired(userId);
            rebuild(userId, null);
            return;
        }
        List<Object[]> last = em.createNativeQuery(
            "SELECT MAX(snap_date), MAX(updated_at) FROM journal_pnl_snapshot WHERE user_id=?1")
            .setParameter(1, userId).getResultList();
        String lastDate = last.isEmpty() ? "" : str(last.get(0)[0]);
        LocalDate end = lastDay();
        if (lastDate.isBlank()) {
            if (!trades(userId).isEmpty()) rebuild(userId, null);
            return;
        }
        LocalDate have = day(lastDate);
        if (have.isBefore(end)) {
            settleExpired(userId);
            rebuild(userId, have);
            return;
        }
        LocalTime now = LocalTime.now(DateUtil.IST);
        boolean session = end.equals(DateUtil.todayDate()) && !now.isAfter(LIVE_END);
        String updated = str(last.get(0)[1]);
        if (session && (updated.isBlank() || ageMs(updated) > LIVE_STALE_MS)) refreshToday(userId);
    }

    private static long ageMs(String stamp) {
        try {
            var t = java.time.LocalDateTime.parse(stamp.substring(0, 19).replace(' ', 'T'));
            return java.time.Duration.between(t, java.time.LocalDateTime.now(DateUtil.IST)).toMillis();
        } catch (Exception e) {
            return Long.MAX_VALUE;
        }
    }

    // ── Reading the curve ────────────────────────────────────────────────────

    /**
     * getEquityCurve({ types, segments, metric, range }).
     *
     * @param types    MANUAL, PAPER (ALL = both)
     * @param segments EQUITY, FUTURES, OPTIONS; at least one
     * @param metric   OPEN, REALISED or TOTAL
     * @param range    1M, 3M, 6M, 1Y or ALL
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> getEquityCurve(long userId, Collection<String> types, Collection<String> segments,
                                              String metric, String range) {
        Map<String, Object> out = new LinkedHashMap<>();
        Set<String> ty = pick(types, JournalPnl.TYPES);
        Set<String> sg = pick(segments, JournalPnl.SEGMENTS);
        String m = metric == null || metric.isBlank() ? "TOTAL" : metric.trim().toUpperCase(Locale.ROOT);
        if (m.equals("REALIZED")) m = "REALISED";
        if (!List.of("OPEN", "REALISED", "TOTAL").contains(m)) m = "TOTAL";
        String r = range == null || range.isBlank() ? "ALL" : range.trim().toUpperCase(Locale.ROOT);
        if (!List.of("1M", "3M", "6M", "1Y", "ALL").contains(r)) r = "ALL";

        try {
            ensureFresh(userId);
        } catch (Exception e) {
            log.warn("[EquityCurve] Refresh before read failed for user {}: {}", userId, e.getMessage());
            out.put("refreshError", e.getMessage());
        }

        List<JournalPnl.Snapshot> rows = new ArrayList<>();
        for (Object[] x : (List<Object[]>) em.createNativeQuery(
                "SELECT snap_date, trade_type, segment, realised, open_pl, total, open_trades, unpriced, source "
              + "FROM journal_pnl_snapshot WHERE user_id=?1 ORDER BY snap_date")
                .setParameter(1, userId).getResultList()) {
            rows.add(new JournalPnl.Snapshot(day(str(x[0])), str(x[1]), str(x[2]), num(x[3]),
                x[4] == null ? null : num(x[4]), x[5] == null ? null : num(x[5]),
                (int) num(x[6]), (int) num(x[7]), str(x[8])));
        }

        List<JournalPnl.Point> pts = JournalPnl.curve(rows, ty, sg, m, r);
        List<Map<String, Object>> points = new ArrayList<>();
        Double prev = null, latest = null, high = null, low = null;
        for (var p : pts) {
            Map<String, Object> pm = new LinkedHashMap<>();
            pm.put("date", p.date().toString());
            pm.put("value", p.value());
            pm.put("change", p.value() != null && prev != null ? JournalPnl.round(p.value() - prev) : null);
            pm.put("segments", p.bySegment());
            points.add(pm);
            if (p.value() != null) {
                prev = p.value();
                latest = p.value();
                high = high == null ? p.value() : Math.max(high, p.value());
                low = low == null ? p.value() : Math.min(low, p.value());
            }
        }
        out.put("success", true);
        out.put("types", ty);
        out.put("segments", sg);
        out.put("metric", m);
        out.put("range", r);
        out.put("points", points);
        out.put("latest", latest);
        out.put("high", high);
        out.put("low", low);
        out.put("rangeLabel", pts.isEmpty() ? "" : pts.get(0).date().format(LABEL) + " – " + pts.get(pts.size() - 1).date().format(LABEL));

        // Stat cards: the latest day under the type and segment filters, whatever the metric.
        List<JournalPnl.Point> all = JournalPnl.curve(rows, ty, sg, "TOTAL", "ALL");
        Map<String, Object> stats = new LinkedHashMap<>();
        if (!all.isEmpty()) {
            var last = all.get(all.size() - 1);
            Double before = null;
            for (int i = all.size() - 2; i >= 0 && before == null; i--) before = all.get(i).total();
            stats.put("asOf", last.date().toString());
            stats.put("totalPl", last.total());
            stats.put("sincePreviousDay", last.total() != null && before != null ? JournalPnl.round(last.total() - before) : null);
            stats.put("realised", last.realised());
            stats.put("openTrades", last.openTrades());
        }
        out.put("stats", stats);

        // The breakdown: Equity, Futures, Options and Paper under the metric, selected or not.
        Map<String, Object> strip = new LinkedHashMap<>();
        for (String s : JournalPnl.CATEGORIES) {
            boolean paper = "PAPER".equals(s);
            List<JournalPnl.Point> one = JournalPnl.curve(rows, List.of(paper ? "PAPER" : "MANUAL"),
                paper ? JournalPnl.SEGMENTS : List.of(s), m, "ALL");
            Map<String, Object> v = new LinkedHashMap<>();
            // No trades is a real 0; a day that could not be priced stays null. (A bare 0.0 here unboxed the
            // null and threw, so the whole equity curve failed with a 500.)
            v.put("value", one.isEmpty() ? Double.valueOf(0.0) : one.get(one.size() - 1).value());
            v.put("selected", paper ? ty.contains("PAPER") : ty.contains("MANUAL") && sg.contains(s));
            strip.put(s, v);
        }
        out.put("segmentBreakdown", strip);

        int unpriced = 0;
        if (!rows.isEmpty()) {
            LocalDate lastDate = rows.get(rows.size() - 1).date();
            for (var s : rows) if (s.date().equals(lastDate) && ty.contains(s.type()) && sg.contains(s.segment())) unpriced += s.unpriced();
        }
        out.put("unpricedLatest", unpriced);
        LocalDate liveStart = liveStart(userId);
        out.put("liveStartDate", liveStart == null ? null : liveStart.toString());
        out.put("footnote", liveStart == null
            ? "Every day so far is rebuilt from that day's closing price. Live recording starts with the "
              + "next market session; from then the last refresh of each trading day is that day's close."
            : "Days before " + liveStart.format(LABEL) + " are rebuilt from each day's closing price; from "
              + liveStart.format(LABEL) + " values are recorded live and the last refresh of each trading "
              + "day is that day's close.");
        return out;
    }

    private static Set<String> pick(Collection<String> asked, List<String> allowed) {
        Set<String> out = new LinkedHashSet<>();
        if (asked != null) {
            for (String a : asked) {
                if (a == null) continue;
                for (String part : a.split(",")) {
                    String p = part.trim().toUpperCase(Locale.ROOT);
                    if ("ALL".equals(p)) out.addAll(allowed);
                    else if (allowed.contains(p)) out.add(p);
                }
            }
        }
        if (out.isEmpty()) out.addAll(allowed);
        return out;
    }

    static LocalDate day(String s) {
        try { return s == null || s.length() < 10 ? null : LocalDate.parse(s.substring(0, 10)); }
        catch (Exception e) { return null; }
    }

    static String str(Object v) { return v == null ? "" : String.valueOf(v).trim(); }

    static double num(Object v) {
        if (v instanceof Number n) return n.doubleValue();
        try { return v == null ? 0 : Double.parseDouble(String.valueOf(v)); } catch (Exception e) { return 0; }
    }
}
