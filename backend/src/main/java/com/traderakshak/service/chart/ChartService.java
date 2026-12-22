package com.traderakshak.service.chart;

import com.traderakshak.entity.User;
import com.traderakshak.service.AuditLog;
import com.traderakshak.service.DataLagService;
import com.traderakshak.service.chart.ChartDataProvider.ChartBar;
import com.traderakshak.service.chart.ChartDataProvider.ChartSymbol;
import com.traderakshak.service.chart.ChartDataProvider.Page;
import com.traderakshak.service.qsw.QswScope;
import com.traderakshak.util.DateUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * The Chart screen's server side: where its prices come from, how far they may go (the data lag),
 * symbol search and the watchlist. Prices come only through {@link ChartDataProvider}; the cut-off
 * comes only from {@link DataLagService}, decided from the account, never from the browser.
 */
@Service
@RequiredArgsConstructor
public class ChartService {

    public static final String VIEW_OTHERS = "chart_others.view";
    public static final int MAX_BARS = 6000;
    public static final int MAX_WATCHLIST = 50;
    static final String ATTRIBUTION = "Charts by TradingView Lightweight Charts™ (https://www.tradingview.com/)";

    private final StoredChartDataProvider stored;
    private final DataLagService dataLag;
    private final QswScope scope;
    private final JdbcTemplate jdbc;
    private final AuditLog audit;
    private final ChartBuilderService builder;

    /** The provider in use: the stored broker candles. A licensed feed would be chosen here. */
    ChartDataProvider provider() { return stored; }

    // ── Meta, symbols ────────────────────────────────────────────────────────

    public Map<String, Object> meta(User u) {
        ChartDataProvider p = provider();
        DataLagService.Cutoff c = dataLag.cutoffFor(u);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("source", Map.of("id", p.id(), "label", p.label(), "demo", p.demo()));
        m.put("attribution", ATTRIBUTION);
        m.put("timeframes", Arrays.stream(ChartTimeframe.values()).map(t -> t.code).toList());
        m.put("data_lag", c.toMap());
        m.put("max_bars", MAX_BARS);
        m.put("indicators", ChartIndicators.catalogue());
        m.put("note", "For education only. Not a buy or sell call.");
        return m;
    }

    public List<Map<String, Object>> symbols(String q) {
        return rank(provider().symbols(), q, 10).stream().map(ChartService::symbolMap).toList();
    }

