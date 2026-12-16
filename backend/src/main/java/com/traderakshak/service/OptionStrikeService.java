package com.traderakshak.service;

import com.traderakshak.broker.BrokerAccounts;
import com.traderakshak.broker.BrokerAdapter;
import com.traderakshak.broker.BrokerModels;
import com.traderakshak.broker.BrokerModels.BrokerAccount;
import com.traderakshak.broker.BrokerModels.BrokerException;
import com.traderakshak.broker.BrokerModels.ContractBar;
import com.traderakshak.broker.BrokerRole;
import com.traderakshak.broker.HistoricalDataProvider;
import com.traderakshak.broker.MarketDataProvider;
import com.traderakshak.service.OptionStrikeRules.Contract;
import com.traderakshak.service.OptionStrikeRules.Day;
import com.traderakshak.service.OptionStrikeRules.Filter;
import com.traderakshak.service.OptionStrikeRules.Live;
import com.traderakshak.service.OptionStrikeRules.Market;
import com.traderakshak.service.OptionStrikeRules.Period;
import com.traderakshak.util.DateUtil;
import jakarta.annotation.PreDestroy;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Future &amp; Option > Option Strike Price: where positions are being built in one stock's options.
 *
 * <p><b>Nothing is stored</b> (owner, 2026-12-14). A search asks the connected broker: its option chain
 * for the strikes listed, then the daily price, volume and OI of each one. The answers stay in memory,
 * so other dates, filters, tabs and downloads of the same stock and expiry cost the broker nothing
 * more. They go when the application stops, or after {@link #KEEP} newer searches.
 *
 * <p>One request covers a contract's whole life, so a date range is only a view of it. A search that
 * stopped half-way is continued: contracts already read that day are not asked for again.
 *
 * <p>Past days come from past daily data only. The running option chain supplies the strike list and,
 * on a trading day, that same day's own row, marked as live.
 */
@Slf4j
@Service
public class OptionStrikeService {

    static final int KEEP = 8;
    /** Stock options are listed for three monthly expiries, so none is older than this at its expiry. */
    static final int LIFE_DAYS = 110;
    static final int GIVE_UP_AFTER_FAILURES = 3;
    static final long CHAIN_MS = 2 * 60_000L;
    static final long EXPIRIES_MS = 30 * 60_000L;
    static final LocalTime OPEN = LocalTime.of(9, 15);
    /** A chain read after this holds the day's final figures. */
    static final LocalTime SETTLED = LocalTime.of(15, 45);
    static final DateTimeFormatter DMY = DateTimeFormatter.ofPattern("dd-MM-yyyy");
    private static final DateTimeFormatter NSE_DAY = DateTimeFormatter.ofPattern("dd-MMM-yyyy", Locale.ENGLISH);
    static final Comparator<Contract> BY_STRIKE = Comparator.comparingDouble(Contract::strike).thenComparing(Contract::type);

    /** A request the caller can correct, in words for the screen. */
    public static class Refused extends RuntimeException {
        Refused(String message) { super(message); }
    }

    @PersistenceContext
    private EntityManager em;

    private final FnoVolumeSellService fno;
    private final JournalMarketService instruments;
    private final BrokerAccounts accounts;
    private final MarketCalendarService calendar;
    private final AppConfigService settings;

    private record Expiries(long at, List<LocalDate> list, boolean fromBroker) {}
    private final Map<String, Expiries> expiries = new ConcurrentHashMap<>();
    private final Map<String, Search> searches = new LinkedHashMap<>(16, 0.75f, true);

    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "option-strikes");
        t.setDaemon(true);
        return t;
    });

    public OptionStrikeService(FnoVolumeSellService fno, JournalMarketService instruments, BrokerAccounts accounts,
                               MarketCalendarService calendar, AppConfigService settings) {
        this.fno = fno;
        this.instruments = instruments;
        this.accounts = accounts;
        this.calendar = calendar;
        this.settings = settings;
    }

    @PreDestroy
    void stop() { executor.shutdownNow(); }

    /** The clock; replaced in the tests. */
    LocalDateTime now() { return LocalDateTime.now(DateUtil.IST); }

    // ── What can be searched ─────────────────────────────────────────────────

    List<String> universe() { return fno.fnoUniverse(now().toLocalDate()); }

    private volatile Map<String, String> names = Map.of();
    private volatile long namesAt;

    /** Company names of the F&O stocks; they hardly change, so read again every ten minutes at most. */
    @SuppressWarnings("unchecked")
    Map<String, String> names() {
        if (System.currentTimeMillis() - namesAt < 600_000) return names;
        List<String> symbols = universe();
        Map<String, String> m = new HashMap<>();
        if (!symbols.isEmpty() && em != null) {
            List<Object[]> rows = em.createNativeQuery("SELECT UPPER(TRIM(symbol)), MAX(NULLIF(TRIM(company_name),'')) "
                + "FROM stock_master WHERE UPPER(TRIM(symbol)) IN (:s) GROUP BY 1").setParameter("s", symbols).getResultList();
            for (Object[] r : rows) if (r[1] != null) m.put(String.valueOf(r[0]), String.valueOf(r[1]));
        }
        names = m;
        namesAt = System.currentTimeMillis();
        return m;
    }

    public Map<String, Object> stocks() {
        LocalDate today = now().toLocalDate();
        List<String> symbols = universe();
        Map<String, String> names = names();
        Map<String, Object> list = fno.contractListStatus(today), out = new LinkedHashMap<>();
        out.put("stocks", symbols.stream().map(s -> Map.of("symbol", s, "name", names.getOrDefault(s, s))).toList());
        out.put("message", Boolean.TRUE.equals(list.get("stale")) ? list.get("message") : null);
        return out;
    }

    /** The expiries listed now, from the broker; from the last instrument download when it cannot answer. */
    @SuppressWarnings("unchecked")
    public Map<String, Object> expiries(String symbol) {
        String s = stock(symbol);
        Expiries e = expiries.get(s);
        if (e == null || System.currentTimeMillis() - e.at() > (e.fromBroker() ? EXPIRIES_MS : 60_000)) {
            LocalDate today = now().toLocalDate();
            List<LocalDate> list;
            boolean fromBroker = true;
            try {
                list = call(BrokerRole.MARKET_DATA, MarketDataProvider.class, "option-strikes-expiries", (p, a) -> p.optionExpiries(a, s));
            } catch (Exception x) {
                log.info("[OptionStrikes] Expiries of {} not available from the broker: {}", s, x.getMessage());
                fromBroker = false;
                list = ((List<String>) instruments.fnoMeta(s).getOrDefault("optionExpiries", List.of())).stream().map(LocalDate::parse).toList();
            }
            e = new Expiries(System.currentTimeMillis(), list.stream().filter(d -> !d.isBefore(today)).sorted().toList(), fromBroker);
            expiries.put(s, e);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("symbol", s);
        out.put("expiries", e.list().stream().map(LocalDate::toString).toList());
        out.put("message", e.list().isEmpty()
                ? "No option expiry is listed for " + s + ". Check on the Broker page that the broker login is active, then try again."
            : e.fromBroker() ? null
                : "The broker did not answer, so these expiries are from the last stock-list download and may be incomplete.");
        return out;
    }

    private String stock(String symbol) {
        String s = symbol == null ? "" : symbol.trim().toUpperCase(Locale.ROOT);
        if (s.isEmpty()) throw new Refused("Choose a stock first.");
        if (!fno.fnoUniverse(now().toLocalDate()).contains(s)) throw new Refused(s + " is not in NSE's futures and options list.");
        return s;
    }

    // ── One search ───────────────────────────────────────────────────────────

    /** Everything read for one stock and expiry. Written by the search thread while {@link #running}, read by requests after. */
    static final class Search {
        final String symbol;
        final LocalDate expiry;
        volatile boolean running;
        volatile int total, done;
        /** Which contracts this run was asked for: calls, puts or both, one strike or all. */
        Filter asked;
        String message;
        LocalDate readOn;
        BrokerModels.OptionChain chain;
        LocalDateTime chainTime;
        String broker;
        /** Every listed contract, with the id the broker {@link #listedBy} gave it. */
        final Map<Contract, String> listed = new TreeMap<>(BY_STRIKE);
        String listedBy;
        final Map<Contract, List<ContractBar>> bars = new TreeMap<>(BY_STRIKE);
        final Map<Contract, String> failed = new TreeMap<>(BY_STRIKE);
        Map<LocalDate, Double> spot = Map.of(), future = Map.of();
        LocalDate notPublished;

        Search(String symbol, LocalDate expiry) { this.symbol = symbol; this.expiry = expiry; }
    }

    /**
     * Starts a search, or reports on it.
     *
     * @param start false to ask only how the search is getting on, which never sends the broker anything
     */
    public Map<String, Object> search(String symbol, LocalDate expiry, LocalDate from, LocalDate to, String type, Double strike, boolean start) {
        check(expiry, from, to);
        String s = stock(symbol), key = s + "|" + expiry;
        Filter ask = Filter.of(type, strike);
        Search x;
        synchronized (searches) {
            x = searches.get(key);
            if (x == null) {
                if (!start) throw new Refused("This search is no longer open. Press Search again.");
                searches.put(key, x = new Search(s, expiry));
                if (searches.size() > KEEP)
                    searches.entrySet().stream().filter(e -> !e.getValue().running && !e.getKey().equals(key)).findFirst()
                        .map(Map.Entry::getKey).ifPresent(searches::remove);
            }
            if (start && !x.running && needed(x, ask)) {
                x.total = x.done = 0;
                x.asked = ask;
                x.running = true;
                final Search run = x;
                executor.submit(() -> {
                    run.message = null;
                    try {
                        read(run);
                    } catch (Exception e) {
                        log.info("[OptionStrikes] {} {}: {}", run.symbol, run.expiry, e.getMessage());
                        run.message = words(e);
                    } finally {
                        run.running = false;
                    }
                });
            }
        }
        if (x.running) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", "RUNNING");
            out.put("done", x.done);
            out.put("total", x.total);
            return out;
        }
        return view(x, from, to, ask);
    }

    static void check(LocalDate expiry, LocalDate from, LocalDate to) {
        if (expiry == null) throw new Refused("Choose an expiry first.");
        if (from == null || to == null) throw new Refused("Choose both activity dates.");
        if (to.isBefore(from)) throw new Refused("The end date is before the start date.");
    }

    private boolean needed(Search x, Filter ask) {
        LocalDateTime now = now();
        return !now.toLocalDate().equals(x.readOn) || chainIsOld(x, now)
            || x.listed.keySet().stream().anyMatch(c -> ask.allows(c) && !x.bars.containsKey(c));
    }

    private boolean chainIsOld(Search x, LocalDateTime now) {
        if (x.chain == null || !x.chainTime.toLocalDate().equals(now.toLocalDate())) return true;
        return marketDay(now) && x.chainTime.toLocalTime().isBefore(SETTLED) && ChronoUnit.MILLIS.between(x.chainTime, now) > CHAIN_MS;
    }

    /** Before 09:15, and on a holiday, the chain still shows the session before. */
    boolean marketDay(LocalDateTime t) {
        return calendar.isTradingDay(t.toLocalDate()) && !t.toLocalTime().isBefore(OPEN);
    }

    void read(Search x) throws BrokerException {
        LocalDateTime now = now();
        LocalDate today = now.toLocalDate(), from = x.expiry.minusDays(LIFE_DAYS), to = today.isBefore(x.expiry) ? today : x.expiry;
        if (x.expiry.isBefore(today)) throw new Refused("The " + DMY.format(x.expiry)
            + " contracts have expired, and the broker supplies only contracts that are still listed.");
        boolean newDay = !today.equals(x.readOn);
        if (newDay) x.bars.clear();
        x.failed.clear();
        if (chainIsOld(x, now)) readChain(x, now);
        x.readOn = today;

        List<Contract> todo = new ArrayList<>(x.listed.keySet().stream().filter(c -> x.asked.allows(c) && !x.bars.containsKey(c)).toList());
        if (x.listed.keySet().stream().noneMatch(x.asked::allows))
            throw new Refused("No " + x.symbol + " option matching this choice is listed for " + DMY.format(x.expiry) + ".");
        // Most open interest first: if the broker stops answering, the contracts that matter are already read.
        Map<Contract, Double> size = new HashMap<>();
        if (x.chain != null) for (BrokerModels.OptionLeg l : x.chain.legs())
            size.put(new Contract(l.optionType(), l.strike()), l.openInterest() == null ? 0 : l.openInterest());
        todo.sort(Comparator.comparingDouble((Contract c) -> size.getOrDefault(c, 0.0)).reversed().thenComparing(BY_STRIKE));
        x.total = todo.size() + 2;

        if (newDay || x.spot.isEmpty()) x.spot = spot(x.symbol, from, to);
        x.done = 1;
        if (newDay || x.future.isEmpty()) x.future = future(x, from, to);
        x.done = 2;
        int failures = 0;
        for (Contract c : todo) {
            if (Thread.currentThread().isInterrupted()) return;
            try {
                BrokerModels.ContractRef ref = new BrokerModels.ContractRef(x.symbol, x.expiry, c.type(), c.strike());
                x.bars.put(c, call(BrokerRole.BACKFILL, HistoricalDataProvider.class, "option-strikes-history",
                    (p, a) -> p.contractDailyHistory(a, ref, p.key().equals(x.listedBy) ? x.listed.get(c) : null, from, to)));
                failures = 0;
            } catch (Exception e) {
                x.failed.put(c, words(e));
                if (++failures >= GIVE_UP_AFTER_FAILURES) {
                    x.message = "The broker stopped answering: " + words(e) + " Press Search to continue with the missing contracts.";
                    todo.stream().filter(m -> !x.bars.containsKey(m)).forEach(m -> x.failed.putIfAbsent(m, "not asked"));
                    return;
                }
            }
            x.done++;
        }
        if (!x.failed.isEmpty())
            x.message = "The broker did not answer for " + x.failed.size() + " contract(s). Press Search to ask for those again.";
    }

    private void readChain(Search x, LocalDateTime now) throws BrokerException {
        try {
            String[] by = new String[2];
            BrokerModels.OptionChain chain = call(BrokerRole.MARKET_DATA, MarketDataProvider.class, "option-strikes-chain", (p, a) -> {
                BrokerModels.OptionChain c = p.optionChain(a, x.symbol, x.expiry);
                by[0] = p.key();
                by[1] = p.displayName();
                return c;
            });
            if (!by[0].equals(x.listedBy)) x.listed.clear();          // ids of another broker
            for (BrokerModels.OptionLeg l : chain.legs()) if (l.strike() > 0) x.listed.put(new Contract(l.optionType(), l.strike()), l.securityId());
            x.chain = chain;
            x.chainTime = now;
            x.listedBy = by[0];
            x.broker = by[1];
        } catch (Exception e) {
            x.chain = null;
            x.chainTime = null;
            // The strikes of the last instrument download still have their history; only today's row needs the chain.
            if (x.listed.isEmpty()) for (Double k : instruments.strikes(x.symbol, x.expiry.toString()))
                for (String t : List.of("CE", "PE")) x.listed.put(new Contract(t, k), null);
            if (x.listed.isEmpty()) throw new BrokerException("OPTION-CHAIN", words(e), e);
            log.info("[OptionStrikes] {} {}: strikes from the instrument list, no chain: {}", x.symbol, x.expiry, e.getMessage());
        }
    }

    /** The share's daily closes from the broker; the application's own stored ones when it cannot answer. */
    Map<LocalDate, Double> spot(String symbol, LocalDate from, LocalDate to) {
        Map<LocalDate, Double> out = new TreeMap<>();
        try {
            for (BrokerModels.Candle c : call(BrokerRole.BACKFILL, HistoricalDataProvider.class, "option-strikes-underlying",
                    (p, a) -> p.candles(a, new BrokerModels.CandleRequest(symbol, BrokerModels.Interval.DAY_1, from, to, null, "NSE_EQ"))))
                if (c.close() > 0) out.put(LocalDate.parse(c.time().substring(0, 10)), c.close());
        } catch (Exception e) {
            log.info("[OptionStrikes] Daily closes of {} from the application's own candles: {}", symbol, e.getMessage());
        }
        if (out.isEmpty()) out.putAll(instruments.closes(List.of(symbol), from, to).getOrDefault(symbol, Map.of()));
        return out;
    }

    /** Closes of the future with the same expiry; empty when it cannot be read, and the formula then uses the share price. */
    Map<LocalDate, Double> future(Search x, LocalDate from, LocalDate to) {
        Map<LocalDate, Double> out = new TreeMap<>();
        try {
            for (ContractBar b : call(BrokerRole.BACKFILL, HistoricalDataProvider.class, "option-strikes-future",
                    (p, a) -> p.contractDailyHistory(a, new BrokerModels.ContractRef(x.symbol, x.expiry, "FUT", null), null, from, to)))
                if (b.volume() > 0 && b.close() > 0) out.put(b.date(), b.close());
        } catch (Exception e) {
            log.info("[OptionStrikes] No {} future for {}: {}", x.expiry, x.symbol, e.getMessage());
        }
        return out;
    }

    interface Ask<T, R> { R of(T provider, BrokerAccount account) throws Exception; }

    <T extends BrokerAdapter, R> R call(BrokerRole role, Class<T> type, String what, Ask<T, R> ask) throws BrokerException {
        return accounts.registry().call(BrokerAccounts.SYSTEM_USER_ID, role, type, what, p -> {
            BrokerAccount a = accounts.active(BrokerAccounts.SYSTEM_USER_ID, p.key());
            if (a == null) throw new BrokerException("LOGIN",
                "The " + p.displayName() + " login is missing or has expired. Sign in again on the Broker page.");
            return ask.of(p, a);
        });
    }

    static String words(Exception e) {
        String m = e.getMessage() == null ? "no answer" : e.getMessage().replaceAll("\\s+", " ").trim();
        if (m.length() > 220) m = m.substring(0, 220) + "...";
        return m.endsWith(".") ? m : m + ".";
    }

    // ── The answer ───────────────────────────────────────────────────────────

    record Built(List<LocalDate> sessions, Map<LocalDate, Market> market, List<Day> days, List<Period> periods,
                 List<Contract> neverTraded, LocalDate live, LocalDate notPublished, double rate) {}

    double ratePct() { return settings.getDouble("fno.option.interest_rate_pct", 5.25); }

    private Built build(Search x, LocalDate from, LocalDate to, Filter f) {
        double rate = ratePct() / 100;
        LocalDate live = x.chain != null && marketDay(x.chainTime) ? x.chainTime.toLocalDate() : null;
        TreeSet<LocalDate> sessions = new TreeSet<>(x.spot.keySet());
        x.bars.values().forEach(l -> l.forEach(b -> sessions.add(b.date())));
        // The broker adds a session to its daily data some hours after it ends.
        LocalDate newest = x.readOn == null ? null : FnoStochSellRules.previousTradingDay(x.readOn, calendar::isTradingDay);
        boolean gap = newest != null && !sessions.contains(newest);
        if (live != null) sessions.add(live);

        Map<LocalDate, Market> market = new TreeMap<>();
        Double basis = null;
        for (LocalDate d : sessions) {
            Double s = x.spot.get(d), fut = x.future.get(d);
            if (d.equals(live)) {
                Double ltp = x.chain.underlyingLtp();
                LocalDateTime close = d.atTime(OptionStrikeRules.CLOSE);
                // The chain has no future in it: the forward keeps the last close's distance from the share.
                if (ltp != null && ltp > 0)
                    market.put(d, new Market(ltp, basis == null ? null : ltp * basis, x.chainTime.isAfter(close) ? close : x.chainTime));
            } else if (s != null) {
                market.put(d, new Market(s, fut, d.atTime(OptionStrikeRules.CLOSE)));
                if (fut != null) basis = fut / s;
            }
        }
        Map<Contract, BrokerModels.OptionLeg> legs = new HashMap<>();
        if (live != null) for (BrokerModels.OptionLeg l : x.chain.legs()) legs.put(new Contract(l.optionType(), l.strike()), l);

        List<Day> days = new ArrayList<>();
        List<Period> periods = new ArrayList<>();
        List<Contract> never = new ArrayList<>();
        x.bars.forEach((c, history) -> {
            if (!f.allows(c)) return;
            List<ContractBar> bars = new ArrayList<>(history);
            BrokerModels.OptionLeg leg = legs.get(c);
            if (leg != null) {
                bars.removeIf(b -> b.date().equals(live));
                bars.add(new ContractBar(live, 0, 0, 0, leg.ltp() == null ? 0 : leg.ltp(), leg.volume() == null ? 0 : leg.volume(), leg.openInterest()));
            }
            List<Day> all = OptionStrikeRules.days(c, bars, sessions, market, x.expiry, rate,
                leg == null ? null : new Live(live, leg.previousOi(), gap));
            if (all.isEmpty()) never.add(c);
            List<Day> chosen = all.stream().filter(d -> !d.date().isBefore(from) && !d.date().isAfter(to)).toList();
            days.addAll(chosen);
            Period p = OptionStrikeRules.period(chosen);
            if (p != null) periods.add(p);
        });
        return new Built(sessions.stream().filter(d -> !d.isBefore(from) && !d.isAfter(to)).toList(), market, days, periods, never,
            live, gap ? newest : null, rate);
    }

    private Map<String, Object> view(Search x, LocalDate from, LocalDate to, Filter f) {
        Built b = build(x, from, to, f);
        Map<String, Object> out = new LinkedHashMap<>();
        List<String> missing = x.failed.keySet().stream().filter(f::allows).map(OptionStrikeService::name).toList();
        out.put("status", b.days().isEmpty() && x.message != null ? "FAILED" : missing.isEmpty() ? "DONE" : "PARTLY");
        out.put("message", x.message != null ? x.message : b.days().isEmpty() ? nothing(x, from, to) : null);
        out.put("symbol", x.symbol);
        out.put("expiry", x.expiry.toString());
        out.put("broker", x.broker);
        out.put("lot_size", lot(x));
        out.put("live_date", b.live() == null ? null : b.live().toString());
        out.put("live_at", b.live() == null ? null : x.chainTime.withNano(0).toString());
        out.put("not_published", b.notPublished() == null || x.bars.isEmpty() ? null : b.notPublished().toString());
        out.put("interest_rate_pct", round(b.rate() * 100, 2));
        out.put("missing", missing);
        out.put("never_traded", b.neverTraded().stream().map(OptionStrikeService::name).toList());
        out.put("sessions", b.sessions().stream().map(d -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("date", d.toString());
            m.put("underlying", b.market().containsKey(d) ? b.market().get(d).spot() : null);
            return m;
        }).toList());
        out.put("rows", b.days().stream().map(d -> row(x, d)).toList());
        Integer lot = lot(x);
        String company = names().getOrDefault(x.symbol, x.symbol);
        out.put("first_trades", firsts(x, f).stream().filter(t -> !t.day().date().isBefore(from) && !t.day().date().isAfter(to))
            .map(t -> row(x.symbol, company, x.expiry, lot, t)).toList());
        out.put("contracts", b.periods().stream().map(p -> row(x, p)).toList());
        return out;
    }

    /**
     * A contract's first trade ever, and where it stands now.
     *
     * @param open the day's first price, which is the first price the contract ever had; null while the day is live
     */
    record First(Day day, Double open, Double high, Double low, Double oiNow, Double priceNow) {
        First with(Double oi, Double price) { return new First(day, open, high, low, oi, price == null ? priceNow : price); }
    }

    /** The first trade of every contract read, whatever its date. */
    List<First> firsts(Search x, Filter f) {
        Built b = build(x, LocalDate.MIN, LocalDate.MAX, f);
        x.notPublished = b.notPublished();
        Map<Contract, List<Day>> byContract = new LinkedHashMap<>();
        for (Day d : b.days()) byContract.computeIfAbsent(d.contract(), c -> new ArrayList<>()).add(d);
        List<First> out = new ArrayList<>();
        byContract.forEach((c, days) -> {
            Day first = days.get(0), last = days.get(days.size() - 1);
            if (first.buildUp() != OptionStrikeRules.BuildUp.FIRST_TRADE) return;
            ContractBar bar = first.live() ? null : x.bars.get(c).stream().filter(k -> k.date().equals(first.date())).findFirst().orElse(null);
            out.add(new First(first, price(bar == null ? 0 : bar.open()), price(bar == null ? 0 : bar.high()), price(bar == null ? 0 : bar.low()),
                last.oi(), last.price() != null ? last.price() : last.prevPrice()));
        });
        return out;
    }

    private static Double price(double v) { return v > 0 ? v : null; }

    static Map<String, Object> row(String symbol, String company, LocalDate expiry, Integer lot, First f) {
        Day d = f.day();
        OptionMath.Greeks g = d.greeks();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("symbol", symbol);
        m.put("company", company);
        m.put("strike", d.contract().strike());
        m.put("type", d.contract().type());
        m.put("expiry", expiry.toString());
        m.put("contract", contractName(symbol, expiry, d.contract()));
        m.put("date", d.date().toString());
        m.put("live", d.live());
        m.put("days_to_expiry", ChronoUnit.DAYS.between(d.date(), expiry));
        m.put("open", f.open());
        m.put("high", f.high());
        m.put("low", f.low());
        m.put("price", d.price());
        m.put("volume", d.volume());
        m.put("oi", d.oi());
        m.put("lot_size", lot);
        m.put("lots", lot == null || d.oi() == null ? null : round(d.oi() / lot, 2));
        m.put("turnover", round(d.turnover(), 0));
        m.put("underlying", round(d.underlying(), 2));
        m.put("distance_pct", d.underlying() == null ? null : round((d.contract().strike() - d.underlying()) / d.underlying() * 100, 2));
        m.put("iv", g == null ? null : round(g.iv(), 2));
        m.put("delta", g == null ? null : round(g.delta(), 3));
        m.put("gamma", g == null ? null : round(g.gamma(), 5));
        m.put("theta", g == null ? null : round(g.theta(), 2));
        m.put("vega", g == null ? null : round(g.vega(), 2));
        m.put("oi_now", f.oiNow());
        m.put("price_now", f.priceNow());
        m.put("since_pct", f.priceNow() == null || d.price() == null ? null : round((f.priceNow() - d.price()) / d.price() * 100, 2));
        return m;
    }

    private static String nothing(Search x, LocalDate from, LocalDate to) {
        LocalDate first = x.bars.values().stream().flatMap(List::stream).filter(b -> b.volume() > 0).map(ContractBar::date)
            .min(Comparator.naturalOrder()).orElse(null);
        if (first == null) return "None of these contracts has traded yet.";
        return to.isBefore(first) ? "These contracts first traded on " + DMY.format(first) + ", after the dates you chose."
            : "The broker has no trading day of these contracts between " + DMY.format(from) + " and " + DMY.format(to) + ".";
    }

    private Integer lot(Search x) {
        Map<String, Object> m = instruments.fnoMeta(x.symbol);
        Object own = m.get("lotSizeByExpiry") instanceof Map<?, ?> l ? l.get(x.expiry.toString()) : null;
        return own instanceof Integer i ? i : m.get("lotSize") instanceof Integer i ? i : null;
    }

    static String name(Contract c) {
        return (c.strike() == Math.rint(c.strike()) ? String.valueOf((long) c.strike()) : String.valueOf(c.strike())) + " " + c.type();
    }

    static String contractName(String symbol, LocalDate expiry, Contract c) {
        return symbol + " " + NSE_DAY.format(expiry).toUpperCase(Locale.ROOT) + " " + name(c);
    }

    static Double round(Double v, int places) {
        if (v == null || v.isNaN() || v.isInfinite()) return null;
        double p = Math.pow(10, places);
        return Math.round(v * p) / p;
    }

    private static Map<String, Object> row(Search x, Day d) {
        Map<String, Object> m = new LinkedHashMap<>();
        OptionMath.Greeks g = d.greeks();
        m.put("date", d.date().toString());
        m.put("live", d.live());
        m.put("contract", contractName(x.symbol, x.expiry, d.contract()));
        m.put("type", d.contract().type());
        m.put("strike", d.contract().strike());
        m.put("underlying", round(d.underlying(), 2));
        m.put("days_to_expiry", ChronoUnit.DAYS.between(d.date(), x.expiry));
        m.put("prev_oi", d.prevOi());
        m.put("oi", d.oi());
        m.put("oi_change", d.oiChange());
        m.put("oi_change_pct", round(d.oiChangePct(), 2));
        m.put("prev_price", d.prevPrice());
        m.put("price", d.price());
        m.put("price_change_pct", round(d.pricePct(), 2));
        m.put("volume", d.volume());
        m.put("avg_volume", round(d.avgVolume(), 0));
        m.put("avg_sessions", d.avgSessions());
        m.put("turnover", round(d.turnover(), 0));
        m.put("iv", g == null ? null : round(g.iv(), 2));
        m.put("delta", g == null ? null : round(g.delta(), 3));
        m.put("gamma", g == null ? null : round(g.gamma(), 5));
        m.put("theta", g == null ? null : round(g.theta(), 2));
        m.put("vega", g == null ? null : round(g.vega(), 2));
        m.put("buildup", d.buildUp().name());
        m.put("buildup_label", d.buildUp().label);
        return m;
    }

    private static Map<String, Object> row(Search x, Period p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("contract", contractName(x.symbol, x.expiry, p.contract()));
        m.put("type", p.contract().type());
        m.put("strike", p.contract().strike());
        m.put("start_oi", p.startOi());
        m.put("end_oi", p.endOi());
        m.put("oi_change", p.oiChange());
        m.put("oi_change_pct", round(p.oiChangePct(), 2));
        m.put("start_price", p.startPrice());
        m.put("end_price", p.endPrice());
        m.put("price_change_pct", round(p.pricePct(), 2));
        m.put("volume", p.volume());
        m.put("turnover", round(p.turnover(), 0));
        m.put("peak_oi", p.peakOi());
        m.put("peak_date", p.peakDate() == null ? null : p.peakDate().toString());
        m.put("rising_days", p.risingDays());
        m.put("falling_days", p.fallingDays());
        m.put("buildup", p.buildUp().name());
        m.put("buildup_label", p.buildUp().label);
        return m;
    }

    // ── Downloads ────────────────────────────────────────────────────────────

    /** The first trades of searches already made, one for each expiry, as one file. */
    public OptionStrikeFile exportFirstTrades(String symbol, List<LocalDate> expiries, LocalDate from, LocalDate to, String type, Double strike) {
        if (expiries == null || expiries.isEmpty()) throw new Refused("Choose an expiry first.");
        check(expiries.get(0), from, to);
        String s = stock(symbol), company = names().getOrDefault(s, s);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (LocalDate expiry : new TreeSet<>(expiries)) {
            Search x;
            synchronized (searches) { x = searches.get(s + "|" + expiry); }
            if (x == null || x.running) throw new Refused("Search first, then download the result.");
            Integer lot = lot(x);
            for (First f : firsts(x, Filter.of(type, strike)))
                if (!f.day().date().isBefore(from) && !f.day().date().isAfter(to)) rows.add(row(s, company, expiry, lot, f));
        }
        return OptionStrikeFile.firstTrades(s, rows);
    }

    /** The rows of searches already made, one for each expiry, filtered as on the screen, as one file. */
    public OptionStrikeFile export(String symbol, List<LocalDate> expiries, LocalDate from, LocalDate to, String type, Double strike, Double minOiChange,
                                   Double minVolume, Double minOi, Double minTurnover, String buildUp) {
        if (expiries == null || expiries.isEmpty()) throw new Refused("Choose an expiry first.");
        check(expiries.get(0), from, to);
        Filter f = new Filter(type, strike, minOiChange, minVolume, minOi, minTurnover, buildUp);
        String s = stock(symbol);
        List<OptionStrikeFile.Line> lines = new ArrayList<>();
        for (LocalDate expiry : new TreeSet<>(expiries)) {
            Search x;
            synchronized (searches) { x = searches.get(s + "|" + expiry); }
            if (x == null || x.running) throw new Refused("Search first, then download the result.");
            build(x, from, to, f).days().stream().filter(f::allows).forEach(d -> lines.add(new OptionStrikeFile.Line(expiry, d)));
        }
        if (lines.isEmpty()) throw new Refused("Nothing matches these filters, so there is nothing to download.");
        lines.sort(Comparator.comparing((OptionStrikeFile.Line l) -> l.day().date()).thenComparing(OptionStrikeFile.Line::expiry)
            .thenComparing(l -> l.day().contract(), BY_STRIKE));
        return new OptionStrikeFile(s, lines);
    }
}
