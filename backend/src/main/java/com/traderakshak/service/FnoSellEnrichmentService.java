package com.traderakshak.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.broker.BrokerAccounts;
import com.traderakshak.broker.BrokerModels;
import com.traderakshak.broker.BrokerModels.ContractRef;
import com.traderakshak.broker.BrokerModels.DetailedQuote;
import com.traderakshak.broker.BrokerModels.OptionChain;
import com.traderakshak.broker.BrokerModels.OptionLeg;
import com.traderakshak.broker.BrokerRole;
import com.traderakshak.broker.HistoricalDataProvider;
import com.traderakshak.broker.MarketDataProvider;
import com.traderakshak.service.FnoSellRules.Buildup;
import com.traderakshak.service.FnoSellRules.Check;
import com.traderakshak.service.FnoSellRules.Config;
import com.traderakshak.service.FnoSellRules.DayBar;
import com.traderakshak.service.FnoSellRules.Outcome;
import com.traderakshak.service.FnoSellRules.ScoreInputs;
import com.traderakshak.service.FnoSellRules.ScoreResult;
import com.traderakshak.service.FnoSellRules.StrikePick;
import com.traderakshak.service.FnoSellRules.TradePlan;
import com.traderakshak.service.FnoSellRules.Tracked;
import com.traderakshak.util.DateUtil;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Date;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Gathers the data for the F&amp;O Volume Sell secondary layer and applies {@link FnoSellRules}.
 *
 * <p>Called by {@link FnoVolumeSellService} only for stocks that already are signals.
 * It adds keys to those rows and never removes a row. Broker calls happen on the background
 * thread that already reads option chains each minute - never
 * inside a page request. It is stored on the signal's own row in fno_stoch_sell_signals.
 */
@Slf4j
@Service
public class FnoSellEnrichmentService {

    @PersistenceContext
    private EntityManager em;

    private final AppConfigService settings;
    private final BrokerAccounts accounts;
    private final MarketCalendarService calendar;
    private final TransactionTemplate tx;
    private final TechnicalIndicatorEngine engine;
    private final ObjectMapper json = new ObjectMapper();

    /** When each symbol first was a signal today, from the minute-by-minute scans. */
    private final Map<String, LocalTime> firstSeen = new ConcurrentHashMap<>();
    private volatile LocalDate firstSeenDay;

    private record Timed<T>(long atMs, T value) {}
    private final Map<String, Timed<DetailedQuote>> equityQuotes = new ConcurrentHashMap<>();
    private final Map<String, Timed<DetailedQuote>> futureQuotes = new ConcurrentHashMap<>();
    /** Previous session's futures OI by symbol: fixed for the day, so kept once it has been READ. */
    private final Map<String, Double> prevOi = new ConcurrentHashMap<>();
    /**
     * Reads of it that failed, with the reason. Tried again after {@link #OI_RETRY_MS}: one failed
     * or empty answer used to be kept as "none" for the whole day, which left that stock's OI
     * buildup on Unknown until the next session however often the screen refreshed.
     */
    private final Map<String, Timed<String>> prevOiFailed = new ConcurrentHashMap<>();
    static final long OI_RETRY_MS = 3 * 60_000L;
    /** A rate-limited broker can hold one request for a minute; stop the pass before quotes go old. */
    static final long OI_PASS_MAX_MS = 30_000L;
    private volatile LocalDate marketDay;
    private volatile String marketNote;
    static final long QUOTE_MAX_AGE_MS = 15 * 60_000L;
    static final int OI_HISTORY_PER_PASS = 15;

    public FnoSellEnrichmentService(AppConfigService settings, BrokerAccounts accounts,
                                    MarketCalendarService calendar, TransactionTemplate tx,
                                    TechnicalIndicatorEngine engine) {
        this.settings = settings;
        this.accounts = accounts;
        this.calendar = calendar;
        this.tx = tx;
        this.engine = engine;
    }

    public Config config() {
        return Config.from((k, d) -> {
            String v = settings.getString(k, null);
            if (v == null || v.isBlank()) return d;
            try { return Double.parseDouble(v.trim()); } catch (Exception e) { return d; }
        });
    }

    // ── First seen ───────────────────────────────────────────────────────────

    /** Notes the time each listed stock was first listed today. */
    public void observe(LocalDate day, Collection<String> symbols, LocalTime now) {
        if (!day.equals(firstSeenDay)) {
            firstSeen.clear();
            firstSeenDay = day;
        }
        for (String s : symbols) firstSeen.putIfAbsent(s, now.withNano(0));
    }

    LocalTime firstSeen(LocalDate day, String symbol) {
        return day.equals(firstSeenDay) ? firstSeen.get(symbol) : null;
    }

    // ── Market data (background thread only) ────────────────────────

    /**
     * VWAP and futures quotes for the listed stocks (one request), and the previous session's
     * futures OI for any not read yet today (a few per pass).
     */
    public void refreshMarket(LocalDate day, List<String> symbols) {
        if (symbols == null || symbols.isEmpty()) return;
        if (!day.equals(marketDay)) {
            equityQuotes.clear();
            futureQuotes.clear();
            prevOi.clear();
            prevOiFailed.clear();
            marketDay = day;
        }
        Map<String, LocalDate> futExpiry = tx.execute(s -> nearFutureExpiry(symbols, day));
        Map<String, ContractRef> futs = new LinkedHashMap<>();
        for (String s : symbols) {
            LocalDate e = futExpiry == null ? null : futExpiry.get(s);
            if (e != null) futs.put(s, new ContractRef(s, e, "FUT", null));
        }
        try {
            BrokerModels.DetailedQuotes q = accounts.registry().call(BrokerAccounts.SYSTEM_USER_ID, BrokerRole.MARKET_DATA,
                MarketDataProvider.class, "fno-sell-detailed-quotes",
                p -> p.detailedQuotes(accounts.active(BrokerAccounts.SYSTEM_USER_ID, p.key()), symbols, futs.values()));
            long now = System.currentTimeMillis();
            q.equities().forEach((k, v) -> equityQuotes.put(k, new Timed<>(now, v)));
            futs.forEach((sym, ref) -> {
                DetailedQuote v = q.contracts().get(ref);
                if (v != null) futureQuotes.put(sym, new Timed<>(now, v));
            });
            marketNote = null;
        } catch (Exception e) {
            marketNote = "VWAP and futures OI unavailable from the Market Data broker: " + e.getMessage();
            log.debug("[FnoSell] {}", marketNote);
        }
        readPreviousOi(day, futs);
    }