    /**
     * Best matches first: the exact symbol, then symbols starting with the text, then names with a word starting
     * with it ("motors" finds Tata Motors), then anything containing it. Spaces are ignored in the symbol test,
     * so "tata mo" also finds TATAMOTORS. Pure, for the test.
     */
    static List<ChartSymbol> rank(List<ChartSymbol> all, String q, int max) {
        String text = q == null ? "" : q.trim().toUpperCase(Locale.ROOT).replaceAll("\\s+", " ");
        String compact = text.replace(" ", "");
        List<List<ChartSymbol>> tiers = List.of(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        for (ChartSymbol s : all) {
            String name = s.name() == null ? "" : s.name().toUpperCase(Locale.ROOT);
            if (s.symbol().equals(compact)) tiers.get(0).add(s);
            else if (s.symbol().startsWith(compact)) tiers.get(1).add(s);
            else if (!text.isEmpty() && (name.startsWith(text) || name.contains(" " + text))) tiers.get(2).add(s);
            else if (s.symbol().contains(compact) || name.contains(text)) tiers.get(3).add(s);
        }
        List<ChartSymbol> out = new ArrayList<>();
        for (List<ChartSymbol> t : tiers) for (ChartSymbol s : t) { if (out.size() >= max) return out; out.add(s); }
        return out;
    }

    private static Map<String, Object> symbolMap(ChartSymbol s) {
        return Map.of("symbol", s.symbol(), "name", s.name(), "exchange", s.exchange());
    }

    Optional<ChartSymbol> symbol(String symbol) {
        return provider().find(symbol);
    }

    // ── Bars ─────────────────────────────────────────────────────────────────

    /**
     * The latest moment whose prices this login may see: now for live scope, the end of the cut-off day
     * when a lag applies. Prices dated after the cut-off are never returned.
     */
    public LocalDateTime until(User u) {
        DataLagService.Cutoff c = dataLag.cutoffFor(u);
        LocalDateTime now = LocalDateTime.now(DateUtil.IST);
        if (c.lagDays() <= 0) return now;
        LocalDateTime endOfCutOff = c.cutOff().atTime(23, 59, 59);
        return endOfCutOff.isBefore(now) ? endOfCutOff : now;
    }

    /**
     * @param before bars that start before this time (IST, "yyyy-MM-ddTHH:mm" or "yyyy-MM-dd"); empty = the latest
     */
    public Map<String, Object> bars(User u, String symbol, String timeframe, String before, Integer limit) {
        ChartTimeframe tf = ChartTimeframe.of(timeframe);
        ChartSymbol s = symbol(symbol).orElseThrow(() -> new IllegalArgumentException(
            "No data for \"" + (symbol == null ? "" : symbol.trim()) + "\". Pick a stock from the suggestions."));
        int n = limit == null ? 1500 : Math.max(1, Math.min(MAX_BARS, limit));
        LocalDateTime until = until(u);
        LocalDateTime b = parseBefore(before, until);
        Page p = provider().bars(s.symbol(), tf, b, until, n);
        return page(s, tf, p, u);
    }

    /** The most bars indicators are returned for in one answer (the screen keeps at most 30,000). */
    public static final int MAX_INDICATOR_BARS = 30000;

    /**
     * Indicator values for the {@code count} bars that end just before {@code before}, the same bars the
     * screen holds. Extra older bars are read first so averages have settled; the cut-off is the same
     * as for the bars. All formulas are {@link com.traderakshak.service.scanner.ScanIndicators}.
     */
    public Map<String, Object> indicators(User u, String symbol, String timeframe, String before, Integer count, String list) {
        ChartTimeframe tf = ChartTimeframe.of(timeframe);
        ChartSymbol s = symbol(symbol).orElseThrow(() -> new IllegalArgumentException(
            "No data for \"" + (symbol == null ? "" : symbol.trim()) + "\". Pick a stock from the suggestions."));
        // built-in indicators ("ema:20") and saved builder ones ("my:12"), at most 10 together
        List<String> builtIn = new ArrayList<>();
        List<ChartBuilderService.Saved> mine = new ArrayList<>();
        for (String tok : (list == null ? "" : list).split(",")) {
            String k = tok.trim().toLowerCase(Locale.ROOT);
            if (k.matches("my:[0-9]{1,12}")) {
                long id = Long.parseLong(k.substring(3));
                if (mine.stream().noneMatch(m -> m.id() == id)) mine.add(builder.usable(u, id));
            } else if (!k.isEmpty()) builtIn.add(k);
        }
        List<ChartIndicators.Spec> specs = ChartIndicators.parse(String.join(",", builtIn), tf.intraday());
        if (specs.size() + mine.size() > ChartIndicators.MAX_INDICATORS)
            throw new IllegalArgumentException("A chart shows at most " + ChartIndicators.MAX_INDICATORS + " indicators.");
        int n = count == null ? 1500 : Math.max(1, Math.min(MAX_INDICATOR_BARS, count));
        int warm = specs.isEmpty() ? 0 : ChartIndicators.warmUp(specs);
        for (ChartBuilderService.Saved m : mine) warm = Math.max(warm, ChartBuilder.warmUp(m.definition()));
        LocalDateTime until = until(u);
        Page p = provider().bars(s.symbol(), tf, parseBefore(before, until), until, n + warm);
        List<ChartBar> bars = p.bars();
        int from = Math.max(0, bars.size() - n);
        Map<String, Map<String, double[]>> values = ChartIndicators.compute(specs, bars);

        List<Long> t = new ArrayList<>(bars.size() - from);
        for (int i = from; i < bars.size(); i++) t.add(bars.get(i).start().toEpochSecond(ZoneOffset.UTC));
        List<Map<String, Object>> series = new ArrayList<>();
        for (ChartIndicators.Spec sp : specs) {
            Map<String, Object> lines = new LinkedHashMap<>();
            values.get(sp.key()).forEach((line, arr) -> {
                List<Double> v = new ArrayList<>(arr.length - from);
                for (int i = from; i < arr.length; i++) v.add(Double.isNaN(arr[i]) ? null : Math.round(arr[i] * 10000) / 10000.0);
                lines.put(line, v);
            });
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", sp.key());
            m.put("kind", sp.kind());
            m.put("label", sp.label());
            m.put("pane", sp.pane());
            m.put("lines", lines);
            series.add(m);
        }
        for (ChartBuilderService.Saved saved : mine) series.add(customSeries(saved, bars, from, p.lastPartial()));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("symbol", s.symbol());
        m.put("timeframe", tf.code);
        m.put("t", t);
        m.put("series", series);
        m.put("data_lag", dataLag.cutoffFor(u).toMap());
        return m;
    }

    /**
     * A saved builder indicator laid out like a built-in one: its drawn steps as lines (by step name),
     * their colours, its levels, and its own pane unless it is drawn over the candles. A candle still
     * forming gets no value: the builder uses closed candles only.
     */
    @SuppressWarnings("unchecked")
    static Map<String, Object> customSeries(ChartBuilderService.Saved saved, List<ChartBar> bars, int from, boolean lastPartial) {
        Map<String, double[]> v = ChartBuilder.compute(saved.definition(), bars);
        Map<String, Object> lines = new LinkedHashMap<>(), colours = new LinkedHashMap<>();
        for (Map<String, Object> st : (List<Map<String, Object>>) saved.definition().get("steps")) {
            if (!Boolean.TRUE.equals(st.get("plot"))) continue;
            lines.put((String) st.get("name"), values(v.get((String) st.get("id")), from, lastPartial));
            colours.put((String) st.get("name"), st.get("color"));
        }
        String key = "my:" + saved.id();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("kind", "custom");
        m.put("label", saved.name());
        m.put("pane", "overlay".equals(saved.definition().get("display")) ? "price" : key);
        m.put("lines", lines);
        m.put("colors", colours);
        m.put("levels", saved.definition().get("levels"));
        return m;
    }

    /** Rounded values from {@code from} on; unknown (and a forming last candle when asked) as null. */
    static List<Double> values(double[] arr, int from, boolean blankLast) {
        List<Double> out = new ArrayList<>(arr.length - from);
        for (int i = from; i < arr.length; i++) {
            boolean blank = Double.isNaN(arr[i]) || Double.isInfinite(arr[i]) || (blankLast && i == arr.length - 1);
            out.add(blank ? null : Math.round(arr[i] * 10000) / 10000.0);
        }
        return out;
    }

    /** Most candles the builder preview shows. */
    static final int PREVIEW_BARS = 400;

    /**
     * The builder's live preview: checks the definition and, when it is sound, works every step out on
     * the chosen stock, so the screen can draw the lines and show conditions. Problems come back as data,
     * not as an error, so the screen can mark the steps.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> preview(User u, Map<String, Object> body) {
        Map<String, Object> b = body == null ? Map.of() : body;
        ChartBuilder.Checked c = ChartBuilder.check(b.get("definition"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", c.ok());
        out.put("problems", c.problems());
        if (!c.ok()) return out;
        ChartTimeframe tf = ChartTimeframe.of(b.get("tf") == null ? "1D" : b.get("tf").toString());
        String sym = b.get("symbol") == null ? "RELIANCE" : b.get("symbol").toString();
        ChartSymbol s = symbol(sym).orElseThrow(() -> new IllegalArgumentException("Pick a stock from the suggestions."));
        LocalDateTime until = until(u);
        Page p = provider().bars(s.symbol(), tf, until.plusDays(1), until, PREVIEW_BARS + ChartBuilder.warmUp(c.definition()));
        List<ChartBar> bars = p.bars();
        int from = Math.max(0, bars.size() - PREVIEW_BARS);
        Map<String, double[]> v = ChartBuilder.compute(c.definition(), bars);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = from; i < bars.size(); i++) {
            ChartBar bar = bars.get(i);
            rows.add(Map.of("t", bar.start().toEpochSecond(ZoneOffset.UTC), "o", bar.open(), "h", bar.high(), "l", bar.low(), "c", bar.close()));
        }
        List<Map<String, Object>> steps = new ArrayList<>();
        for (Map<String, Object> st : (List<Map<String, Object>>) c.definition().get("steps")) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", st.get("id"));
            m.put("values", values(v.get((String) st.get("id")), from, p.lastPartial()));
            steps.add(m);
        }
        out.put("symbol", s.symbol());
        out.put("timeframe", tf.code);
        out.put("source", provider().label());
        out.put("partial", p.lastPartial());
        out.put("bars", rows);
        out.put("steps", steps);
        out.put("definition", c.definition());
        out.put("data_lag", dataLag.cutoffFor(u).toMap());
        return out;
    }

    /** Pure: the response for one page. Times are IST wall-clock seconds (the chart shows them as they are). */
    Map<String, Object> page(ChartSymbol s, ChartTimeframe tf, Page p, User u) {
        ChartDataProvider prov = provider();
        List<Map<String, Object>> rows = new ArrayList<>(p.bars().size());
        for (ChartBar bar : p.bars()) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("t", bar.start().toEpochSecond(ZoneOffset.UTC));
            r.put("o", bar.open()); r.put("h", bar.high()); r.put("l", bar.low()); r.put("c", bar.close()); r.put("v", bar.volume());
            rows.add(r);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("symbol", s.symbol());
        m.put("name", s.name());
        m.put("timeframe", tf.code);
        m.put("source", prov.label());
        m.put("demo", prov.demo());
        m.put("bars", rows);
        m.put("has_more", p.hasMore());
        m.put("last_partial", p.lastPartial());
        m.put("as_of", asOf(tf, p));
        m.put("data_lag", dataLag.cutoffFor(u).toMap());
        return m;
    }

    /** "Data as of": when the last bar returned ended (or the last closed minute, for a bar in progress). */
    static String asOf(ChartTimeframe tf, Page p) {
        if (p.bars().isEmpty()) return null;
        ChartBar last = p.bars().get(p.bars().size() - 1);
        DateTimeFormatter f = DateTimeFormatter.ofPattern("d MMM yyyy");
        if (!tf.intraday()) return last.start().toLocalDate().format(f) + (p.lastPartial() ? " (period in progress)" : "");
        LocalDateTime end = last.start().plusMinutes(tf.minutes);
        LocalDateTime close = last.start().toLocalDate().atTime(StoredChartDataProvider.CLOSE);
        if (end.isAfter(close)) end = close;
        return end.format(DateTimeFormatter.ofPattern("d MMM yyyy HH:mm")) + " IST" + (p.lastPartial() ? " (bar in progress)" : "");
    }

    static LocalDateTime parseBefore(String before, LocalDateTime until) {
        LocalDateTime latest = until.plusDays(1);
        if (before == null || before.isBlank()) return latest;
        String t = before.trim();
        LocalDateTime b;
        try {
            if (t.matches("\\d+")) b = LocalDateTime.ofEpochSecond(Long.parseLong(t), 0, ZoneOffset.UTC);
            else if (t.length() == 10) b = LocalDate.parse(t).atStartOfDay();
            else b = LocalDateTime.parse(t);
        } catch (Exception e) {
            throw new IllegalArgumentException("The date \"" + t + "\" is not a date. Use yyyy-mm-dd.");
        }
        return b.isAfter(latest) ? latest : b;
    }

    // ── Watchlist ────────────────────────────────────────────────────────────

    /** The watchlist of {@code owner} (default: this login). Someone else's only within the visibility rules. */
    public Map<String, Object> watchlist(User u, Long owner) {
        long who = owner == null ? u.getId() : owner;
        boolean own = who == u.getId();
        if (!own) {
            Long inst = scope.instituteOf(who);
            if (!scope.maySee(u, who, inst, VIEW_OTHERS)) throw QswScope.notFound();
            audit.record(u, "CHART_VIEW_OTHERS_WATCHLIST", "chart", null, "watchlist", inst, Map.of("owner_id", who));
        }
        List<Map<String, Object>> items = new ArrayList<>();
        // The viewer's cut-off, not the owner's: an institute login sees the lagged close however it reached the list.
        LocalDateTime until = until(u);
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT symbol FROM chart_watchlist WHERE owner_id = ? ORDER BY sort_order, id", who)) {
            String sym = String.valueOf(r.get("symbol"));
            Optional<ChartSymbol> s = symbol(sym);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("symbol", sym);
            m.put("name", s.map(ChartSymbol::name).orElse(null));
            m.put("exchange", s.map(ChartSymbol::exchange).orElse(null));
            m.put("available", s.isPresent());
            m.putAll(quote(s.isPresent() ? provider().recentDays(sym, until, 2) : List.of(), until));
            items.add(m);
        }
        return Map.of("owner_id", who, "read_only", !own, "items", items, "source", provider().label(),
            "data_lag", dataLag.cutoffFor(u).toMap());
    }

