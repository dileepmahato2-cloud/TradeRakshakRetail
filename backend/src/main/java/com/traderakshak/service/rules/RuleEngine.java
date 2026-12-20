package com.traderakshak.service.rules;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.service.chart.ChartDataProvider.ChartBar;
import com.traderakshak.service.chart.ChartWords;
import com.traderakshak.service.strategybuilder.SbEngine;
import com.traderakshak.service.strategybuilder.SbException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.Writer;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * The one rule engine, as the server runs it: tools/strategy-builder/src/core/rules.ts built into
 * resources/strategy-builder/engine.mjs. The Chart runs the same code in a Web Worker, so a rule gives
 * the same answer on the chart, in the Scanner and in an alert.
 *
 * <p>A rule is JSON, checked here for size and shape before the engine sees it, and never run as code.
 * The words people type (names, labels, descriptions, formulas) are checked against {@link ChartWords}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RuleEngine {

    /** The largest rule accepted, as JSON text. */
    static final int MAX_JSON = 64 * 1024;
    /** Deepest JSON nesting accepted: the rule's own limit (3 groups) leaves plenty of room. */
    static final int MAX_NESTING = 24;
    public static final List<String> TIMEFRAMES = List.of("1m", "5m", "15m", "30m", "1h", "4h", "1D", "1W", "1M");

    /** 1D, 1W, 1M, or N minutes / N hours up to one session (375 minutes): what the engine accepts. */
    public static boolean knownTimeframe(String code) {
        if ("1D".equals(code) || "1W".equals(code) || "1M".equals(code)) return true;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("([1-9][0-9]{0,3})(m|h)").matcher(code == null ? "" : code);
        return m.matches() && Integer.parseInt(m.group(1)) * ("h".equals(m.group(2)) ? 60 : 1) <= 375;
    }

    private final SbEngine engine;
    private final ObjectMapper mapper;

    /**
     * At most this many scans at once, server-wide. Each scan is one Node process of up to sb.engine.memory_mb,
     * so without a gate fifty people pressing Run would start fifty processes and exhaust a 2 GB server.
     * Fair, so whoever waited longest goes next. Quick rule checks have their own gate in SbEngine.ask.
     */
    static final int SCANS_AT_ONCE = 2;
    /** How long a person's scan waits for a free place before being told to try again. */
    public static final long PERSON_WAIT_SECONDS = 10;
    /** The alert tick waits longer: nobody is watching it, and it runs one rule at a time anyway. */
    public static final long ALERT_WAIT_SECONDS = 120;
    private final Semaphore scans = new Semaphore(SCANS_AT_ONCE, true);

    /** Every place in the scan gate was taken for the whole wait. */
    public static class Busy extends RuntimeException {
        public Busy() { super("The Scanner is busy, try again in a moment."); }
    }

    /** What one check says: the plain-English text, and problems (errors block saving, warnings do not). */
    public record Check(String text, List<Map<String, Object>> problems, boolean engineRan) {
        public List<Map<String, Object>> errors() { return problems.stream().filter(p -> "error".equals(p.get("level"))).toList(); }
    }

    // ── Shape and words ──────────────────────────────────────────────────────

    /** Reads a rule from a request body value; refuses what is not a rule. */
    public JsonNode rule(Object value) {
        if (value == null) throw new IllegalArgumentException("The rule is missing.");
        JsonNode n = value instanceof JsonNode j ? j : mapper.valueToTree(value);
        String text;
        try { text = mapper.writeValueAsString(n); } catch (IOException e) { throw new IllegalArgumentException("The rule could not be read."); }
        if (text.length() > MAX_JSON) throw new IllegalArgumentException("The rule is too large.");
        if (depth(n) > MAX_NESTING) throw new IllegalArgumentException("The rule is nested too deeply.");
        if (!n.isObject() || !"rule".equals(n.path("kind").asText()) || n.path("schemaVersion").asInt() != 1)
            throw new IllegalArgumentException("This is not a rule made with the Strategy Builder.");
        if (!knownTimeframe(n.path("timeframe").asText())) throw new IllegalArgumentException("The rule's timeframe is not known.");
        if (!n.path("condition").isObject() || !"group".equals(n.path("condition").path("type").asText()))
            throw new IllegalArgumentException("The rule has no condition.");
        words(n);
        return n;
    }

    private static int depth(JsonNode n) {
        int d = 0;
        for (JsonNode c : n) d = Math.max(d, depth(c));
        return d + (n.isContainerNode() ? 1 : 0);
    }

    /** The texts people type inside a rule: formulas. Indicator ids and output keys come from the catalogue. */
    static void words(JsonNode n) {
        if (n.isObject()) {
            JsonNode f = n.get("formula");
            if (f != null && f.isTextual()) check(f.asText().replaceAll("(?i)\\.signal\\b", ".average"));
        }
        for (JsonNode c : n) words(c);
    }

    /** Refuses a text with a word the platform never uses, with the agreed message. */
    public static void check(String... texts) {
        for (String t : texts) if (t != null && !ChartWords.allowed(t)) throw new IllegalArgumentException(ChartWords.MESSAGE);
    }

    /** Ids of the enabled clauses of a rule, base filter included. */
    public static int clauseCount(JsonNode rule) {
        int[] n = {0};
        countClauses(rule.path("condition"), n);
        countClauses(rule.path("baseFilter"), n);
        return n[0];
    }

    private static void countClauses(JsonNode g, int[] n) {
        if ("condition".equals(g.path("type").asText())) { if (g.path("enabled").asBoolean(true)) n[0]++; return; }
        if (!g.path("enabled").asBoolean(true)) return;          // a switched-off group counts nothing, as in the engine
        for (JsonNode c : g.path("items")) countClauses(c, n);
    }

    // ── Engine ───────────────────────────────────────────────────────────────

    /**
     * The engine's check. If Node.js is missing on this server the shape and word checks above still
     * hold and the clause count is checked here, so saving works; scans and alerts then say why they cannot run.
     */
    public Check check(JsonNode rule, String baseTf, RuleLimits.Limits limits, List<String> ignore) {
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("op", "rule_check");
        req.put("rule", rule);
        req.put("baseTf", baseTf == null ? rule.path("timeframe").asText() : baseTf);
        req.put("limits", limits.engine());
        req.put("ignore", ignore == null ? List.of() : ignore);
        try {
            JsonNode ok = engine.ask(req);
            List<Map<String, Object>> problems = new ArrayList<>();
            for (JsonNode p : ok.path("problems")) problems.add(mapper.convertValue(p, Map.class));
            return new Check(ok.path("text").asText(""), problems, true);
        } catch (SbException e) {
            if (e.getStatus() != 503) throw new IllegalArgumentException(e.getMessage());
            log.warn("[Rules] Engine not available, rule checked for shape only: {}", e.getMessage());
            List<Map<String, Object>> problems = new ArrayList<>();
            int n = clauseCount(rule);
            if (n == 0) problems.add(Map.of("level", "error", "message", "Add at least one clause to \"when my condition is met\"."));
            if (n > limits.maxClauses()) problems.add(Map.of("level", "error", "message", "A rule may have at most " + limits.maxClauses() + " clauses."));
            return new Check("", problems, false);
        }
    }

    /** One stock's closed and in-progress candles, oldest first. */
    public record Series(String symbol, List<ChartBar> bars, boolean lastPartial) {}

    /**
     * Judges the latest closed candle of each stock. Rows: symbol, met, prevMet (the candle before), t, close,
     * clauses (each with its exact values), problem. A candle still in progress is dropped, never judged.
     */
    public JsonNode scan(JsonNode rule, String baseTf, RuleLimits.Limits limits, List<String> ignore, List<Series> data) {
        return scan(rule, baseTf, limits, ignore, data, PERSON_WAIT_SECONDS);
    }

    /** As above, waiting at most {@code waitSeconds} for a place in the scan gate; {@link Busy} when none came free. */
    public JsonNode scan(JsonNode rule, String baseTf, RuleLimits.Limits limits, List<String> ignore, List<Series> data, long waitSeconds) {
        try {
            if (!scans.tryAcquire(waitSeconds, TimeUnit.SECONDS)) throw new Busy();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Busy();
        }
        try {
            return runScan(rule, baseTf, limits, ignore, data);
        } finally {
            scans.release();
        }
    }

    /**
     * Backtest by date: per stock, the closed-candle times from fromMs to toMs (candle starts, the IST wall clock
     * written as UTC) on which the rule was met. Rows: symbol, hits, candles, more, problem. Uses the scan gate.
     */
    public JsonNode backtest(JsonNode rule, String baseTf, RuleLimits.Limits limits, List<String> ignore, List<Series> data, long fromMs, long toMs) {
        try {
            if (!scans.tryAcquire(PERSON_WAIT_SECONDS, TimeUnit.SECONDS)) throw new Busy();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Busy();
        }
        try {
            Map<String, Object> req = new LinkedHashMap<>();
            req.put("op", "backtest");
            req.put("rule", rule);
            req.put("baseTf", baseTf);
            req.put("limits", limits.engine());
            req.put("ignore", ignore == null ? List.of() : ignore);
            req.put("partial", data.stream().filter(Series::lastPartial).map(Series::symbol).toList());
            req.put("fromMs", fromMs);
            req.put("toMs", toMs);
            return engine.job(req, out -> write(out, data), p -> {}, () -> false);
        } catch (SbException e) {
            throw new IllegalStateException(e.getMessage());
        } finally {
            scans.release();
        }
    }

    private JsonNode runScan(JsonNode rule, String baseTf, RuleLimits.Limits limits, List<String> ignore, List<Series> data) {
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("op", "scan");
        req.put("rule", rule);
        req.put("baseTf", baseTf);
        req.put("limits", limits.engine());
        req.put("ignore", ignore == null ? List.of() : ignore);
        req.put("partial", data.stream().filter(Series::lastPartial).map(Series::symbol).toList());
        try {
            return engine.job(req, out -> write(out, data), p -> {}, () -> false);
        } catch (SbException e) {
            throw new IllegalStateException(e.getMessage());
        }
    }

    /** Price lines: ["TCS",[time ms, open, high, low, close, volume, …]], the IST wall clock written as UTC, as the chart does. */
    static void write(Writer out, List<Series> data) throws IOException {
        StringBuilder line = new StringBuilder();
        for (Series s : data) {
            line.setLength(0);
            line.append("[\"").append(s.symbol().replace("\\", "\\\\").replace("\"", "\\\"")).append("\",[");
            boolean first = true;
            for (ChartBar b : s.bars()) {
                if (!first) line.append(',');
                first = false;
                line.append(b.start().toInstant(ZoneOffset.UTC).toEpochMilli());
                for (double x : new double[]{b.open(), b.high(), b.low(), b.close(), b.volume()}) {
                    line.append(',');
                    if (x == Math.rint(x) && Math.abs(x) < 1e15) line.append((long) x); else line.append(x);
                }
            }
            out.append(line).append("]]\n");
        }
    }

    /** The engine's catalogue for rules: indicators, functions, comparators and the ready-made library. */
    public JsonNode catalog() {
        try { return engine.ask(Map.of("op", "rule_catalog")); }
        catch (SbException e) { throw new IllegalStateException(e.getMessage()); }
    }
}