    /** The previous session's OI of each future not read yet, the ones never tried first. */
    private void readPreviousOi(LocalDate day, Map<String, ContractRef> futs) {
        LocalDate prevSession = previousTradingDay(day);
        if (prevSession == null) return;
        long started = System.currentTimeMillis();
        int n = 0;
        for (String sym : oiDue(futs.keySet(), started)) {
            if (n++ >= OI_HISTORY_PER_PASS || System.currentTimeMillis() - started > OI_PASS_MAX_MS) break;
            try {
                Map<LocalDate, Double> oi = accounts.registry().call(BrokerAccounts.SYSTEM_USER_ID, BrokerRole.BACKFILL,
                    HistoricalDataProvider.class, "fno-sell-prev-oi", p -> {
                        var account = accounts.active(BrokerAccounts.SYSTEM_USER_ID, p.key());
                        if (account == null) throw new BrokerModels.BrokerException("OI-LOGIN",
                            "no usable " + p.displayName() + " login (token missing or expired)");
                        return p.contractDailyOpenInterest(account, futs.get(sym), prevSession.minusDays(10), prevSession);
                    });
                // Only that session's own figure: an older day's OI would show a two-day change as one day's.
                notePreviousOi(sym, oi == null ? null : oi.get(prevSession), "the broker has no OI for " + prevSession + " yet");
            } catch (Exception e) {
                notePreviousOi(sym, null, e.getMessage());
            }
        }
    }

    /** The stocks whose previous OI should be read now: never tried first, then failures old enough to retry. */
    List<String> oiDue(Collection<String> symbols, long nowMs) {
        List<String> due = new ArrayList<>();
        for (String s : symbols) if (!prevOi.containsKey(s) && !prevOiFailed.containsKey(s)) due.add(s);
        for (String s : symbols) {
            Timed<String> f = prevOi.containsKey(s) ? null : prevOiFailed.get(s);
            if (f != null && nowMs - f.atMs() >= OI_RETRY_MS) due.add(s);
        }
        return due;
    }

    void notePreviousOi(String symbol, Double oi, String reasonIfNone) {
        if (oi != null && oi > 0) {
            prevOi.put(symbol, oi);
            prevOiFailed.remove(symbol);
        } else {
            prevOiFailed.put(symbol, new Timed<>(System.currentTimeMillis(), reasonIfNone));
            log.debug("[FnoSell] Previous OI for {} unavailable: {}", symbol, reasonIfNone);
        }
    }

    /** Why a stock's buildup is Unknown, in words for the screen; null when it is known. */
    private String buildupNote(String sym, DetailedQuote fq, Double futChg, Double oiChg) {
        if (futChg != null && oiChg != null) return null;
        if (fq == null) return marketNote != null ? marketNote : "Waiting for the first futures quote of this stock; read once a minute.";
        if (futChg == null) return "The futures quote has no previous close.";
        if (prevOi.get(sym) == null) {
            Timed<String> f = prevOiFailed.get(sym);
            return f == null ? "Waiting for the previous session's OI." : "Previous session's OI not read: " + f.value() + ". Tried again every few minutes.";
        }
        return "The futures quote has no OI.";
    }

    private <T> T fresh(Map<String, Timed<T>> m, String key) {
        Timed<T> t = m.get(key);
        return t == null || System.currentTimeMillis() - t.atMs() > QUOTE_MAX_AGE_MS ? null : t.value();
    }

    // ── Enrich ───────────────────────────────────────────────────────────────

    /**
     * Adds the secondary keys to each signal's row. {@code chainOf} gives the
     * option chain already read for "SYMBOL|expiry", or null. Rows are changed in place; none is
     * added or removed.
     */
    public void enrich(LocalDate day, LocalDateTime now, List<Map<String, Object>> rows, Function<String, OptionChain> chainOf) {
        if (rows == null || rows.isEmpty()) return;
        Config c = config();
        List<String> syms = rows.stream().map(r -> String.valueOf(r.get("symbol"))).toList();
        Map<String, List<DayBar>> bars = dailyBars(syms, day, Math.max(80, c.emaPeriod() * 4));
        Map<String, Double> orLow = openingRangeLow(syms, day);
        Double nifty = indexChange(NIFTY_NAMES, day);
        Map<String, Double> sectorCache = new HashMap<>();
        Map<String, String> events = eventsOn(day, syms, c.marketWideEvents());
        for (Map<String, Object> row : rows) {
            try {
                enrichRow(row, day, now, c, bars, orLow, nifty, sectorCache, events, chainOf);
            } catch (Exception e) {
                row.put("enrichment_error", e.getMessage());
                log.debug("[FnoSell] Enrichment failed for {}: {}", row.get("symbol"), e.getMessage());
            }
        }
        if (marketNote != null && day.equals(marketDay)) rows.get(0).put("market_note", marketNote);
    }