    /**
     * Last price, change against the previous session's close, and the day's volume, from the last two daily bars.
     * Nothing is filled in: no bar = all null with status NO_DATA, one bar = no change (status NO_PREVIOUS).
     * {@code in_progress} = the last day is the session still open (a live login during market hours).
     */
    static Map<String, Object> quote(List<ChartBar> days, LocalDateTime until) {
        Map<String, Object> q = new LinkedHashMap<>();
        ChartBar last = days.isEmpty() ? null : days.get(days.size() - 1);
        ChartBar prev = days.size() < 2 ? null : days.get(days.size() - 2);
        q.put("last", last == null ? null : last.close());
        q.put("change", last == null || prev == null ? null : round2(last.close() - prev.close()));
        q.put("change_pct", last == null || prev == null || prev.close() == 0 ? null : round2((last.close() - prev.close()) / prev.close() * 100));
        q.put("volume", last == null ? null : last.volume());
        q.put("as_of", last == null ? null : last.start().toLocalDate().toString());
        q.put("in_progress", last != null && last.start().toLocalDate().equals(until.toLocalDate())
            && until.toLocalTime().isBefore(StoredChartDataProvider.CLOSE));
        q.put("quote_status", last == null ? "NO_DATA" : prev == null ? "NO_PREVIOUS" : "OK");
        return q;
    }

