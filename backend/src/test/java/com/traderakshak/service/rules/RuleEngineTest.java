package com.traderakshak.service.rules;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.service.AppConfigService;
import com.traderakshak.service.chart.ChartDataProvider.ChartBar;
import com.traderakshak.service.chart.ChartWords;
import com.traderakshak.service.strategybuilder.SbEngine;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.StringWriter;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

import static org.assertj.core.api.Assertions.*;

/**
 * The server's side of the shared rule engine: shape and word checks in Java, and the engine itself run
 * through Node (skipped where Node is not installed). The engine's own tests (tools/strategy-builder,
 * tests/rules.test.ts) cover every operator, timeframe, n candles ago, groups, Base Filter, no-repaint
 * and the 20-stock agreement of chart and scan.
 */
class RuleEngineTest {

    static final ObjectMapper M = new ObjectMapper();
    static final RuleLimits.Limits LIMITS = new RuleLimits.Limits("STUDENT", 20, 10, 5);

    static RuleEngine engine() {
        AppConfigService settings = Mockito.mock(AppConfigService.class);
        Mockito.when(settings.getString(Mockito.anyString(), Mockito.anyString())).thenAnswer(i -> i.getArgument(1));
        Mockito.when(settings.getInt(Mockito.anyString(), Mockito.anyInt())).thenAnswer(i -> i.getArgument(1));
        return new RuleEngine(new SbEngine(settings, M), M);
    }

    static boolean nodeInstalled() {
        try { return new ProcessBuilder("node", "--version").start().waitFor() == 0; } catch (Exception e) { return false; }
    }