    private void enrichRow(Map<String, Object> row, LocalDate day, LocalDateTime now, Config c,
                           Map<String, List<DayBar>> bars, Map<String, Double> orLow, Double nifty,
                           Map<String, Double> sectorCache, Map<String, String> events,
                           Function<String, OptionChain> chainOf) {
        String sym = String.valueOf(row.get("symbol"));
        double price = num(row.get("close"));
        DetailedQuote fq = fresh(futureQuotes, sym);
        Double poi = prevOi.get(sym);
        Double futChg = fq == null ? null : FnoSellRules.pctChange(fq.ltp(), fq.prevClose());
        Double oiChg = fq == null ? null : FnoSellRules.pctChange(fq.openInterest(), poi);
        Buildup b = FnoSellRules.buildup(futChg, oiChg, c.neutralOiPct());
        DetailedQuote eq = fresh(equityQuotes, sym);
        Double vwap = eq == null ? null : eq.vwap();

        List<DayBar> hist = bars.getOrDefault(sym, List.of());
        Double prevLow = hist.isEmpty() ? null : hist.get(hist.size() - 1).low();
        List<Double> closes = new ArrayList<>();
        for (DayBar x : hist) closes.add(x.close());
        closes.add(price);
        Double ema = FnoSellRules.ema(closes, c.emaPeriod());
        double swing = eq != null && eq.high() != null ? Math.max(eq.high(), price) : price;
        for (int i = Math.max(0, hist.size() - (c.swingLookback() - 1)); i < hist.size(); i++) swing = Math.max(swing, hist.get(i).high());

        String sector = row.get("sector") == null ? null : String.valueOf(row.get("sector"));
        String sectorIndex = sectorIndexName(sector);
        Double sectorChg = null;
        if (sectorIndex != null) sectorChg = sectorCache.computeIfAbsent(sectorIndex, k -> indexChange(SECTOR_INDEX.get(sector), day));

        String expiry = row.get("expiry") == null ? null : String.valueOf(row.get("expiry"));
        OptionChain chain = expiry == null || chainOf == null ? null : chainOf.apply(sym + "|" + expiry);
        Double[] oiFlow = chain == null ? new Double[]{null, null} : FnoSellRules.optionOiChange(chain.legs(), price);
        LocalTime seen = firstSeen(day, sym);
        Boolean nextCandle = FnoSellRules.nextCandleValid(seen, now.toLocalTime(), c.candleMinutes());
        String ev = events == null ? null : events.get(sym);
        Boolean eventDay = events == null ? null : ev != null;

        ScoreResult sr = FnoSellRules.score(new ScoreInputs(b, futChg, oiChg, price, vwap, prevLow, orLow.get(sym), ema,
            num(row.get("volume")), num(row.get("avg_volume_20")), nifty, sectorChg, sectorIndex,
            oiFlow[0], oiFlow[1], nextCandle, seen, eventDay, ev), c);
        TradePlan plan = FnoSellRules.plan(price, vwap, swing, c.rrMin());

        row.put("buildup", b.name());
        row.put("buildup_label", b.label);
        row.put("buildup_note", buildupNote(sym, fq, futChg, oiChg));
        row.put("fut_price_change_pct", futChg);
        row.put("fut_oi_change_pct", oiChg);
        row.put("vwap", vwap == null ? null : FnoSellRules.round2(vwap));
        row.put("score", sr.score());
        row.put("score_label", sr.label());
        row.put("checks", sr.checks().stream().map(Check::toMap).toList());
        row.put("plan", plan.toMap());
        row.put("first_seen", seen == null ? null : seen.toString());

        Double atmIv = atmPutIv(chain, price);
        row.put("atm_iv", atmIv);
        List<Map<String, Object>> picks = new ArrayList<>();
        String peNote;
        if (sr.score() < c.peMinScore()) {
            peNote = "PE suggestion only for a score of " + c.peMinScore() + " or more.";
        } else if (chain == null) {
            peNote = "Option chain not read yet for " + sym + "; the suggestion appears once it is.";
        } else if (row.get("trading_days_left") instanceof Number d && FnoSellRules.useNextExpiry(d.intValue(), c)) {
            peNote = "Expiry is fewer than " + c.minDaysToExpiry() + " trading days away; the next expiry's chain is needed.";
        } else {
            Double ivPct = FnoSellRules.percentile(atmIv, ivHistory(sym, day), c.ivMinHistory());
            int lot = row.get("lot_size") instanceof Number l ? l.intValue() : 1;
            for (StrikePick p : FnoSellRules.pickPuts(chain.legs(), price, expiry, ivPct, lot, plan, c, 2)) picks.add(p.toMap());
            peNote = picks.isEmpty() ? "No put strike scored above zero (liquidity, spread or delta)."
                : (ivPct == null ? "IV percentile needs " + c.ivMinHistory() + " stored days of this stock's IV; not scored yet. " : "")
                  + "For analysis only, not investment advice.";
        }
        row.put("pe_suggestions", picks);
        row.put("pe_note", peNote);
    }

    private static Double atmPutIv(OptionChain chain, double spot) {
        if (chain == null) return null;
        OptionLeg best = null;
        for (OptionLeg l : chain.legs())
            if ("PE".equals(l.optionType()) && l.iv() != null && (best == null || Math.abs(l.strike() - spot) < Math.abs(best.strike() - spot))) best = l;
        return best == null ? null : best.iv();
    }

    // ── Stored beside the signal ─────────────────────────────────────────────

    /** Writes the option and secondary columns of one stored signal. Run inside the caller's transaction. */
    public void persist(long id, Map<String, Object> r, boolean done) {
        @SuppressWarnings("unchecked") Map<String, Object> plan = (Map<String, Object>) r.get("plan");
        Object[] v = {str(r.get("expiry")), str(r.get("trading_days_left")), str(r.get("strike")), str(r.get("option_type")),
            str(r.get("premium")), str(r.get("lot_size")), str(r.get("oi")), str(r.get("option_fetched_at")), str(r.get("option_status")),
            str(r.get("buildup")), str(r.get("fut_price_change_pct")), str(r.get("fut_oi_change_pct")), str(r.get("vwap")),
            str(r.get("score")), str(r.get("score_label")), write(r.get("checks")), write(r.get("pe_suggestions")),
            str(plan == null ? null : plan.get("stop_loss")), str(plan == null ? null : plan.get("target")),
            str(plan == null ? null : plan.get("stop_basis")), str(r.get("first_seen")), str(r.get("atm_iv"))};
        var q = em.createNativeQuery("UPDATE fno_stoch_sell_signals SET expiry_date=CAST(?1 AS DATE), trading_days_left=CAST(?2 AS INTEGER), "
            + "strike=CAST(?3 AS DOUBLE PRECISION), option_type=?4, premium=CAST(?5 AS DOUBLE PRECISION), lot_size=CAST(?6 AS INTEGER), "
            + "open_interest=CAST(?7 AS DOUBLE PRECISION), option_fetched_at=?8, option_status=?9, buildup=?10, "
            + "fut_price_change_pct=CAST(?11 AS DOUBLE PRECISION), fut_oi_change_pct=CAST(?12 AS DOUBLE PRECISION), "
            + "vwap=CAST(?13 AS DOUBLE PRECISION), score=CAST(?14 AS INTEGER), score_label=?15, checklist=?16, pe_suggestions=?17, "
            + "stop_loss=CAST(?18 AS DOUBLE PRECISION), target=CAST(?19 AS DOUBLE PRECISION), stop_basis=?20, first_seen=?21, "
            + "atm_iv=CAST(?22 AS DOUBLE PRECISION), details_final=?23 WHERE id=?24");
        for (int i = 0; i < v.length; i++) q.setParameter(i + 1, v[i]);
        q.setParameter(23, done).setParameter(24, id).executeUpdate();
    }