    private static double round2(double v) { return Math.round(v * 100.0) / 100.0; }

    public Map<String, Object> addToWatchlist(User u, String symbol) {
        ChartSymbol s = symbol(symbol).orElseThrow(() -> new IllegalArgumentException("Pick a stock from the suggestions."));
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM chart_watchlist WHERE owner_id = ?", Integer.class, u.getId());
        if (count != null && count >= MAX_WATCHLIST)
            throw new IllegalArgumentException("The watchlist holds at most " + MAX_WATCHLIST + " stocks. Remove one first.");
        jdbc.update("INSERT INTO chart_watchlist (owner_id, institute_id, symbol, sort_order) VALUES (?, ?, ?, ?) "
            + "ON CONFLICT (owner_id, symbol) DO NOTHING", u.getId(), scope.instituteOf(u.getId()), s.symbol(), count == null ? 0 : count);
        return watchlist(u, null);
    }

    public Map<String, Object> removeFromWatchlist(User u, String symbol) {
        jdbc.update("DELETE FROM chart_watchlist WHERE owner_id = ? AND symbol = ?", u.getId(),
            symbol == null ? "" : symbol.trim().toUpperCase(Locale.ROOT));
        return watchlist(u, null);
    }

    /** The symbols on someone's watchlist, in their order (alerts check these). */
    public List<String> watchlistSymbols(long ownerId) {
        return jdbc.queryForList("SELECT symbol FROM chart_watchlist WHERE owner_id = ? ORDER BY sort_order, id", String.class, ownerId);
    }

