package com.traderakshak.service.rules;

import com.fasterxml.jackson.databind.JsonNode;
import com.traderakshak.entity.User;
import com.traderakshak.service.AuditLog;
import com.traderakshak.service.DataLagService;
import com.traderakshak.service.chart.ChartService;
import com.traderakshak.service.platform.PlatformConfigService;
import com.traderakshak.service.strategybuilder.SbMarketData;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import com.traderakshak.util.DateUtil;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * The Scanner: one rule over many stocks, judged on each stock's latest closed candle. The candles come
 * from {@link ChartService#load}, the very bars the chart draws for this login (the same data source and
 * the same cut-off for institute logins), and the rule is judged by the same engine the chart runs in its
 * Web Worker. So the Scanner's row for a stock and the chart's last closed candle always agree.
 */
@Service
@RequiredArgsConstructor
public class RuleScanService {

    /** Stocks in one scan; more would make a person wait too long for per-stock reads. */
    public static final int MAX_STOCKS = 500;
    /** Candles read per stock: enough for a 200-candle average with room for warm-up and higher-timeframe clauses. */
    static final int CANDLES = 600;

    /** Candles read per width: 600 daily (about two and a half years), about 60 sessions of an intraday width. */
    static int candlesFor(String code) {
        int m = TimeframeRegistryService.lengthMinutes(code);
        if (m >= 1440) return CANDLES;
        return Math.min(RuleLimits.MAX_CANDLES / 4, Math.max(CANDLES, 60 * (int) Math.ceil(375.0 / m)));
    }
    public static final List<String> UNIVERSES = List.of("NIFTY50", "NIFTY100", "NIFTY200", "NIFTY500", "FNO", "WATCHLIST", "SINGLE");

    private final RuleEngine engine;
    private final RuleLimits limits;
    private final RuleStrategyService strategies;
    private final ChartService chart;
    private final SbMarketData market;
    private final DataLagService dataLag;
    private final AuditLog audit;
    private final TimeframeRegistryService registry;
    private final PlatformConfigService platform;
    private final SectorLookup sectors;
    private final AmfiMarketCapService amfi;
    /** The clock the run date is read from: the system's, a fixed one in tests. */
    java.time.Clock clock = java.time.Clock.systemUTC();

    /** The date a scan is run on the exchange (IST), whatever zone the server runs in. */
    static String runDate(java.time.Clock clock) {
        return LocalDate.now(clock.withZone(DateUtil.IST)).toString();
    }

    /**
     * A row's Qualify Date: the first day of the current unbroken run of candles on which the stock met the
     * rule, as the engine found it ({@code since}, a candle start in the IST wall clock written as UTC, like
     * every candle time). Null for a stock that does not meet the rule today.
     */
    static String qualifyDate(JsonNode row) {
        if (!row.path("met").asBoolean() || !row.path("since").isNumber()) return null;
        return Instant.ofEpochMilli(row.path("since").asLong()).atOffset(ZoneOffset.UTC).toLocalDate().toString();
    }

    /**
     * Whether a scan can actually be run in each market.
     *
     * <p>Futures candles are stored and the registry measures them, but nothing reads them into a scan yet,
     * so the screen must not offer futures as though it worked: it is shown with the reason instead. One
     * place decides, and both the screen and every request are answered from it.
     */
    public static final boolean FUTURES_SCANS_READY = false;

    public static final String FUTURES_NOT_READY =
        "Futures candles are stored, but futures scans are not available yet. Run the scan in the cash segment.";