    /** Columns {@link #readStored} reads first, then {@link #STORED_COLUMNS}. */
    public static final String OPTION_COLUMNS = "to_char(expiry_date,'YYYY-MM-DD'), trading_days_left, strike, option_type, premium, lot_size, "
        + "open_interest, option_fetched_at, option_status";

    /** The stored option and secondary columns of a signal, in the same shape as the live keys. */
    public void readStored(Map<String, Object> row, Object[] x, int at, double entry) {
        String[] option = {"expiry", "trading_days_left", "strike", "option_type", "premium", "lot_size", "oi", "option_fetched_at", "option_status"};
        for (int i = 0; i < option.length; i++) row.put(option[i], x[at + i]);
        int from = at + option.length;
        Config c = config();
        String b = (String) x[from];
        row.put("buildup", b);
        row.put("buildup_label", b == null ? null : Buildup.valueOf(b).label);
        row.put("fut_price_change_pct", x[from + 1]);
        row.put("fut_oi_change_pct", x[from + 2]);
        row.put("vwap", x[from + 3]);
        row.put("score", x[from + 4]);
        row.put("score_label", x[from + 5]);
        row.put("checks", read(x[from + 6]));
        List<Map<String, Object>> pe = read(x[from + 7]);
        row.put("pe_suggestions", pe);
        Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("entry", entry);
        plan.put("stop_loss", x[from + 8]);
        plan.put("target", x[from + 9]);
        plan.put("stop_basis", x[from + 10]);
        row.put("plan", plan);
        row.put("first_seen", x[from + 11] == null || "".equals(x[from + 11]) ? null : x[from + 11]);
        row.put("atm_iv", x[from + 12]);
        row.put("outcome", x[from + 13]);
        row.put("outcome_date", x[from + 14]);
        row.put("outcome_price", x[from + 15]);
        row.put("outcome_r", x[from + 16]);
        if (x[from + 4] == null) row.put("pe_note", "No score was recorded for this signal.");
        else if (pe != null && !pe.isEmpty()) row.put("pe_note", "For analysis only, not investment advice.");
        else if (x[from + 4] instanceof Number n && n.intValue() < c.peMinScore())
            row.put("pe_note", "PE suggestion only for a score of " + c.peMinScore() + " or more.");
        else row.put("pe_note", "No put suggestion was recorded with the signal.");
    }

    /** Columns {@link #readStored} expects, in order, for a SELECT on fno_stoch_sell_signals. */
    public static final String STORED_COLUMNS = "buildup, fut_price_change_pct, fut_oi_change_pct, vwap, score, score_label, "
        + "checklist, pe_suggestions, stop_loss, target, stop_basis, first_seen, atm_iv, outcome, "
        + "to_char(outcome_date,'YYYY-MM-DD'), outcome_price, outcome_r";

    // ── 4. Outcomes, stats, backtest ─────────────────────────────────────────

    /** After the close: decide the outcome of stored signals still open. */
    @Scheduled(cron = "0 10 16,20 * * MON-FRI", zone = "Asia/Kolkata")
    public void updateOutcomesJob() {
        try {
            updateOutcomes();
        } catch (Exception e) {
            log.warn("[FnoSell] Outcome update failed: {}", e.getMessage());
        }
    }

    @SuppressWarnings("unchecked")
    public int updateOutcomes() {
        Config c = config();
        LocalDate today = LocalDate.now(DateUtil.IST);
        List<Object[]> open = em.createNativeQuery(
            "SELECT to_char(signal_date,'YYYY-MM-DD'), symbol, price, stop_loss, target, id FROM fno_stoch_sell_signals "
          + "WHERE (outcome IS NULL OR outcome = 'OPEN') AND signal_date < :today")
            .setParameter("today", Date.valueOf(today)).getResultList();
        if (open.isEmpty()) return 0;
        Set<String> syms = new TreeSet<>();
        LocalDate earliest = today;
        for (Object[] o : open) {
            syms.add(String.valueOf(o[1]));
            LocalDate d = LocalDate.parse(String.valueOf(o[0]));
            if (d.isBefore(earliest)) earliest = d;
        }
        Map<String, List<DayBar>> bars = barsBetween(new ArrayList<>(syms), earliest.minusDays(15), today);
        int changed = 0;
        for (Object[] o : open) {
            LocalDate d = LocalDate.parse(String.valueOf(o[0]));
            String sym = String.valueOf(o[1]);
            double entry = num(o[2]);
            Double stop = o[3] == null ? null : num(o[3]);
            Double target = o[4] == null ? null : num(o[4]);
            List<DayBar> all = bars.getOrDefault(sym, List.of());
            String basis = null;
            if (stop == null) {
                // Stored before the plan existed: the swing high up to the signal day, no VWAP.
                double swing = entry;
                List<DayBar> upTo = all.stream().filter(b -> !b.date().isAfter(d)).toList();
                for (int i = Math.max(0, upTo.size() - c.swingLookback()); i < upTo.size(); i++) swing = Math.max(swing, upTo.get(i).high());
                TradePlan p = FnoSellRules.plan(entry, null, swing, c.rrMin());
                stop = p.stopLoss();
                target = p.target();
                basis = "Swing high (added after the signal)";
            }
            List<DayBar> after = all.stream().filter(b -> b.date().isAfter(d)).toList();
            Outcome out = FnoSellRules.outcome(entry, stop, target, after, c.maxHoldDays());
            final Double s = stop, t = target;
            final String bs = basis;
            tx.executeWithoutResult(st -> em.createNativeQuery(
                "UPDATE fno_stoch_sell_signals SET stop_loss=COALESCE(stop_loss, CAST(? AS DOUBLE PRECISION)), "
              + "target=COALESCE(target, CAST(? AS DOUBLE PRECISION)), stop_basis=COALESCE(stop_basis, ?), outcome=?, "
              + "outcome_date=CAST(? AS DATE), outcome_price=CAST(? AS DOUBLE PRECISION), outcome_r=CAST(? AS DOUBLE PRECISION), "
              + "outcome_updated_at=now() WHERE id=?")
                .setParameter(1, str(s)).setParameter(2, str(t)).setParameter(3, bs)
                .setParameter(4, out.result())
                .setParameter(5, out.date() == null ? null : out.date().toString())
                .setParameter(6, str(out.exitPrice())).setParameter(7, str(out.r()))
                .setParameter(8, o[5]).executeUpdate());
            changed++;
        }
        return changed;
    }

