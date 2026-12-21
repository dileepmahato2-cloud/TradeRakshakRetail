package com.traderakshak.service.portfolio;

import com.traderakshak.entity.User;
import com.traderakshak.service.DataLagService;
import com.traderakshak.service.MarketCalendarService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.*;

/**
 * Two readings of what a user holds: how it is spread, and what each stock has returned.
 *
 * <p>Both read the holdings that already exist in {@code positions} and the closes that already
 * exist in {@code broker_market_candles}. No new store, no second market-data path, and nothing
 * made up: a reader with no holdings gets an empty answer that says so, not a sample portfolio.
 *
 * <p>Every period is counted in TRADING days through {@link MarketCalendarService}, the same way
 * the Attention Alerts count them, so "1W" means five sessions in both places even across a
 * holiday week. A period longer than the stored history is reported as null with the reason,
 * rather than as a return measured over whatever happened to be there.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PortfolioViewService {

    /** Each period and how many trading sessions back it reaches. YTD is worked out per session. */
    /**
     * Each period and how many trading sessions back it reaches. YTD is worked out per session.
     *
     * <p>Filled one at a time on purpose: Map.of does not keep the order it was written in, so
     * copying one into a LinkedHashMap gives the columns a different order on every restart.
     */
    public static final Map<String, Integer> PERIODS;
    static {
        Map<String, Integer> p = new LinkedHashMap<>();
        p.put("d1", 1);
        p.put("w1", 5);
        p.put("m1", 22);
        p.put("m3", 66);
        p.put("m6", 132);
        p.put("y1", 252);
        PERIODS = Collections.unmodifiableMap(p);
    }

    private static final String DAILY =
        "UPPER(COALESCE(candle_mode,''))='DAILY' AND exchange_segment='NSE_EQ' AND close>0";

    private final JdbcTemplate jdbc;
    private final MarketCalendarService calendar;
    private final DataLagService dataLag;

    /**
     * The newest session THIS reader is allowed to see.
     *
     * <p>An institute-scope login is held behind the 30-day rule, so the last completed session is
     * not theirs to read. Taking the as-of date from the same service the rest of the application
     * uses means these screens move with the setting instead of needing their own copy of it.
     */
    private LocalDate sessionFor(User u) {
        try {
            DataLagService.Cutoff c = dataLag.cutoffFor(u);
            if (c != null && c.asOf() != null) return c.asOf();
        } catch (Exception e) {
            log.warn("The data-lag cut-off could not be read; falling back to the last completed session: {}", e.toString());
        }
        return calendar.lastCompletedTradingDay();
    }

    /** How many days this reader is held behind, so a screen can say so rather than look stale. */
    private int lagFor(User u) {
        try {
            DataLagService.Cutoff c = dataLag.cutoffFor(u);
            return c == null ? 0 : c.lagDays();
        } catch (Exception e) {
            return 0;
        }
    }

    /**
     * The same holdings priced at one stored session instead of at their live price.
     *
     * <p>A holding with no close stored for that session keeps a current value of zero rather than
     * its live one: a figure the reader may not see is left out, not approximated.
     */
    private List<Holding> pricedAt(List<Holding> held, LocalDate session) {
        if (held.isEmpty() || session == null) return held;
        Set<String> syms = new LinkedHashSet<>();
        for (Holding h : held) syms.add(h.symbol());
        Map<String, Double> close = new HashMap<>();
        for (List<String> chunk : chunks(syms)) {
            jdbc.query("SELECT UPPER(COALESCE(symbol,'')), close FROM broker_market_candles "
                    + "WHERE " + DAILY + " AND trade_date = ? AND UPPER(COALESCE(symbol,'')) IN (" + marks(chunk.size()) + ")",
                r -> { close.put(r.getString(1), r.getDouble(2)); },
                args(session, chunk));
        }
        List<Holding> out = new ArrayList<>(held.size());
        for (Holding h : held) {
            double last = close.getOrDefault(h.symbol(), 0.0);
            out.add(new Holding(h.symbol(), h.name(), h.sector(), h.segment(),
                h.qty(), h.avgPrice(), last, h.invested(), last > 0 ? h.qty() * last : 0));
        }
        return out;
    }

    /** One holding as the screens need it. */
    public record Holding(String symbol, String name, String sector, String segment,
                          double qty, double avgPrice, double last, double invested, double current) {
        public double pnl() { return current - invested; }
        public double pnlPct() { return invested > 0 ? (current / invested - 1) * 100 : 0; }
    }

    // ── Allocation ───────────────────────────────────────────────────────────

    /**
     * How this reader's money is spread: by stock, sector, size band, segment and exchange.
     *
     * <p>Weights are worked out from CURRENT value, because that is what the reader is exposed to
     * now. They are rounded for display only - the figures they are rounded from are returned too,
     * so a screen never has to add up rounded numbers and find 99.97%.
     */
    public Map<String, Object> allocation(User u) {
        int lag = lagFor(u);
        // positions.current_price is a live price. A login held behind the 30-day rule may not read
        // one, so for those readers the holdings are priced at the close of the session they ARE
        // allowed to see. Without this the weights would be right and the prices would not.
        List<Holding> held = lag > 0 ? pricedAt(holdings(u), sessionFor(u)) : holdings(u);
        Map<String, Object> out = new LinkedHashMap<>();
        if (held.isEmpty()) {
            out.put("items", List.of());
            out.put("empty_reason", "No holdings are recorded for this login yet. Holdings come from the "
                + "Portfolio and Paper Trading screens; nothing is shown here until there are some.");
            out.put("totals", Map.of("invested", 0, "current", 0, "pnl", 0, "pnl_pct", 0, "count", 0));
            return out;
        }
        double invested = held.stream().mapToDouble(Holding::invested).sum();
        double current = held.stream().mapToDouble(Holding::current).sum();

        List<Map<String, Object>> items = new ArrayList<>();
        for (Holding h : held) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("symbol", h.symbol());
            m.put("name", h.name());
            m.put("sector", h.sector());
            m.put("segment", h.segment());
            m.put("qty", h.qty());
            m.put("avg_price", h.avgPrice());
            m.put("last", h.last());
            m.put("invested", round(h.invested()));
            m.put("current", round(h.current()));
            m.put("weight_pct", current > 0 ? round(h.current() / current * 100) : 0);
            m.put("pnl", round(h.pnl()));
            m.put("pnl_pct", round(h.pnlPct()));
            items.add(m);
        }
        items.sort((a, b) -> Double.compare(dbl(b.get("current")), dbl(a.get("current"))));

        out.put("items", items);
        out.put("by_sector", group(held, current, h -> blank(h.sector()) ? "Not classified" : h.sector()));
        out.put("by_segment", group(held, current, h -> blank(h.segment()) ? "Equity" : h.segment()));
        Map<String, String> bands = sizeBands(u);
        out.put("by_size", group(held, current, h -> bands.getOrDefault(h.symbol(), "Not known")));
        out.put("by_exchange", group(held, current, h -> "NSE"));
        out.put("totals", Map.of(
            "invested", round(invested), "current", round(current),
            "pnl", round(current - invested),
            "pnl_pct", invested > 0 ? round((current / invested - 1) * 100) : 0,
            "count", held.size()));
        out.put("concentration", concentration(items, current));
        out.put("lag_days", lagFor(u));
        out.put("note", "For education only. Not a buy or sell call.");
        return out;
    }

    /** Holdings that take up more of the portfolio than is comfortable, said plainly. */
    private List<Map<String, Object>> concentration(List<Map<String, Object>> items, double current) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (!(current > 0)) return out;
        for (Map<String, Object> m : items) {
            double w = dbl(m.get("weight_pct"));
            if (w >= 25) out.add(Map.of("kind", "stock", "name", m.get("symbol"), "weight_pct", w,
                "text", m.get("symbol") + " is " + fmt(w) + "% of this portfolio."));
        }
        return out;
    }

    private List<Map<String, Object>> group(List<Holding> held, double current,
                                            java.util.function.Function<Holding, String> key) {
        Map<String, double[]> acc = new LinkedHashMap<>();   // [invested, current]
        for (Holding h : held) {
            double[] a = acc.computeIfAbsent(key.apply(h), k -> new double[2]);
            a[0] += h.invested();
            a[1] += h.current();
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<String, double[]> e : acc.entrySet()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", e.getKey());
            m.put("invested", round(e.getValue()[0]));
            m.put("current", round(e.getValue()[1]));
            m.put("weight_pct", current > 0 ? round(e.getValue()[1] / current * 100) : 0);
            m.put("pnl", round(e.getValue()[1] - e.getValue()[0]));
            out.add(m);
        }
        out.sort((a, b) -> Double.compare(dbl(b.get("current")), dbl(a.get("current"))));
        return out;
    }

    /**
     * Large, mid or small - read from the reader's own Stock Upload rows, which already carry the
     * band. "Not known" where no row says: the alternative is a rupee threshold invented here,
     * which would put a classification on screen that nothing in this application measured.
     */
    private Map<String, String> sizeBands(User u) {
        if (u == null) return Map.of();
        Map<String, String> out = new HashMap<>();
        try {
            jdbc.query("SELECT UPPER(symbol), market_cap_name FROM tracked_stocks "
                    + "WHERE user_id = ? AND market_cap_name IS NOT NULL AND market_cap_name <> ''", r -> {
                String band = r.getString(2).trim();
                // Stored as "Large Cap" / "Mid Cap" / "Small Cap"; the screens want the one word.
                out.putIfAbsent(r.getString(1), band.replaceAll("(?i)\\s*cap\\s*$", "").trim());
            }, u.getId());
        } catch (Exception e) {
            log.debug("No uploaded size bands for this login: {}", e.toString());
        }
        return out;
    }

    // ── Stock-wise return ────────────────────────────────────────────────────

    /**
     * One row a stock: what it has returned over each period, and since it was bought.
     *
     * @param which "holdings" (the default), "watchlist", or "all" for every NSE stock with closes
     */
    public Map<String, Object> returns(User u, String which) {
        String scope = which == null || which.isBlank() ? "holdings" : which.trim().toLowerCase(Locale.ROOT);
        List<Holding> held = holdings(u);
        Map<String, Holding> heldBy = new LinkedHashMap<>();
        for (Holding h : held) heldBy.put(h.symbol(), h);

        Set<String> symbols = switch (scope) {
            case "watchlist" -> watchlistSymbols(u);
            case "all" -> allSymbols(u);
            default -> new LinkedHashSet<>(heldBy.keySet());
        };

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("scope", scope);
        if (symbols.isEmpty()) {
            out.put("items", List.of());
            out.put("empty_reason", switch (scope) {
                case "watchlist" -> "This login has no stocks on a watchlist yet.";
                case "all" -> "No daily closes are stored for the recent sessions, so no stock can be measured.";
                default -> "No holdings are recorded for this login yet.";
            });
            return out;
        }

        LocalDate session = sessionFor(u);
        int deepest = PERIODS.values().stream().mapToInt(Integer::intValue).max().orElse(252);
        LocalDate ytdFrom = LocalDate.of(session.getYear(), 1, 1);
        Map<String, List<double[]>> series = closes(symbols, session, deepest + 4, ytdFrom);

        List<Map<String, Object>> items = new ArrayList<>();
        for (String sym : symbols) {
            List<double[]> rows = series.get(sym);                 // [epochDay, close], oldest first
            if (rows == null || rows.isEmpty()) continue;
            double last = rows.get(rows.size() - 1)[1];
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("symbol", sym);
            Holding h = heldBy.get(sym);
            m.put("name", h != null ? h.name() : sym);
            m.put("sector", h != null ? h.sector() : null);
            m.put("qty", h != null ? h.qty() : null);
            m.put("avg_price", h != null ? h.avgPrice() : null);
            m.put("last", round(last));
            m.put("held", h != null);
            for (Map.Entry<String, Integer> p : PERIODS.entrySet()) {
                m.put(p.getKey(), back(rows, p.getValue(), last));
            }
            m.put("ytd", fromDate(rows, ytdFrom, last));
            m.put("since_buy", h != null && h.avgPrice() > 0 ? round((last / h.avgPrice() - 1) * 100) : null);
            m.put("unrealised", h != null ? round(h.pnl()) : null);
            m.put("spark", spark(rows));
            items.add(m);
        }
        out.put("items", items);
        out.put("session_date", session.toString());
        out.put("lag_days", lagFor(u));
        out.put("periods", PERIODS.keySet());
        out.put("note", "For education only. Not a buy or sell call. "
            + "A period longer than the stored history is left blank rather than measured over a shorter one.");
        return out;
    }

    /** The return over {@code n} sessions, or null when that many sessions are not stored. */
    private Double back(List<double[]> rows, int n, double last) {
        if (rows.size() < n + 1) return null;
        double then = rows.get(rows.size() - 1 - n)[1];
        return then > 0 ? round((last / then - 1) * 100) : null;
    }

    /** The return since the first session on or after {@code from}: null when there is none stored. */
    private Double fromDate(List<double[]> rows, LocalDate from, double last) {
        long day = from.toEpochDay();
        for (double[] r : rows) {
            if (r[0] >= day) return r[1] > 0 ? round((last / r[1] - 1) * 100) : null;
        }
        return null;
    }

    /** Up to 30 closes for the row's trend line. A picture, not a figure anyone reads off. */
    private List<Double> spark(List<double[]> rows) {
        int n = Math.min(30, rows.size());
        List<Double> out = new ArrayList<>(n);
        for (int i = rows.size() - n; i < rows.size(); i++) out.add(round(rows.get(i)[1]));
        return out;
    }

    // ── Reading what exists ──────────────────────────────────────────────────

    /**
     * This reader's own holdings. Scope is the reader: there is no parameter here for looking at
     * somebody else's, so no address can be changed to reach one.
     */
    public List<Holding> holdings(User u) {
        if (u == null) return List.of();
        List<Holding> out = new ArrayList<>();
        jdbc.query("SELECT UPPER(p.symbol) AS symbol, COALESCE(p.company_name, m.company_name, p.symbol) AS name, "
                + "       p.sector, p.segment, p.qty, p.avg_price, p.current_price, p.invested_value, p.current_value "
                + "FROM positions p LEFT JOIN stock_master m ON m.exchange='NSE' AND m.symbol = UPPER(p.symbol) "
                + "WHERE p.user_id = ? AND p.qty > 0 ORDER BY p.symbol", r -> {
            String sym = r.getString("symbol");
            double qty = r.getDouble("qty");
            double avg = r.getDouble("avg_price");
            double last = r.getDouble("current_price");
            double invested = r.getDouble("invested_value");
            double current = r.getDouble("current_value");
            // The stored values are what the Portfolio screen wrote. When one is missing, it is
            // worked out from quantity and price rather than shown as zero.
            if (!(invested > 0) && qty > 0 && avg > 0) invested = qty * avg;
            if (!(current > 0) && qty > 0 && last > 0) current = qty * last;
            out.add(new Holding(sym, r.getString("name"), r.getString("sector"), r.getString("segment"),
                qty, avg, last, invested, current));
        }, u.getId());
        return out;
    }

    private Set<String> watchlistSymbols(User u) {
        if (u == null) return Set.of();
        return new LinkedHashSet<>(jdbc.queryForList(
            "SELECT DISTINCT UPPER(i.symbol) FROM watchlist_items i JOIN watchlists w ON w.id = i.watchlist_id "
                + "WHERE w.user_id = ? AND i.symbol IS NOT NULL ORDER BY 1", String.class, u.getId()));
    }

    private Set<String> allSymbols(User u) {
        LocalDate session = sessionFor(u);
        if (session == null) return Set.of();
        return new LinkedHashSet<>(jdbc.queryForList(
            "SELECT DISTINCT UPPER(symbol) FROM broker_market_candles WHERE " + DAILY + " AND trade_date = ? ORDER BY 1",
            String.class, session.toString()));
    }

    /**
     * Daily closes per stock as [epoch day, close], oldest first.
     *
     * <p>Reaches back to whichever is earlier: the deepest period, or the start of the year for
     * YTD. One query for every stock, because a query per stock over a watchlist of fifty is fifty
     * round trips for the same table.
     */
    private Map<String, List<double[]>> closes(Set<String> symbols, LocalDate session, int sessionsBack, LocalDate ytdFrom) {
        if (session == null) return Map.of();
        LocalDate byPeriod = nTradingDaysBefore(session, sessionsBack);
        LocalDate from = byPeriod.isBefore(ytdFrom) ? byPeriod : ytdFrom;
        Map<String, List<double[]>> out = new HashMap<>();
        for (List<String> chunk : chunks(symbols)) {
            jdbc.query("SELECT UPPER(COALESCE(symbol,'')) AS symbol, trade_date, close FROM broker_market_candles "
                    + "WHERE " + DAILY + " AND trade_date BETWEEN ? AND ? "
                    + "  AND UPPER(COALESCE(symbol,'')) IN (" + marks(chunk.size()) + ") "
                    + "ORDER BY symbol, trade_date",
                r -> {
                    LocalDate d;
                    try { d = LocalDate.parse(r.getString(2).substring(0, 10)); } catch (Exception e) { return; }
                    out.computeIfAbsent(r.getString(1), k -> new ArrayList<>()).add(new double[]{ d.toEpochDay(), r.getDouble(3) });
                }, args(from, session, chunk));
        }
        return out;
    }

    LocalDate nTradingDaysBefore(LocalDate day, int n) {
        if (day == null) return LocalDate.now().minusDays(n * 2L);
        LocalDate d = day;
        int left = n, guard = 0;
        while (left > 0 && guard < n * 5 + 30) {
            d = d.minusDays(1);
            if (calendar.isTradingDay(d)) left--;
            guard++;
        }
        return d;
    }

    /**
     * The symbol list in batches.
     *
     * <p>The filter has to be IN SQL. idx_bmc_daily_usym_date is a partial index on
     * UPPER(COALESCE(symbol,'')) with trade_date second, so a query that names the symbols can use
     * it while one that only names a date range cannot and scans the whole daily partition - about
     * half a million rows for a year of the NSE list. V45 records what that cost the last time it
     * happened: ranking went from 0.6 s to 16.7 s. The predicate is written exactly as the index
     * is, for the same reason.
     *
     * <p>Batched because one IN list of two thousand values is its own problem; five hundred keeps
     * each query small and the whole NSE list down to four of them.
     */
    private static List<List<String>> chunks(Collection<String> symbols) {
        List<String> all = new ArrayList<>(symbols);
        List<List<String>> out = new ArrayList<>();
        for (int i = 0; i < all.size(); i += 500) out.add(all.subList(i, Math.min(all.size(), i + 500)));
        return out;
    }

    private static String marks(int n) {
        return String.join(",", Collections.nCopies(n, "?"));
    }

    /** The fixed arguments first, then one for each symbol in the batch. */
    private static Object[] args(Object first, Object second, List<String> chunk) {
        List<Object> a = new ArrayList<>();
        a.add(first instanceof LocalDate d ? d.toString() : first);
        if (second != null) a.add(second instanceof LocalDate d2 ? d2.toString() : second);
        a.addAll(chunk);
        return a.toArray();
    }

    private static Object[] args(Object first, List<String> chunk) { return args(first, null, chunk); }

    private static boolean blank(String s) { return s == null || s.isBlank(); }
    private static double dbl(Object o) { return o instanceof Number n ? n.doubleValue() : 0; }
    private static double round(double v) { return Math.round(v * 100) / 100.0; }
    private static String fmt(double v) { return String.format("%.1f", v); }
}