    /** What the Scanner may offer this login, each saying whether it can be picked and why not. */
    public static List<Map<String, Object>> segmentsFor(RuleLimits.Limits lim, List<PlatformConfigService.Segment> configured) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (PlatformConfigService.Segment seg : configured) {
            boolean allowed = lim == null || lim.segmentAllowed(seg.code());
            boolean ready = seg.scansReady();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", seg.code());
            m.put("label", seg.label() != null ? seg.label() : seg.code().toLowerCase());
            m.put("usable", allowed && ready);
            // A segment that cannot be picked always says why, so the dropdown is never silently short.
            if (!allowed) m.put("note", "Your role cannot scan this segment");
            else if (!ready) m.put("note", seg.note() != null && !seg.note().isBlank() ? seg.note() : "Not available yet");
            out.add(m);
        }
        return out;
    }

    /** The chart's timeframe codes as the engine writes them (the registry uses the engine's). */
    public static String engineTf(String chartTf) {
        return "1H".equals(chartTf) ? "1h" : chartTf;
    }

    /** The engine's code as the chart loader writes it. */
    static String chartTf(String engineTf) {
        return "1h".equals(engineTf) ? "1H" : engineTf;
    }

    /** Timeframes of the switched-on clauses of a rule (condition and base filter), as written in the rule. */
    static Set<String> clauseTimeframes(JsonNode rule) {
        Set<String> out = new LinkedHashSet<>();
        collectTf(rule.path("condition"), out);
        collectTf(rule.path("baseFilter"), out);
        return out;
    }

    private static void collectTf(JsonNode n, Set<String> out) {
        if (!n.path("enabled").asBoolean(true)) return;
        if ("condition".equals(n.path("type").asText())) {
            if (n.hasNonNull("tf")) out.add(n.path("tf").asText());
            // A side may name its own timeframe, and that one counts too. This list is what decides
            // whether the data exists and whether the reader's role is allowed the timeframe at all,
            // so a side left out of it would be read anyway - on data nobody checked, past a limit
            // nobody applied. Walked rather than assumed: "left", "right" and "right2" are the only
            // operands a clause has, and each is a flat object.
            for (String side : new String[] { "left", "right", "right2" }) {
                JsonNode op = n.path(side);
                if (op.isObject() && op.hasNonNull("tf")) out.add(op.path("tf").asText());
            }
            return;
        }
        for (JsonNode c : n.path("items")) collectTf(c, out);
    }

    /** The answer when a rule cannot be run on the data there is: a clear status, not an error. */
    private static Map<String, Object> noData(String message, List<String> needs, String segment, String text) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "NO_DATA");
        out.put("message", message);
        out.put("needs", needs);
        out.put("segment", segment);
        out.put("text", text);
        out.put("rows", List.of());
        out.put("checked", 0);
        out.put("met", 0);
        out.put("note", "Shows where your own rule is true on the latest closed candle. Not a buy or sell call. For education only.");
        return out;
    }

    /**
     * What a scan needs before any candle is read: the rule, the stored widths it reads, and the stocks.
     * {@code noData} is set instead when the rule cannot be run on the data there is (a clear status, not an error).
     */
    record Prepared(JsonNode rule, String name, Long strategyId, String segment, String base, List<String> extras,
                    List<String> ignore, RuleLimits.Limits lim, RuleEngine.Check check, String universe,
                    List<String> symbols, boolean cut, Map<String, Object> noData) {
        String tf() { return chartTf(base); }
    }

    /** The candles of one scan: base series, "SYM@width" series, names and the last candle's change and volume. */
    record Candles(List<RuleEngine.Series> data, List<Map<String, Object>> missing, Map<String, String> names, Map<String, Map<String, Object>> quotes) {
        long stocks() { return data.stream().filter(x -> !x.symbol().contains("@")).count(); }
    }

    /**
     * Body: definition (a rule) or strategy_id, universe, symbols (for SINGLE or a hand-picked list),
     * ignored_clauses. {@code owner} is whose list of stocks a watchlist means and whose limits apply.
     */
    Prepared prepare(User u, Map<String, Object> body) {
        Object sid = body == null ? null : body.get("strategy_id");
        JsonNode rule;
        String name;
        Long strategyId = null;
        if (sid != null && !String.valueOf(sid).isBlank()) {
            try { strategyId = Long.parseLong(String.valueOf(sid)); } catch (NumberFormatException e) { throw new IllegalArgumentException("Choose a saved strategy."); }
            RuleStrategyService.Saved s = strategies.usable(u, strategyId);
            rule = s.definition();
            name = s.name();
        } else {
            rule = engine.rule(body == null ? null : body.get("definition"));
            name = "Unsaved rule";
        }
        String segment = "FUTURES".equals(rule.path("segment").asText()) ? "FUTURES" : "CASH";
        // Each clause names its own timeframe; every one must be in the registry with data. Each is traced to
        // the stored candles it is read from (itself, or the stored width it is built from). The shortest of those
        // is the base the scan judges; longer stored widths go along as their own series, so a daily clause
        // reads stored daily candles, never ones built from a few weeks of hourly data.
        Map<String, TimeframeRegistryService.Entry> known = new HashMap<>();
        for (TimeframeRegistryService.Entry e : registry.all(segment)) known.put(e.code(), e);
        List<String> needs = new ArrayList<>();
        Set<String> roots = new LinkedHashSet<>();
        for (String t : clauseTimeframes(rule)) {
            TimeframeRegistryService.Entry e = known.get(t);
            String root = e == null ? null : registry.storedRoot(segment, t);
            TimeframeRegistryService.Entry re = root == null ? null : known.get(root);
            if (e == null || !e.usable() || re == null || !re.usable() || !"STORED".equals(re.kind())) {
                needs.add(TimeframeRegistryService.dataName(t));
                continue;
            }
            roots.add(root);
        }
        RuleLimits.Limits lim = limits.of(u);
        // Role limits set by the Super Admin, checked here for every scan, backtest and alert, whatever the screen offered.
        if (!lim.segmentAllowed(segment))
            throw new IllegalArgumentException("Your role cannot scan the " + ("FUTURES".equals(segment) ? "futures" : "cash") + " segment.");
        List<String> barred = clauseTimeframes(rule).stream().filter(t -> !lim.timeframeAllowed(t)).distinct().toList();
        if (!barred.isEmpty())
            throw new IllegalArgumentException("Your role cannot use " + String.join(", ", barred.stream().map(TimeframeRegistryService::dataName).toList())
                + " candles. Choose another timeframe.");
        if (!needs.isEmpty()) {
            String seg = "FUTURES".equals(segment) ? " futures" : "";
            return new Prepared(rule, name, strategyId, segment, null, List.of(), List.of(), lim, null, null, List.of(), false,
                noData("This rule needs " + String.join(", ", needs) + seg + " data, which is not available. It was not run.", needs, segment, null));
        }
        if (roots.isEmpty()) throw new IllegalArgumentException("Add at least one clause that is switched on.");
        // Whether a scan can run in this segment is configuration now (market_segment, V134), not a
        // constant. The seeded rows match what the constant said, so today nothing changes.
        Optional<String> blocked = platform.whyNotRunnable(segment);
        if (blocked.isPresent())
            return new Prepared(rule, name, strategyId, segment, null, List.of(), List.of(), lim, null, null, List.of(), false,
                noData(blocked.get(), List.of(), segment, null));
        String base = roots.stream().min(Comparator.comparingInt(TimeframeRegistryService::lengthMinutes)).orElseThrow();
        List<String> extras = roots.stream().filter(r -> !r.equals(base)).toList();
        List<String> ignore = new ArrayList<>();
        if (body != null && body.get("ignored_clauses") instanceof List<?> l)
            for (Object o : l) if (String.valueOf(o).matches("[A-Za-z0-9_-]{1,40}")) ignore.add(String.valueOf(o));

        RuleEngine.Check check = engine.check(rule, base, lim, ignore);
        if (!check.errors().isEmpty()) throw new IllegalArgumentException(String.valueOf(check.errors().get(0).get("message")));

        String universe = body != null && body.get("universe") != null ? body.get("universe").toString() : rule.path("universe").asText("NIFTY50");
        if ("ALL".equals(universe)) universe = "NIFTY500";
        if (!UNIVERSES.contains(universe)) throw new IllegalArgumentException("Choose a list of stocks to scan.");
        List<String> picked = new ArrayList<>();
        Object rawSymbols = body != null && body.get("symbols") != null ? body.get("symbols") : null;
        if (rawSymbols instanceof List<?> l) for (Object o : l) picked.add(String.valueOf(o));
        else for (JsonNode s : rule.path("symbols")) picked.add(s.asText());
        List<String> symbols = switch (universe) {
            case "WATCHLIST" -> chart.watchlistSymbols(u.getId());
            case "SINGLE" -> market.universe("SINGLE", picked);
            default -> market.universe(universe, List.of());
        };
        if (symbols.isEmpty())
            throw new IllegalArgumentException("WATCHLIST".equals(universe) ? "Your chart watchlist is empty." : "SINGLE".equals(universe)
                ? "Add at least one stock to scan." : "This list of stocks is not loaded yet. An administrator can fetch it in the Data Warehouse.");
        int most = Math.min(MAX_STOCKS, lim.maxStocks());
        boolean cut = symbols.size() > most;
        if (cut) symbols = symbols.subList(0, most);
        return new Prepared(rule, name, strategyId, segment, base, extras, ignore, lim, check, universe, symbols, cut, null);
    }

    /** Each stock's stored candles for the scan, at most {@code count(width)} per width, ending at {@code before} if given. */
    Candles load(User u, Prepared p, java.util.function.ToIntFunction<String> count, LocalDateTime before) {
        List<RuleEngine.Series> data = new ArrayList<>();
        List<Map<String, Object>> missing = new ArrayList<>();
        Map<String, String> names = new HashMap<>();
        Map<String, Map<String, Object>> quotes = new HashMap<>();
        for (String sym : p.symbols()) {
            try {
                ChartService.StoredLoaded l = chart.loadStored(u, sym, p.base(), count.applyAsInt(p.base()), before);
                if (l.bars().isEmpty()) { missing.add(Map.of("symbol", sym, "problem", "No stored " + TimeframeRegistryService.dataName(p.base()) + " prices.")); continue; }
                data.add(new RuleEngine.Series(l.symbol().symbol(), l.bars(), l.lastPartial()));
                for (String x : p.extras()) {
                    ChartService.StoredLoaded lx = chart.loadStored(u, sym, x, count.applyAsInt(x), before);
                    if (!lx.bars().isEmpty()) data.add(new RuleEngine.Series(l.symbol().symbol() + "@" + x, lx.bars(), lx.lastPartial()));
                }
                names.put(l.symbol().symbol(), l.symbol().name());
                int last = l.bars().size() - (l.lastPartial() ? 2 : 1);
                if (last >= 0) {
                    var b = l.bars().get(last);
                    Double prev = last >= 1 ? l.bars().get(last - 1).close() : null;
                    Map<String, Object> q = new HashMap<>();
                    q.put("volume", b.volume());
                    q.put("change_pct", prev == null || prev == 0 ? null : Math.round((b.close() - prev) / prev * 10000.0) / 100.0);
                    quotes.put(l.symbol().symbol(), q);
                }
            } catch (IllegalArgumentException e) {
                missing.add(Map.of("symbol", sym, "problem", "No stored prices."));
            }
        }
        return new Candles(data, missing, names, quotes);
    }

    /** The Scanner: each stock judged on its latest closed candle. Audited. */
    public Map<String, Object> scan(User u, Map<String, Object> body) {
        return scan(u, body, RuleEngine.PERSON_WAIT_SECONDS, true);
    }

    /**
     * As above. A scheduled alert passes a longer wait for the scan gate and {@code person = false}: the alert
     * audits what it sends, not every check.
     */
    Map<String, Object> scan(User u, Map<String, Object> body, long waitSeconds, boolean person) {
        Prepared p = prepare(u, body);
        if (p.noData() != null) return p.noData();
        // Run frequency: a person's scans (not alerts, not the one-stock debug check) wait as long as the role says.
        if (person && p.symbols().size() > 1) limits.takeScanTurn(u, p.lim());
        Candles c = load(u, p, RuleScanService::candlesFor, null);
        JsonNode result = c.data().isEmpty() ? null : engine.scan(p.rule(), p.base(), p.lim(), p.ignore(), c.data(), waitSeconds);
        List<Map<String, Object>> rows = new ArrayList<>();
        int met = 0, notEnough = 0;
        String asOf = null;
        String runDate = runDate(clock);
        List<String> judged = new ArrayList<>();
        if (result != null) for (JsonNode r : result.path("rows")) judged.add(r.path("symbol").asText());
        Map<String, String> sectorOf = sectors.sectors(judged);
        LocalDate amfiAsOn = amfi.asOn();
        Map<String, String> capOf = amfiAsOn == null ? Map.of() : amfi.categories(judged);
        if (result != null) for (JsonNode r : result.path("rows")) {
            Map<String, Object> row = new LinkedHashMap<>();
            String sym = r.path("symbol").asText();
            row.put("symbol", sym);
            row.put("name", c.names().getOrDefault(sym, sym));
            row.put("met", r.path("met").asBoolean());
            row.put("became_met", r.path("met").asBoolean() && r.path("prevMet").isBoolean() && !r.path("prevMet").asBoolean());
            row.put("candle", r.path("t").isNumber() ? Instant.ofEpochMilli(r.path("t").asLong()).atOffset(ZoneOffset.UTC).toLocalDateTime().toString() : null);
            row.put("close", r.path("close").isNumber() ? r.path("close").asDouble() : null);
            row.put("clauses", r.path("clauses"));
            Map<String, Object> q = c.quotes().getOrDefault(sym, Map.of());
            row.put("change_pct", q.get("change_pct"));
            row.put("volume", q.get("volume"));
            // NSE's industry label where the stock is in a loaded NSE index; null (shown "–") otherwise.
            row.put("sector", sectorOf.get(sym));
            // AMFI's group from the uploaded list; null when the stock is not in it. The whole column reads
            // "Not loaded" when no list has been uploaded (amfi.loaded below), never a guess.
            row.put("market_cap", capOf.get(sym));
            row.put("qualify_date", qualifyDate(r));
            // The run reaches back to the first candle that could be judged: the true start may be earlier.
            row.put("qualify_limited", qualifyDate(r) != null && r.path("sinceLimited").asBoolean(false));
            row.put("run_date", runDate);
            // A clause with an empty value (indicator warm-up, too few candles) cannot be judged: counted, not hidden.
            boolean empty = false;
            for (JsonNode cl : r.path("clauses")) for (JsonNode v : cl.path("values")) if (v.isNull()) empty = true;
            if (r.hasNonNull("problem")) row.put("problem", r.path("problem").asText());
            if (empty || r.hasNonNull("problem")) { row.put("not_enough_data", true); notEnough++; }
            Object cd = row.get("candle");
            if (cd != null && (asOf == null || cd.toString().compareTo(asOf) > 0)) asOf = cd.toString();
            if (r.path("met").asBoolean()) met++;
            rows.add(row);
        }
        rows.sort(Comparator.comparing((Map<String, Object> m) -> !Boolean.TRUE.equals(m.get("met"))).thenComparing(m -> String.valueOf(m.get("symbol"))));

        if (person)
            audit.record(u, "RULE_SCAN_RUN", "rule_strategy", p.strategyId(), p.name(), null,
                Map.of("universe", p.universe(), "timeframe", p.tf(), "segment", p.segment(), "stocks", p.symbols().size(), "met", met));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("text", result == null ? p.check().text() : result.path("text").asText(p.check().text()));
        out.put("status", "OK");
        out.put("timeframe", p.tf());
        out.put("read_timeframe", p.base());
        out.put("also_read", p.extras());
        out.put("timeframes", clauseTimeframes(p.rule()));
        out.put("segment", p.segment());
        out.put("not_enough_data", notEnough);
        out.put("data_as_of", asOf);
        out.put("universe", p.universe());
        out.put("checked", c.stocks());
        out.put("met", met);
        out.put("rows", rows);
        out.put("run_date", runDate);
        Map<String, Object> amfiInfo = new LinkedHashMap<>();
        amfiInfo.put("loaded", amfiAsOn != null);
        amfiInfo.put("as_on", amfiAsOn == null ? null : amfiAsOn.toString());
        out.put("amfi", amfiInfo);
        out.put("sector_source", "NSE index membership (industry); only stocks in a loaded NSE index have one");
        out.put("missing", c.missing());
        out.put("cut_to", p.cut() ? p.symbols().size() : null);
        out.put("warnings", p.check().problems().stream().filter(x -> "warning".equals(x.get("level"))).toList());
        out.put("source", chart.sourceLabel());
        out.put("demo", chart.demoData());
        out.put("data_lag", dataLag.cutoffFor(u).toMap());
        out.put("note", "Shows where your own rule is true on the latest closed candle. Not a buy or sell call. For education only.");
        return out;
    }

    // ── Backtest by date ─────────────────────────────────────────────────────

    /** Longest range a backtest may cover: 60 days on intraday candles, three years on daily ones. */
    static int maxRangeDays(String base) { return TimeframeRegistryService.lengthMinutes(base) >= 1440 ? 1096 : 60; }

    /** Candles read per width for a backtest of {@code days} days: the range plus the scan's usual warm-up. */
    static int backtestCandles(String code, long days) {
        int m = TimeframeRegistryService.lengthMinutes(code);
        long perDay = m >= 1440 ? 1 : (long) Math.ceil(375.0 / m);
        return (int) Math.min(RuleLimits.MAX_CANDLES, (days + 1) * perDay + candlesFor(code));
    }

    static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    /**
     * Backtest Results: on which past closed candles, from one date to another, each stock met the scan. Only
     * which stocks matched and when: no prices afterwards, no profit, loss or win rate. Body as for a scan,
     * plus from and to (yyyy-MM-dd). The data lag of the login applies; a range past it is cut and says so.
     */
    public Map<String, Object> backtest(User u, Map<String, Object> body) {
        LocalDate from = date(body, "from"), to = date(body, "to");
        if (from.isAfter(to)) throw new IllegalArgumentException("Choose a start date on or before the end date.");
        LocalDate today = LocalDate.now(DateUtil.IST);
        if (from.isAfter(today)) throw new IllegalArgumentException("Choose dates in the past.");
        if (to.isAfter(today)) to = today;
        Prepared p = prepare(u, body);
        if (p.noData() != null) return p.noData();
        long days = ChronoUnit.DAYS.between(from, to);
        int maxDays = Math.min(maxRangeDays(p.base()), p.lim().backtestDays(maxRangeDays(p.base()) < 1096));
        if (days + 1 > maxDays)
            throw new IllegalArgumentException("On " + TimeframeRegistryService.dataName(p.base()) + " a backtest covers at most "
                + maxDays + " days for your role. Choose a shorter range.");
        limits.takeScanTurn(u, p.lim());
        LocalDateTime cutoff = chart.until(u);
        String clipped = null;
        LocalDateTime end = to.atTime(23, 59, 59);
        if (cutoff.isBefore(end)) {
            if (cutoff.toLocalDate().isBefore(from))
                throw new IllegalArgumentException("Prices for this login are shown up to " + cutoff.toLocalDate() + ". Choose dates up to then.");
            end = cutoff;
            clipped = cutoff.toLocalDate().toString();
        }
        final long span = days;
        Candles c = load(u, p, code -> backtestCandles(code, span), end);
        long fromMs = from.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli();
        long toMs = end.toInstant(ZoneOffset.UTC).toEpochMilli();
        JsonNode result = c.data().isEmpty() ? null : engine.backtest(p.rule(), p.base(), p.lim(), p.ignore(), c.data(), fromMs, toMs);
        boolean daily = TimeframeRegistryService.lengthMinutes(p.base()) >= 1440;
        TreeMap<String, List<Map<String, Object>>> byTime = new TreeMap<>(Comparator.reverseOrder());
        List<Map<String, Object>> stocks = new ArrayList<>();
        int matches = 0;
        boolean anyMore = false;
        if (result != null) for (JsonNode r : result.path("rows")) {
            String sym = r.path("symbol").asText();
            String name = c.names().getOrDefault(sym, sym);
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("symbol", sym);
            s.put("name", name);
            s.put("times", r.path("hits").size());
            s.put("candles", r.path("candles").asInt());
            s.put("more", r.path("more").asBoolean());
            if (r.hasNonNull("problem")) s.put("problem", r.path("problem").asText());
            List<String> when = new ArrayList<>();
            for (JsonNode h : r.path("hits")) {
                LocalDateTime t = Instant.ofEpochMilli(h.asLong()).atOffset(ZoneOffset.UTC).toLocalDateTime();
                String label = daily ? t.toLocalDate().toString() : t.format(MINUTE);
                when.add(label);
                byTime.computeIfAbsent(label, k -> new ArrayList<>()).add(Map.of("symbol", sym, "name", name));
                matches++;
            }
            s.put("when", when);
            anyMore |= r.path("more").asBoolean();
            stocks.add(s);
        }
        stocks.sort(Comparator.comparing((Map<String, Object> m) -> -((Integer) m.get("times"))).thenComparing(m -> String.valueOf(m.get("symbol"))));
        List<Map<String, Object>> dates = new ArrayList<>();
        for (Map.Entry<String, List<Map<String, Object>>> e : byTime.entrySet()) {
            if (dates.size() >= 500) break;
            e.getValue().sort(Comparator.comparing(m -> String.valueOf(m.get("symbol"))));
            dates.add(Map.of("when", e.getKey(), "count", e.getValue().size(), "stocks", e.getValue()));
        }
        audit.record(u, "RULE_BACKTEST_RUN", "rule_strategy", p.strategyId(), p.name(), null,
            Map.of("universe", p.universe(), "timeframe", p.tf(), "from", from.toString(), "to", to.toString(), "stocks", p.symbols().size(), "matches", matches));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "OK");
        out.put("text", result == null ? p.check().text() : result.path("text").asText(p.check().text()));
        out.put("timeframe", p.tf());
        out.put("read_timeframe", p.base());
        out.put("also_read", p.extras());
        out.put("from", from.toString());
        out.put("to", to.toString());
        out.put("clipped_to", clipped);
        out.put("universe", p.universe());
        out.put("checked", c.stocks());
        out.put("matches", matches);
        out.put("matched_stocks", stocks.stream().filter(s -> (Integer) s.get("times") > 0).count());
        out.put("candles_listed_per_stock_capped", anyMore);
        out.put("dates", dates);
        out.put("stocks", stocks);
        out.put("missing", c.missing());
        out.put("cut_to", p.cut() ? p.symbols().size() : null);
        out.put("source", chart.sourceLabel());
        out.put("data_lag", dataLag.cutoffFor(u).toMap());
        out.put("note", "Shows only which stocks met your filters on each past closed candle. Nothing about prices afterwards: no profit, loss or win rate. Not a buy or sell call. For education only.");
        return out;
    }

    private static LocalDate date(Map<String, Object> body, String key) {
        Object v = body == null ? null : body.get(key);
        try { return LocalDate.parse(String.valueOf(v).trim()); }
        catch (RuntimeException e) { throw new IllegalArgumentException("Choose a " + ("from".equals(key) ? "start" : "end") + " date."); }
    }
}