    /** Win rate and expectancy of the stored signals of one candle width. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> stats(String timeframe) {
        FnoStochSellRules.Timeframe tf = FnoStochSellRules.Timeframe.of(timeframe);
        try { updateOutcomes(); } catch (Exception e) { log.debug("[FnoSell] Outcome refresh skipped: {}", e.getMessage()); }
        Config c = config();
        List<Object[]> rows = em.createNativeQuery(
            "SELECT buildup, score, score_label, checklist, outcome, outcome_r, to_char(signal_date,'YYYY-MM-DD') "
          + "FROM fno_stoch_sell_signals WHERE timeframe = ?1 ORDER BY signal_date").setParameter(1, tf.key).getResultList();
        List<Tracked> tracked = new ArrayList<>();
        for (Object[] r : rows) tracked.add(new Tracked((String) r[0], r[1] == null ? null : ((Number) r[1]).intValue(),
            (String) r[2], checkStatus(read(r[3])), (String) r[4], r[5] == null ? null : num(r[5])));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("source", "Stored signals, Stoch RSI on the " + tf.label + " candle");
        out.put("from", rows.isEmpty() ? null : rows.get(0)[6]);
        out.put("to", rows.isEmpty() ? null : rows.get(rows.size() - 1)[6]);
        out.put("max_hold_days", c.maxHoldDays());
        out.put("rr", c.rrMin());
        out.put("groups", FnoSellRules.stats(tracked));
        out.put("note", "Each signal is a short on the stock from its price at the signal, stop at the swing high or VWAP "
            + "(the nearer above the price), target at " + c.rrMin() + "R, judged on the daily bars after the signal day; "
            + "a bar touching both counts as the stop. Not hit within " + c.maxHoldDays() + " sessions: a time exit at that close. "
            + "Win = R above 0. Days worked out later from stored candles have no score and count only in the first row.");
        return out;
    }

    /**
     * All five conditions replayed on daily candles over the last {@code days} sessions, with the
     * checks daily data can answer, and the first three alone for comparison. Nothing is stored.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> backtest(int days) {
        Config c = config();
        int n = Math.max(5, Math.min(250, days));
        LocalDate today = LocalDate.now(DateUtil.IST);
        List<String> universe = FnoVolumeSellService.eligible(FnoVolumeSellService.contractRows(em, today));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("days_requested", n);
        if (universe.isEmpty()) {
            out.put("groups", List.of());
            out.put("note", "No F&O stock list: fetch the stock list on the Data page.");
            return out;
        }
        Map<String, List<double[]>> raw = new HashMap<>();     // [epochDay, high, low, close, volume], oldest first
        List<Object[]> rows = em.createNativeQuery(
            "SELECT sym, td, high, low, close, vol FROM ("
          + " SELECT DISTINCT ON (UPPER(TRIM(symbol)), trade_date) UPPER(TRIM(symbol)) AS sym, trade_date AS td, high, low, close,"
          + "        COALESCE(total_volume, volume) AS vol FROM broker_market_candles"
          + " WHERE UPPER(COALESCE(candle_mode,'')) = 'DAILY' AND close > 0 AND trade_date >= :from AND trade_date < :today"
          + "   AND UPPER(TRIM(symbol)) IN (:syms)"
          + " ORDER BY UPPER(TRIM(symbol)), trade_date, updated_at DESC NULLS LAST) d ORDER BY sym, td")
            .setParameter("from", today.minusDays((long) (n * 1.6) + 260).toString())
            .setParameter("today", today.toString()).setParameter("syms", universe).getResultList();
        TreeSet<LocalDate> dates = new TreeSet<>();
        for (Object[] r : rows) {
            LocalDate d = LocalDate.parse(String.valueOf(r[1]).substring(0, 10));
            dates.add(d);
            raw.computeIfAbsent(String.valueOf(r[0]), k -> new ArrayList<>())
                .add(new double[]{d.toEpochDay(), num(r[2]), num(r[3]), num(r[4]), num(r[5])});
        }
        List<LocalDate> window = new ArrayList<>(dates.descendingSet()).subList(0, Math.min(n, dates.size()));
        Set<LocalDate> inWindow = new HashSet<>(window);
        Map<String, String> sectors = sectors();
        Map<LocalDate, Double> niftyChg = indexDailyChanges(NIFTY_NAMES, dates);
        Map<String, Map<LocalDate, Double>> sectorChg = new HashMap<>();
        Map<LocalDate, Set<String>> eventDays = eventsBetween(window.isEmpty() ? today : Collections.min(window), today, c.marketWideEvents());

        List<Tracked> tracked = new ArrayList<>(), volumePrice = new ArrayList<>();
        int notJudged = 0;
        List<Map<String, Object>> sample = new ArrayList<>();
        for (Map.Entry<String, List<double[]>> e : raw.entrySet()) {
            String sym = e.getKey();
            List<double[]> b = e.getValue();
            for (int i = FnoVolumeSellService.LOOKBACK; i < b.size(); i++) {
                LocalDate d = LocalDate.ofEpochDay((long) b.get(i)[0]);
                if (!inWindow.contains(d)) continue;
                List<double[]> past = new ArrayList<>();
                for (int k = i - 1; k >= i - FnoVolumeSellService.LOOKBACK; k--) past.add(new double[]{b.get(k)[3], b.get(k)[4]});
                FnoVolumeSellService.Candidate cand = FnoVolumeSellService.evaluate(sym, sectors.get(sym), b.get(i)[3], b.get(i)[4], past, d.toString());
                if (cand == null) continue;
                List<Double> closes = new ArrayList<>();
                for (int k = 0; k <= i; k++) closes.add(b.get(k)[3]);
                String sector = sectors.get(sym);
                String sIdx = sectorIndexName(sector);
                Double sChg = sIdx == null ? null
                    : sectorChg.computeIfAbsent(sIdx, k -> indexDailyChanges(SECTOR_INDEX.get(sector), dates)).get(d);
                Boolean ev = eventDays == null ? null : eventDays.getOrDefault(d, Set.of()).contains(sym) || eventDays.getOrDefault(d, Set.of()).contains("*");
                ScoreResult sr = FnoSellRules.score(new ScoreInputs(Buildup.UNKNOWN, null, null, cand.price(), null,
                    b.get(i - 1)[2], null, FnoSellRules.ema(closes, c.emaPeriod()), cand.volume(), cand.avgVolume20(),
                    niftyChg.get(d), sChg, sIdx, null, null, null, null, ev, ev != null && ev ? "Event in the calendar" : null), c);
                double swing = cand.price();
                for (int k = Math.max(0, i - c.swingLookback() + 1); k <= i; k++) swing = Math.max(swing, b.get(k)[1]);
                TradePlan plan = FnoSellRules.plan(cand.price(), null, swing, c.rrMin());
                List<DayBar> after = new ArrayList<>();
                for (int k = i + 1; k < b.size() && after.size() < c.maxHoldDays(); k++)
                    after.add(new DayBar(LocalDate.ofEpochDay((long) b.get(k)[0]), b.get(k)[1], b.get(k)[2], b.get(k)[3]));
                Outcome o = FnoSellRules.outcome(cand.price(), plan.stopLoss(), plan.target(), after, c.maxHoldDays());
                Map<String, String> st = new LinkedHashMap<>();
                for (Check ch : sr.checks()) st.put(ch.key(), ch.status().name());
                Tracked t = new Tracked(Buildup.UNKNOWN.name(), sr.score(), sr.label(), st, o.result(), o.r());
                volumePrice.add(t);
                List<FnoStochSellRules.Bar> series = new ArrayList<>();
                for (int k = Math.max(0, i - 299); k <= i; k++)
                    series.add(new FnoStochSellRules.Bar(LocalDate.ofEpochDay((long) b.get(k)[0]).atTime(FnoStochSellRules.OPEN), b.get(k)[3]));
                FnoStochSellRules.Reading cross = FnoStochSellRules.read(engine, series, FnoStochSellRules.Timeframe.DAILY, d.atTime(16, 0),
                    d.atTime(FnoStochSellRules.OPEN), false, dates::contains).reading();
                if (cross == null) notJudged++;
                if (cross == null || !cross.qualifies()) continue;
                tracked.add(t);
                if (sample.size() < 400) {
                    Map<String, Object> s = new LinkedHashMap<>();
                    s.put("date", d.toString());
                    s.put("symbol", sym);
                    s.put("close", cand.price());
                    s.put("relative_volume", cand.relativeVolume());
                    s.put("score", sr.score());
                    s.put("score_label", sr.label());
                    s.put("outcome", o.result());
                    s.put("r", o.r());
                    sample.add(s);
                }
            }
        }
        sample.sort((a, z) -> String.valueOf(z.get("date")).compareTo(String.valueOf(a.get("date"))));
        out.put("from", window.isEmpty() ? null : Collections.min(window).toString());
        out.put("to", window.isEmpty() ? null : Collections.max(window).toString());
        out.put("sessions", window.size());
        out.put("signals", tracked.size());
        List<Map<String, Object>> groups = new ArrayList<>(FnoSellRules.stats(tracked));
        groups.add(1, FnoSellRules.group("First three conditions only (no Stoch RSI)", "VOLUME_PRICE", volumePrice));
        out.put("groups", groups);
        out.put("signals_sample", sample);
        out.put("not_in_backtest", List.of("BUILDUP", "VWAP", "OPTION_OI", "NEXT_CANDLE", "TIMING"));
        out.put("note", "Replays all five conditions on daily candles: the day's close, its full volume and the Stoch RSI of the daily "
            + "candle, so it matches the Daily setting, not the 1 hour one. OI buildup, VWAP, the option chain, next-candle and "
            + "timing need intraday or derivative history that is not stored, so they are NA here. The F&O list is today's, so "
            + "stocks that left the segment are missing." + (notJudged > 0 ? " " + notJudged
            + " candidates had too little unbroken daily history for Stoch RSI and were left out." : ""));
        return out;
    }

    private static Map<String, String> checkStatus(List<Map<String, Object>> checks) {
        if (checks == null) return null;
        Map<String, String> m = new LinkedHashMap<>();
        for (Map<String, Object> ch : checks) m.put(String.valueOf(ch.get("key")), String.valueOf(ch.get("status")));
        return m;
    }

    // ── Data lookups ─────────────────────────────────────────────────────────

    /** The nearest stock future expiring AFTER today (an expiring contract's OI is rolling over). */
    @SuppressWarnings("unchecked")
    private Map<String, LocalDate> nearFutureExpiry(List<String> syms, LocalDate day) {
        Map<String, LocalDate> out = new HashMap<>();
        List<Object[]> rows = em.createNativeQuery(
            "SELECT UPPER(TRIM(underlying_symbol)), MIN(expiry_date) FROM dhan_instruments WHERE exchange_segment = 'NSE_FNO' "
          + "AND instrument = 'FUTSTK' AND expiry_date > :d AND UPPER(TRIM(underlying_symbol)) IN (:s) GROUP BY 1")
            .setParameter("d", day.toString()).setParameter("s", syms).getResultList();
        for (Object[] r : rows) {
            try { out.put(String.valueOf(r[0]), LocalDate.parse(String.valueOf(r[1]).substring(0, 10))); } catch (Exception ignored) {}
        }
        return out;
    }