    /** close {cmp} value, on the chart's timeframe. */
    static Map<String, Object> clause(String id, String cmp, double value) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("type", "condition"); c.put("id", id);
        c.put("left", Map.of("kind", "indicator", "id", "CLOSE", "output", "value", "params", Map.of()));
        c.put("cmp", cmp);
        c.put("right", Map.of("kind", "value", "value", value));
        c.put("tf", "1D"); c.put("candle", "completed"); c.put("offset", 0); c.put("enabled", true);
        return c;
    }

    static Map<String, Object> rule(List<Map<String, Object>> clauses) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("schemaVersion", 1); r.put("kind", "rule"); r.put("timeframe", "1D"); r.put("universe", "SINGLE"); r.put("symbols", List.of());
        r.put("baseFilter", Map.of("type", "group", "id", "b", "op", "AND", "enabled", true, "joins", List.of(), "items", List.of()));
        r.put("condition", Map.of("type", "group", "id", "g", "op", "AND", "enabled", true, "joins", Collections.nCopies(clauses.size(), "AND"), "items", clauses));
        return r;
    }

    static List<ChartBar> bars(double... closes) {
        List<ChartBar> out = new ArrayList<>();
        LocalDate d = LocalDate.of(2026, 11, 2);
        for (double c : closes) {
            while (d.getDayOfWeek().getValue() > 5) d = d.plusDays(1);
            out.add(new ChartBar(d.atStartOfDay(), c, c + 1, c - 1, c, 1000));
            d = d.plusDays(1);
        }
        return out;
    }

    // ── Shape and words (no Node needed) ──────────────────────────────────────

    @Test
    void refusesWhatIsNotARule() {
        RuleEngine e = engine();
        assertThatThrownBy(() -> e.rule(null)).hasMessageContaining("missing");
        assertThatThrownBy(() -> e.rule(Map.of("kind", "strategy"))).hasMessageContaining("not a rule");
        Map<String, Object> r = rule(List.of(clause("a", "gt", 1)));
        r.put("timeframe", "7D");
        assertThatThrownBy(() -> e.rule(r)).hasMessageContaining("timeframe");
    }

    @Test
    void refusesAForbiddenWordInAFormula() {
        Map<String, Object> c = clause("a", "gt", 1);
        c.put("right", Map.of("kind", "formula", "formula", "Close * 1 + Target"));
        assertThatThrownBy(() -> engine().rule(rule(List.of(c)))).hasMessage(ChartWords.MESSAGE);
        // MACD's average line written the old way is not a typed word
        c.put("right", Map.of("kind", "formula", "formula", "MACD(12,26,9).signal"));
        assertThatCode(() -> engine().rule(rule(List.of(c)))).doesNotThrowAnyException();
    }

    @Test
    void refusesARuleTooLargeOrTooDeep() {
        Map<String, Object> deep = new HashMap<>(Map.of("x", 1));
        for (int i = 0; i < 30; i++) deep = new HashMap<>(Map.of("x", deep));
        Map<String, Object> r = rule(List.of(clause("a", "gt", 1)));
        r.put("extra", deep);
        assertThatThrownBy(() -> engine().rule(r)).hasMessageContaining("nested too deeply");
        Map<String, Object> big = rule(List.of(clause("a", "gt", 1)));
        big.put("extra", "x".repeat(70_000));
        assertThatThrownBy(() -> engine().rule(big)).hasMessageContaining("too large");
    }

    @Test
    void countsEnabledClausesInConditionAndBaseFilter() {
        Map<String, Object> off = clause("c", "gt", 1);
        off.put("enabled", false);
        Map<String, Object> r = rule(List.of(clause("a", "gt", 1), clause("b", "lt", 5), off));
        r.put("baseFilter", Map.of("type", "group", "id", "b", "op", "AND", "enabled", true, "joins", List.of("AND"), "items", List.of(clause("d", "gt", 0))));
        assertThat(RuleEngine.clauseCount(M.valueToTree(r))).isEqualTo(3);
    }

    @Test
    void writesCandlesAsTheChartDoes() throws Exception {
        StringWriter w = new StringWriter();
        RuleEngine.write(w, List.of(new RuleEngine.Series("A\"B", List.of(new ChartBar(LocalDateTime.of(2026, 12, 8, 9, 15), 10.5, 11, 10, 10.75, 1200)), false)));
        // the IST wall clock written as UTC milliseconds
        assertThat(w.toString()).isEqualTo("[\"A\\\"B\",[1796721300000,10.5,11,10,10.75,1200]]\n");
    }

    @Test
    void becameMetNeedsTheCandleBeforeToBeNotMet() throws Exception {
        assertThat(ConditionAlertService.becameMet(M.readTree("{\"met\":true,\"prevMet\":false,\"t\":1}"))).isTrue();
        assertThat(ConditionAlertService.becameMet(M.readTree("{\"met\":true,\"prevMet\":true,\"t\":1}"))).isFalse();
        assertThat(ConditionAlertService.becameMet(M.readTree("{\"met\":true,\"prevMet\":null,\"t\":1}"))).isFalse();
        assertThat(ConditionAlertService.becameMet(M.readTree("{\"met\":false,\"prevMet\":false,\"t\":1}"))).isFalse();
    }

    @Test
    void markerStyleIsCheckedAndTheLabelDefaultsToTheName() {
        ConditionMarkerService s = new ConditionMarkerService(null, M, null, null, null, null, null, null, null);
        JsonNode st = s.style(Map.of(), "Close above twenty");
        assertThat(st.path("label").asText()).isEqualTo("Close above ");
        assertThat(st.path("shape").asText()).isEqualTo("arrow_up");
        assertThat(st.path("colour").asText()).isEqualTo("#3b82f6");
        assertThat(s.style(Map.of("shape", "diamond", "position", "on", "colour", "#ABCDEF", "label", "RSI 30"), "x").path("colour").asText()).isEqualTo("#abcdef");
        assertThatThrownBy(() -> s.style(Map.of("shape", "star"), "x")).hasMessageContaining("Choose one of");
        assertThatThrownBy(() -> s.style(Map.of("colour", "red"), "x")).hasMessageContaining("colour");
        assertThatThrownBy(() -> s.style(Map.of("label", "Thirteen chars"), "x")).hasMessageContaining("12 characters");
        assertThatThrownBy(() -> s.style(Map.of("label", "Bullish"), "x")).hasMessage(ChartWords.MESSAGE);
        assertThatThrownBy(() -> ConditionMarkerService.name(Map.of("name", "Entry point"))).hasMessage(ChartWords.MESSAGE);
    }

    @Test
    void scansAreGatedServerWide() throws Exception {
        // Two scans hold the gate (the engine is blocked inside job); the third person is told the Scanner is busy.
        SbEngine sb = Mockito.mock(SbEngine.class);
        java.util.concurrent.CountDownLatch inside = new java.util.concurrent.CountDownLatch(2);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        Mockito.when(sb.job(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any())).thenAnswer(x -> {
            inside.countDown();
            release.await(10, java.util.concurrent.TimeUnit.SECONDS);
            return M.readTree("{\"rows\":[]}");
        });
        RuleEngine re = new RuleEngine(sb, M);
        JsonNode rule = M.readTree("{}");
        RuleLimits.Limits lim = new RuleLimits.Limits("STUDENT", 20, 10, 5);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            for (int i = 0; i < RuleEngine.SCANS_AT_ONCE; i++) pool.submit(() -> re.scan(rule, "1d", lim, List.of(), List.of(), 5));
            assertThat(inside.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(() -> re.scan(rule, "1d", lim, List.of(), List.of(), 0))
                .isInstanceOf(RuleEngine.Busy.class).hasMessage("The Scanner is busy, try again in a moment.");
            release.countDown();
            pool.shutdown();
            assertThat(pool.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThat(re.scan(rule, "1d", lim, List.of(), List.of(), 0).path("rows").isArray()).isTrue();   // places freed
        } finally { pool.shutdownNow(); }
    }

    @Test
    void conditionAlertsUseTheAgreedFormatWithRule() {
        List<String> parts = com.traderakshak.service.chart.ChartAlertService.messages("Rule", "Close over EMA 20",
            List.of(new com.traderakshak.service.chart.ChartAlertService.Hit("RELIANCE", "Reliance Industries", LocalDateTime.of(2026, 12, 18, 0, 0), 1367.0)), "1D");
        assertThat(parts).hasSize(1);
        assertThat(parts.get(0)).startsWith("This is not a buy or sell call. It is only for education purpose.\n\nDate: 18 Dec 2026\nRule: Close over EMA 20")
            .contains("Stock name: Reliance Industries").contains("Symbol: RELIANCE").contains("Time: 15:30 IST").contains("Price: Rs. 1,367.00");
    }

    // ── The engine through Node ──────────────────────────────────────────────

    @Test
    void engineChecksClauseLimitsAndIgnoredClauses() {
        Assumptions.assumeTrue(nodeInstalled(), "Node.js is not installed here");
        RuleEngine e = engine();
        JsonNode ok = e.rule(rule(List.of(clause("a", "gt", 100))));
        RuleEngine.Check c = e.check(ok, "1D", LIMITS, List.of());
        assertThat(c.engineRan()).isTrue();
        assertThat(c.errors()).isEmpty();
        assertThat(c.text()).contains("100");

        List<Map<String, Object>> many = new ArrayList<>();
        for (int i = 0; i < 11; i++) many.add(clause("c" + i, "gt", i));
        assertThat(e.check(e.rule(rule(many)), "1D", LIMITS, List.of()).errors()).isNotEmpty();

        Map<String, Object> unknown = clause("u", "gt", 1);
        unknown.put("left", Map.of("kind", "indicator", "id", "SECTOR_PE", "output", "value", "params", Map.of()));
        JsonNode withUnknown = e.rule(rule(List.of(clause("a", "gt", 100), unknown)));
        assertThat(e.check(withUnknown, "1D", LIMITS, List.of()).errors()).extracting(p -> String.valueOf(p.get("message"))).anyMatch(m -> m.contains("SECTOR_PE"));
        assertThat(e.check(withUnknown, "1D", LIMITS, List.of("u")).errors()).isEmpty();      // the "ignore" choice
    }

    @Test
    void engineScanJudgesTheLatestClosedCandleAndTheOneBefore() {
        Assumptions.assumeTrue(nodeInstalled(), "Node.js is not installed here");
        RuleEngine e = engine();
        JsonNode r = e.rule(rule(List.of(clause("a", "gt", 100))));
        JsonNode res = e.scan(r, "1D", LIMITS, List.of(), List.of(
            new RuleEngine.Series("BECAME", bars(90, 95, 99, 101), false),          // met now, not before
            new RuleEngine.Series("STAYED", bars(105, 106, 107, 108), false),       // met now and before
            new RuleEngine.Series("PARTIAL", bars(90, 95, 99, 150), true)));        // the 150 candle is in progress: not judged
        Map<String, JsonNode> rows = new HashMap<>();
        for (JsonNode row : res.path("rows")) rows.put(row.path("symbol").asText(), row);
        assertThat(ConditionAlertService.becameMet(rows.get("BECAME"))).isTrue();
        assertThat(rows.get("STAYED").path("met").asBoolean()).isTrue();
        assertThat(ConditionAlertService.becameMet(rows.get("STAYED"))).isFalse();
        assertThat(rows.get("PARTIAL").path("met").asBoolean()).isFalse();
        assertThat(rows.get("PARTIAL").path("close").asDouble()).isEqualTo(99.0);
        assertThat(rows.get("BECAME").path("clauses").get(0).path("met").asBoolean()).isTrue();
    }
}
