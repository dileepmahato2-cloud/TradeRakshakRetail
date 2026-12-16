package com.traderakshak.service;

import com.traderakshak.broker.BrokerModels.ContractBar;
import com.traderakshak.broker.BrokerModels.ListedOption;
import com.traderakshak.broker.BrokerRole;
import com.traderakshak.broker.HistoricalDataProvider;
import com.traderakshak.broker.MarketDataProvider;
import com.traderakshak.broker.BrokerModels;
import com.traderakshak.service.OptionStrikeRules.Contract;
import com.traderakshak.service.OptionStrikeRules.Filter;
import com.traderakshak.service.OptionStrikeService.First;
import com.traderakshak.service.OptionStrikeService.Refused;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Option Strike Price over every F&amp;O stock: the contracts of one expiry that traded for the first
 * time ever on the chosen dates.
 *
 * <p>Thousands of listed strikes have never traded. The broker's quotes, a thousand contracts to a
 * request, say which ones hold open interest or traded today; only those have their history read,
 * one request each, so a far expiry takes some ten minutes and the nearest one much longer. Stocks
 * show as they are finished, it can be stopped, and continuing asks only for what is missing.
 *
 * <p>Nothing is stored: like the single-stock search, the answer lives in memory for the day.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OptionFirstTradeService {

    static final int KEEP = 4;

    private final OptionStrikeService options;

    private record Key(String symbol, Contract contract) {}

    private static final class Scan {
        final LocalDate expiry;
        volatile boolean running, stop;
        volatile int total, done, stocks, stocksDone;
        volatile long started;
        volatile String message, reading;
        volatile LocalDate readOn;
        volatile LocalDateTime quotesAt;
        volatile String broker, brokerKey;
        volatile LocalDate notPublished;
        volatile int undated, listed;
        volatile Map<Key, ListedOption> quotes = Map.of();
        final Map<Key, First> firsts = new ConcurrentHashMap<>();
        final Map<Key, String> failed = new ConcurrentHashMap<>();

        Scan(LocalDate expiry) { this.expiry = expiry; }
    }

    private final Map<LocalDate, Scan> scans = new ConcurrentSkipListMap<>();

    /** One at a time: they share the broker's one allowance of requests. */
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "option-first-trades");
        t.setDaemon(true);
        return t;
    });

    @PreDestroy
    void shutdown() { scans.values().forEach(s -> s.stop = true); executor.shutdownNow(); }

    /** The expiries every stock has, so those of the first stock of the list that the broker answers for. */
    public Map<String, Object> expiries() {
        List<String> all = options.universe();
        if (all.isEmpty()) throw new Refused("The list of F&O stocks is empty. Fetch the stock list on the Data page first.");
        return options.expiries(all.contains("RELIANCE") ? "RELIANCE" : all.get(0));
    }

    /**
     * @param action "start" begins or continues, "stop" ends it after the request in hand, anything else only reports
     * @param have   how many rows the screen already has; the same number back means none are sent again
     */
    public Map<String, Object> find(LocalDate expiry, LocalDate from, LocalDate to, String type, String action, Integer have) {
        OptionStrikeService.check(expiry, from, to);
        Scan s;
        synchronized (scans) {
            s = scans.get(expiry);
            if (s == null) {
                if (!"start".equals(action)) throw new Refused("This search is no longer open. Press Search again.");
                Scan other = scans.values().stream().filter(x -> x.running).findFirst().orElse(null);
                if (other != null) throw busy(other);
                scans.put(expiry, s = new Scan(expiry));
                if (scans.size() > KEEP) scans.entrySet().stream().filter(e -> !e.getKey().equals(expiry)).findFirst().map(Map.Entry::getKey).ifPresent(scans::remove);
            }
            if ("stop".equals(action)) s.stop = true;
            if ("start".equals(action) && !s.running) {
                Scan other = scans.values().stream().filter(x -> x.running).findFirst().orElse(null);
                if (other != null) throw busy(other);
                s.stop = false;
                s.total = s.done = s.stocks = s.stocksDone = 0;
                s.started = System.currentTimeMillis();
                s.running = true;
                final Scan run = s;
                executor.submit(() -> {
                    run.message = null;
                    try {
                        read(run);
                    } catch (Exception e) {
                        log.info("[OptionFirstTrades] {}: {}", run.expiry, e.getMessage());
                        run.message = OptionStrikeService.words(e);
                    } finally {
                        run.reading = null;
                        run.running = false;
                    }
                });
            }
        }
        return view(s, from, to, type, have);
    }

    private static Refused busy(Scan s) {
        return new Refused("The " + OptionStrikeService.DMY.format(s.expiry) + " expiry is still being read. Wait for it, or stop it first.");
    }

    void read(Scan s) throws Exception {
        LocalDateTime now = options.now();
        LocalDate today = now.toLocalDate();
        if (s.expiry.isBefore(today)) throw new Refused("The " + OptionStrikeService.DMY.format(s.expiry)
            + " contracts have expired, and the broker supplies only contracts that are still listed.");
        if (!today.equals(s.readOn)) s.firsts.clear();
        s.readOn = today;
        s.failed.clear();
        // Today's own first trades are not final: their volume, price and OI are read again.
        s.firsts.values().removeIf(f -> f.day().live());

        List<String> universe = options.universe();
        String[] by = new String[2];
        List<ListedOption> listed = options.call(BrokerRole.MARKET_DATA, MarketDataProvider.class, "option-first-trades-quotes", (p, a) -> {
            List<ListedOption> l = p.listedOptions(a, universe, s.expiry);
            by[0] = p.key();
            by[1] = p.displayName();
            return l;
        });
        if (listed.isEmpty()) throw new Refused("No option of the " + OptionStrikeService.DMY.format(s.expiry)
            + " expiry is in the downloaded stock list. Fetch the stock list on the Data page, then search again.");
        Map<Key, ListedOption> quotes = new LinkedHashMap<>();
        for (ListedOption o : listed) quotes.put(new Key(o.underlying(), new Contract(o.optionType(), o.strike())), o);
        s.quotes = quotes;
        s.quotesAt = now;
        s.brokerKey = by[0];
        s.broker = by[1];
        s.listed = listed.size();

        Map<String, List<Key>> todo = new TreeMap<>();
        quotes.forEach((k, o) -> {
            if ((positive(o.openInterest()) || positive(o.volume())) && !s.firsts.containsKey(k)) todo.computeIfAbsent(k.symbol(), x -> new ArrayList<>()).add(k);
        });
        // The stocks with the fewest strikes first would show most names soonest, but the active ones are what is looked for.
        List<String> order = new ArrayList<>(todo.keySet());
        order.sort(Comparator.comparingDouble((String x) -> todo.get(x).stream().mapToDouble(k -> volume(quotes.get(k))).sum()).reversed().thenComparing(x -> x));
        s.total = todo.values().stream().mapToInt(List::size).sum() + 2 * order.size();
        s.stocks = order.size();
        s.undated = 0;
        s.notPublished = null;

        LocalDate from = s.expiry.minusDays(OptionStrikeService.LIFE_DAYS);
        int failures = 0;
        Map<String, BrokerModels.DetailedQuote> shares = !options.marketDay(now) || order.isEmpty() ? Map.of() : options.call(BrokerRole.MARKET_DATA,
            MarketDataProvider.class, "option-first-trades-shares", (p, a) -> p.detailedQuotes(a, order, List.of()).equities());
        for (String symbol : order) {
            s.reading = symbol;
            OptionStrikeService.Search x = new OptionStrikeService.Search(symbol, s.expiry);
            x.readOn = today;
            x.spot = options.spot(symbol, from, today);
            s.done++;
            x.future = options.future(x, from, today);
            s.done++;
            List<BrokerModels.OptionLeg> legs = new ArrayList<>();
            for (Key k : todo.get(symbol)) {
                if (s.stop || Thread.currentThread().isInterrupted()) break;
                ListedOption o = quotes.get(k);
                try {
                    BrokerModels.ContractRef ref = new BrokerModels.ContractRef(symbol, s.expiry, o.optionType(), o.strike());
                    x.bars.put(k.contract(), options.<HistoricalDataProvider, List<ContractBar>>call(BrokerRole.BACKFILL, HistoricalDataProvider.class, "option-first-trades-history",
                        (p, a) -> p.contractDailyHistory(a, ref, p.key().equals(s.brokerKey) ? o.instrumentId() : null, from, today)));
                    legs.add(new BrokerModels.OptionLeg(o.strike(), o.optionType(), o.instrumentId(), o.ltp(), o.openInterest(), o.volume()));
                    failures = 0;
                } catch (Exception e) {
                    s.failed.put(k, OptionStrikeService.words(e));
                    if (++failures >= OptionStrikeService.GIVE_UP_AFTER_FAILURES) {
                        s.message = "The broker stopped answering: " + OptionStrikeService.words(e) + " Press Search to continue from here.";
                        s.stop = true;
                    }
                }
                s.done++;
            }
            if (!x.bars.isEmpty()) {
                BrokerModels.DetailedQuote share = shares.get(symbol);
                x.chain = new BrokerModels.OptionChain("", s.expiry.toString(), share == null ? null : share.ltp(), legs, "", "");
                x.chainTime = now;
                int before = s.firsts.size();
                for (First f : options.firsts(x, Filter.of(null, null))) s.firsts.put(new Key(symbol, f.day().contract()), f);
                s.undated += x.bars.size() - (s.firsts.size() - before);
                if (x.notPublished != null) s.notPublished = x.notPublished;
            }
            if (s.stop || Thread.currentThread().isInterrupted()) {
                if (s.message == null) s.message = "Stopped at " + s.stocksDone + " of " + s.stocks + " stocks. Press Search to continue from here.";
                return;
            }
            s.stocksDone++;
        }
        if (!s.failed.isEmpty())
            s.message = "The broker did not answer for " + s.failed.size() + " contract(s). Press Search to ask for those again.";
    }

    private static boolean positive(Double v) { return v != null && v > 0; }
    private static double volume(ListedOption o) { return o.volume() == null ? 0 : o.volume(); }

    private Map<String, Object> view(Scan s, LocalDate from, LocalDate to, String type, Integer have) {
        Map<String, Object> out = new LinkedHashMap<>();
        boolean running = s.running;          // before the rows: a search that ends in between must not be called finished without its last stock
        List<Map<String, Object>> rows = rows(s, from, to, Filter.of(type, null));
        out.put("status", running ? "RUNNING" : s.message != null ? rows.isEmpty() ? "FAILED" : "PARTLY" : "DONE");
        out.put("message", s.message);
        out.put("done", s.done);
        out.put("total", s.total);
        out.put("stocks", s.stocks);
        out.put("stocks_done", s.stocksDone);
        out.put("reading", s.reading);
        out.put("stopping", running && s.stop);
        long spent = System.currentTimeMillis() - s.started;
        out.put("minutes_left", running && s.done >= 10 ? Math.ceil(spent / (double) s.done * (s.total - s.done) / 60_000) : null);
        out.put("expiry", s.expiry.toString());
        out.put("broker", s.broker);
        out.put("listed", s.listed);
        out.put("quotes_at", s.quotesAt == null ? null : s.quotesAt.withNano(0).toString());
        out.put("undated", s.undated);
        out.put("not_published", s.notPublished == null ? null : s.notPublished.toString());
        out.put("interest_rate_pct", options.ratePct());
        out.put("count", rows.size());
        out.put("rows", have != null && have == rows.size() && running ? null : rows);
        return out;
    }

    private List<Map<String, Object>> rows(Scan s, LocalDate from, LocalDate to, Filter f) {
        Map<String, String> names = options.names();
        Map<Key, ListedOption> quotes = s.quotes;
        return s.firsts.entrySet().stream()
            .filter(e -> f.allows(e.getKey().contract()) && !e.getValue().day().date().isBefore(from) && !e.getValue().day().date().isAfter(to))
            .sorted(Comparator.comparing((Map.Entry<Key, First> e) -> e.getValue().day().date()).reversed()
                .thenComparing(e -> e.getKey().symbol()).thenComparing(e -> e.getKey().contract(), OptionStrikeService.BY_STRIKE))
            .map(e -> {
                String symbol = e.getKey().symbol();
                ListedOption o = quotes.get(e.getKey());
                // The quote is newer than the last daily bar.
                First first = o == null ? e.getValue() : e.getValue().with(o.openInterest() == null ? 0 : o.openInterest(), o.ltp());
                return OptionStrikeService.row(symbol, names.getOrDefault(symbol, symbol), s.expiry, o == null ? null : o.lotSize(), first);
            }).toList();
    }

    /** The rows of a search already made, as a file. */
    public OptionStrikeFile export(LocalDate expiry, LocalDate from, LocalDate to, String type) {
        OptionStrikeService.check(expiry, from, to);
        Scan s = scans.get(expiry);
        if (s == null) throw new Refused("Search first, then download the result.");
        return OptionStrikeFile.firstTrades("All stocks", rows(s, from, to, Filter.of(type, null)));
    }
}