    /** Up to {@code count} daily bars before {@code day}, oldest first. */
    private Map<String, List<DayBar>> dailyBars(List<String> syms, LocalDate day, int count) {
        Map<String, List<DayBar>> all = barsBetween(syms, day.minusDays(count * 2L + 20), day.minusDays(1));
        Map<String, List<DayBar>> out = new HashMap<>();
        all.forEach((k, v) -> out.put(k, v.size() > count ? v.subList(v.size() - count, v.size()) : v));
        return out;
    }

    @SuppressWarnings("unchecked")
    private Map<String, List<DayBar>> barsBetween(List<String> syms, LocalDate from, LocalDate to) {
        Map<String, List<DayBar>> out = new HashMap<>();
        if (syms.isEmpty()) return out;
        List<Object[]> rows = em.createNativeQuery(
            "SELECT DISTINCT ON (UPPER(TRIM(symbol)), trade_date) UPPER(TRIM(symbol)), trade_date, high, low, close "
          + "FROM broker_market_candles WHERE UPPER(COALESCE(candle_mode,'')) = 'DAILY' AND close > 0 "
          + "AND trade_date >= :f AND trade_date <= :t AND UPPER(TRIM(symbol)) IN (:s) "
          + "ORDER BY UPPER(TRIM(symbol)), trade_date, updated_at DESC NULLS LAST")
            .setParameter("f", from.toString()).setParameter("t", to.toString()).setParameter("s", syms).getResultList();
        for (Object[] r : rows) {
            try {
                out.computeIfAbsent(String.valueOf(r[0]), k -> new ArrayList<>()).add(new DayBar(
                    LocalDate.parse(String.valueOf(r[1]).substring(0, 10)), num(r[2]), num(r[3]), num(r[4])));
            } catch (Exception ignored) {}
        }
        return out;
    }