    // ── Shared loading for markers, strategies and alerts ───────────────────

    /** Bars loaded for one answer: {@code from} is the first of the {@code count} bars the screen holds; the rest are warm-up. */
    public record Loaded(ChartSymbol symbol, ChartTimeframe tf, List<ChartBar> bars, int from, boolean lastPartial) {}

    /** The same cut-off and data source as the bars the screen shows. */
    public Loaded load(User u, String symbol, String timeframe, String before, Integer count, int warm) {
        ChartTimeframe tf = ChartTimeframe.of(timeframe);
        ChartSymbol s = symbol(symbol).orElseThrow(() -> new IllegalArgumentException(
            "No data for \"" + (symbol == null ? "" : symbol.trim()) + "\". Pick a stock from the suggestions."));
        int n = count == null ? 1500 : Math.max(1, Math.min(MAX_INDICATOR_BARS, count));
        LocalDateTime until = until(u);
        Page p = provider().bars(s.symbol(), tf, parseBefore(before, until), until, n + Math.max(0, warm));
        List<ChartBar> bars = p.bars() == null ? List.of() : p.bars();
        return new Loaded(s, tf, bars, Math.max(0, bars.size() - n), p.lastPartial());
    }

    /** Stored candles of one width (1D, 5m, 1h ...) as this login may see them (the data lag applies). */
    public record StoredLoaded(ChartSymbol symbol, List<ChartBar> bars, boolean lastPartial) {}

    public StoredLoaded loadStored(User u, String symbol, String code, int count) { return loadStored(u, symbol, code, count, null); }

    /** As above, ending at {@code before} when that is earlier than this login may see (a backtest by date). */
    public StoredLoaded loadStored(User u, String symbol, String code, int count, LocalDateTime before) {
        ChartSymbol s = symbol(symbol).orElseThrow(() -> new IllegalArgumentException(
            "No data for \"" + (symbol == null ? "" : symbol.trim()) + "\"."));
        LocalDateTime end = until(u);
        if (before != null && before.isBefore(end)) end = before;
        Page p = provider().storedBars(s.symbol(), code, end, Math.max(1, Math.min(MAX_INDICATOR_BARS, count)));
        return p == null ? new StoredLoaded(s, List.of(), false) : new StoredLoaded(s, p.bars() == null ? List.of() : p.bars(), p.lastPartial());
    }

    public String sourceLabel() { return provider().label(); }
    public boolean demoData() { return provider().demo(); }
}