    /** Low of the first 15 minutes, from stored 1-minute bars; absent when they were not recorded. */
    @SuppressWarnings("unchecked")
    private Map<String, Double> openingRangeLow(List<String> syms, LocalDate day) {
        Map<String, Double> out = new HashMap<>();
        try {
            List<Object[]> rows = em.createNativeQuery(
                "SELECT UPPER(TRIM(symbol)), MIN(low), COUNT(*) FROM broker_market_candles WHERE UPPER(COALESCE(candle_mode,'')) = 'INTRADAY' "
              + "AND interval_key = 1 AND trade_date = :d AND low > 0 AND UPPER(TRIM(symbol)) IN (:s) "
              + "AND substring(candle_time from 12 for 5) >= '09:15' AND substring(candle_time from 12 for 5) < '09:30' GROUP BY 1")
                .setParameter("d", day.toString()).setParameter("s", syms).getResultList();
            for (Object[] r : rows) if (num(r[2]) >= 10) out.put(String.valueOf(r[0]), num(r[1]));   // most of the 15 minutes present
        } catch (Exception e) {
            log.debug("[FnoSell] Opening range unavailable: {}", e.getMessage());
        }
        return out;
    }

    static final List<String> NIFTY_NAMES = List.of("NIFTY", "NIFTY50");
    /** NIFTY 500 industry -> its NSE sector index, as the live feed and the NSE index file name it. */
    static final Map<String, List<String>> SECTOR_INDEX = Map.ofEntries(
        Map.entry("Financial Services", List.of("FINNIFTY", "NIFTYFINSERVICE", "NIFTYFINANCIALSERVICES")),
        Map.entry("Information Technology", List.of("NIFTYIT")),
        Map.entry("Healthcare", List.of("NIFTYHEALTHCARE", "NIFTYHEALTHCAREINDEX", "NIFTYPHARMA")),
        Map.entry("Automobile and Auto Components", List.of("NIFTYAUTO")),
        Map.entry("Fast Moving Consumer Goods", List.of("NIFTYFMCG")),
        Map.entry("Metals & Mining", List.of("NIFTYMETAL")),
        Map.entry("Oil Gas & Consumable Fuels", List.of("NIFTYOILANDGAS", "NIFTYOILGAS")),
        Map.entry("Power", List.of("NIFTYPOWER", "NIFTYENERGY")),
        Map.entry("Realty", List.of("NIFTYREALTY")),
        Map.entry("Media Entertainment & Publication", List.of("NIFTYMEDIA")),
        Map.entry("Consumer Durables", List.of("NIFTYCONSRDURBL", "NIFTYCONSUMERDURABLES")),
        Map.entry("Capital Goods", List.of("NIFTYCAPITALGOODS")),
        Map.entry("Chemicals", List.of("NIFTYCHEMICALS")),
        Map.entry("Construction Materials", List.of("NIFTYCEMENT")),
        Map.entry("Construction", List.of("NIFTYCONSTRUCTION", "NIFTYINFRA", "NIFTYINFRASTRUCTURE")),
        Map.entry("Services", List.of("NIFTYSERVSECTOR", "NIFTYSERVICESSECTOR")),
        Map.entry("Consumer Services", List.of("NIFTYCONSUMERSERVICES")));

    static String sectorIndexName(String industry) {
        List<String> n = industry == null ? null : SECTOR_INDEX.get(industry);
        return n == null ? null : n.get(0);
    }

    /** Today's % change of an index: today's live daily bar against the previous session's close. */
    @SuppressWarnings("unchecked")
    Double indexChange(List<String> names, LocalDate day) {
        if (names == null) return null;
        try {
            List<Object> now = em.createNativeQuery(
                "SELECT close FROM broker_index_candles WHERE UPPER(COALESCE(candle_mode,''))='DAILY' AND trade_date = :d AND close > 0 "
              + "AND UPPER(REGEXP_REPLACE(COALESCE(symbol,''),'[^A-Za-z0-9]','','g')) IN (:n) ORDER BY updated_at DESC NULLS LAST LIMIT 1")
                .setParameter("d", day.toString()).setParameter("n", names).getResultList();
            if (now.isEmpty()) return null;
            Double prev = indexCloseBefore(names, day);
            return FnoSellRules.pctChange(num(now.get(0)), prev);
        } catch (Exception e) {
            log.debug("[FnoSell] Index change unavailable: {}", e.getMessage());
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private Double indexCloseBefore(List<String> names, LocalDate day) {
        List<Object[]> v = em.createNativeQuery(
            "SELECT trade_date, close FROM ("
          + " SELECT trade_date, close FROM broker_index_candles WHERE UPPER(COALESCE(candle_mode,''))='DAILY' AND trade_date < :d AND close > 0"
          + "   AND UPPER(REGEXP_REPLACE(COALESCE(symbol,''),'[^A-Za-z0-9]','','g')) IN (:n)"
          + " UNION ALL SELECT trade_date, close FROM index_data WHERE trade_date < :d AND close > 0"
          + "   AND (UPPER(REGEXP_REPLACE(COALESCE(symbol,''),'[^A-Za-z0-9]','','g')) IN (:n)"
          + "        OR UPPER(REGEXP_REPLACE(COALESCE(index_name,''),'[^A-Za-z0-9]','','g')) IN (:n))"
          + ") z ORDER BY trade_date DESC LIMIT 1")
            .setParameter("d", day.toString()).setParameter("n", names).getResultList();
        return v.isEmpty() ? null : num(v.get(0)[1]);
    }

    /** Daily % change of an index for each date, from stored closes. */
    @SuppressWarnings("unchecked")
    private Map<LocalDate, Double> indexDailyChanges(List<String> names, Collection<LocalDate> dates) {
        Map<LocalDate, Double> out = new HashMap<>();
        if (names == null || dates.isEmpty()) return out;
        TreeMap<LocalDate, Double> closes = new TreeMap<>();
        try {
            List<Object[]> v = em.createNativeQuery(
                "SELECT trade_date, close FROM broker_index_candles WHERE UPPER(COALESCE(candle_mode,''))='DAILY' AND close > 0"
              + " AND trade_date >= :f AND UPPER(REGEXP_REPLACE(COALESCE(symbol,''),'[^A-Za-z0-9]','','g')) IN (:n)"
              + " UNION ALL SELECT trade_date, close FROM index_data WHERE close > 0 AND trade_date >= :f"
              + " AND (UPPER(REGEXP_REPLACE(COALESCE(symbol,''),'[^A-Za-z0-9]','','g')) IN (:n)"
              + "      OR UPPER(REGEXP_REPLACE(COALESCE(index_name,''),'[^A-Za-z0-9]','','g')) IN (:n))")
                .setParameter("f", Collections.min(dates).minusDays(10).toString()).setParameter("n", names).getResultList();
            for (Object[] r : v) {
                try { closes.putIfAbsent(LocalDate.parse(String.valueOf(r[0]).substring(0, 10)), num(r[1])); } catch (Exception ignored) {}
            }
        } catch (Exception e) {
            log.debug("[FnoSell] Index history unavailable: {}", e.getMessage());
        }
        for (LocalDate d : dates) {
            Double c = closes.get(d);
            Map.Entry<LocalDate, Double> p = closes.lowerEntry(d);
            if (c != null && p != null) out.put(d, FnoSellRules.pctChange(c, p.getValue()));
        }
        return out;
    }

    /** Symbol -> event title for stock events today, plus market-wide high-impact events for all; null if unreadable. */
    @SuppressWarnings("unchecked")
    private Map<String, String> eventsOn(LocalDate day, List<String> syms, boolean marketWide) {
        try {
            List<Object[]> rows = em.createNativeQuery(
                "SELECT UPPER(TRIM(COALESCE(NULLIF(symbol,''), stock_symbol, ''))), event_title, COALESCE(impact_level,'') "
              + "FROM event_calendar WHERE event_date = :d AND COALESCE(status,'active') <> 'cancelled'")
                .setParameter("d", day.toString()).getResultList();
            Map<String, String> out = new HashMap<>();
            String wide = null;
            for (Object[] r : rows) {
                String s = String.valueOf(r[0]);
                if (!s.isBlank()) { if (syms.contains(s)) out.putIfAbsent(s, String.valueOf(r[1])); }
                else if (marketWide && "HIGH".equalsIgnoreCase(String.valueOf(r[2]))) wide = "Market event: " + r[1];
            }
            if (wide != null) for (String s : syms) out.putIfAbsent(s, wide);
            return out;
        } catch (Exception e) {
            log.debug("[FnoSell] Events unavailable: {}", e.getMessage());
            return null;
        }
    }

    /** Date -> symbols with an event ("*" = market-wide high impact); null if unreadable. */
    @SuppressWarnings("unchecked")
    private Map<LocalDate, Set<String>> eventsBetween(LocalDate from, LocalDate to, boolean marketWide) {
        try {
            List<Object[]> rows = em.createNativeQuery(
                "SELECT event_date, UPPER(TRIM(COALESCE(NULLIF(symbol,''), stock_symbol, ''))), COALESCE(impact_level,'') "
              + "FROM event_calendar WHERE event_date >= :f AND event_date <= :t AND COALESCE(status,'active') <> 'cancelled'")
                .setParameter("f", from.toString()).setParameter("t", to.toString()).getResultList();
            Map<LocalDate, Set<String>> out = new HashMap<>();
            for (Object[] r : rows) {
                LocalDate d;
                try { d = LocalDate.parse(String.valueOf(r[0]).substring(0, 10)); } catch (Exception e) { continue; }
                String s = String.valueOf(r[1]);
                if (!s.isBlank()) out.computeIfAbsent(d, k -> new HashSet<>()).add(s);
                else if (marketWide && "HIGH".equalsIgnoreCase(String.valueOf(r[2]))) out.computeIfAbsent(d, k -> new HashSet<>()).add("*");
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    /** This stock's ATM put IV at earlier signals, for the IV percentile. */
    @SuppressWarnings("unchecked")
    private List<Double> ivHistory(String sym, LocalDate day) {
        try {
            List<Object> v = em.createNativeQuery(
                "SELECT atm_iv FROM (SELECT signal_date, MAX(atm_iv) AS atm_iv FROM ("
              + " SELECT signal_date, atm_iv FROM fno_stoch_sell_signals WHERE symbol = :s AND atm_iv > 0 AND signal_date < :d"
              + " UNION ALL SELECT signal_date, atm_iv FROM fno_volume_sell_signals WHERE symbol = :s AND atm_iv > 0 AND signal_date < :d"
              + ") a GROUP BY signal_date) z ORDER BY signal_date DESC LIMIT 250").setParameter("s", sym).setParameter("d", Date.valueOf(day)).getResultList();
            List<Double> out = new ArrayList<>();
            for (Object o : v) out.add(num(o));
            return out;
        } catch (Exception e) {
            return List.of();
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, String> sectors() {
        Map<String, String> out = new HashMap<>();
        try {
            List<Object[]> rows = em.createNativeQuery(
                "SELECT UPPER(TRIM(symbol)), NULLIF(TRIM(COALESCE(industry,'')),'') FROM stock_index_membership "
              + "WHERE index_key = 'NIFTY_500' AND COALESCE(is_active,1) = 1").getResultList();
            for (Object[] r : rows) if (r[0] != null && r[1] != null) out.put(String.valueOf(r[0]), String.valueOf(r[1]));
        } catch (Exception ignored) {}
        return out;
    }

    private LocalDate previousTradingDay(LocalDate day) {
        LocalDate d = day.minusDays(1);
        for (int i = 0; i < 15; i++, d = d.minusDays(1)) if (calendar.isTradingDay(d)) return d;
        return null;
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private String write(Object o) {
        try { return o == null ? null : json.writeValueAsString(o); } catch (Exception e) { return null; }
    }

    private List<Map<String, Object>> read(Object o) {
        if (o == null) return null;
        try { return json.readValue(String.valueOf(o), new TypeReference<List<Map<String, Object>>>() {}); }
        catch (Exception e) { return null; }
    }

    private static String str(Object o) { return o == null ? null : String.valueOf(o); }

    private static double num(Object o) {
        if (o instanceof Number n) return n.doubleValue();
        try { return o == null ? 0 : Double.parseDouble(String.valueOf(o)); } catch (Exception e) { return 0; }
    }
}
