package com.traderakshak.service.rules;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The registry names widths from what is stored, so a width added later needs no code change. */
class TimeframeRegistryServiceTest {

    @Test
    void namesAnyStoredWidthFromItsMinutes() {
        assertThat(TimeframeRegistryService.codeFor(1)).isEqualTo("1m");
        assertThat(TimeframeRegistryService.codeFor(5)).isEqualTo("5m");
        assertThat(TimeframeRegistryService.codeFor(3)).isEqualTo("3m");     // not in any list in code
        assertThat(TimeframeRegistryService.codeFor(60)).isEqualTo("1h");
        assertThat(TimeframeRegistryService.codeFor(180)).isEqualTo("3h");
        assertThat(TimeframeRegistryService.codeFor(0)).isNull();
        assertThat(TimeframeRegistryService.codeFor(1440)).isNull();          // daily comes from candle_mode DAILY
    }

    @Test
    void ordersWidthsByLengthAndLabelsThem() {
        List<String> codes = List.of("1M", "1h", "5m", "1W", "1D", "3h", "1m");
        assertThat(codes.stream().sorted((a, b) -> Integer.compare(TimeframeRegistryService.lengthMinutes(a), TimeframeRegistryService.lengthMinutes(b))).toList())
            .containsExactly("1m", "5m", "1h", "3h", "1D", "1W", "1M");
        assertThat(TimeframeRegistryService.label("5m")).isEqualTo("5 minutes");
        assertThat(TimeframeRegistryService.label("1m")).isEqualTo("1 minute");
        assertThat(TimeframeRegistryService.label("1h")).isEqualTo("1 hour");
        assertThat(TimeframeRegistryService.dataName("5m")).isEqualTo("5-minute");
        assertThat(TimeframeRegistryService.dataName("1h")).isEqualTo("1-hour");
        assertThat(TimeframeRegistryService.dataName("1D")).isEqualTo("daily");
        assertThat(TimeframeRegistryService.label("2h")).isEqualTo("2 hours");
        assertThat(TimeframeRegistryService.label("1W")).isEqualTo("Weekly");
        assertThatThrownBy(() -> TimeframeRegistryService.lengthMinutes("5x")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void readsTheTimeframesOfSwitchedOnClausesOnly() throws Exception {
        var rule = new ObjectMapper().readTree("""
            {"condition":{"type":"group","enabled":true,"items":[
               {"type":"condition","enabled":true,"tf":"1W"},
               {"type":"condition","enabled":false,"tf":"5m"},
               {"type":"group","enabled":false,"items":[{"type":"condition","enabled":true,"tf":"30m"}]},
               {"type":"group","enabled":true,"items":[{"type":"condition","enabled":true,"tf":"1D"}]}]},
             "baseFilter":{"type":"group","enabled":true,"items":[{"type":"condition","enabled":true,"tf":"1h"}]}}""");
        assertThat(RuleScanService.clauseTimeframes(rule)).containsExactly("1W", "1D", "1h");
    }

    @Test
    void readsTheTimeframeASideNamesForItself() throws Exception {
        // A clause may read its right side on its own timeframe. This list decides whether the data
        // exists AND whether the reader's role is allowed that timeframe, so a side left out of it
        // would be read anyway: on unchecked data, past an unapplied limit. The clause here is
        // judged on daily candles but compares against a weekly high, which must appear.
        var rule = new ObjectMapper().readTree("""
            {"condition":{"type":"group","enabled":true,"items":[
               {"type":"condition","enabled":true,"tf":"1D",
                "left":{"kind":"indicator","id":"CLOSE"},
                "right":{"kind":"indicator","id":"MAX","tf":"1W","offset":1}},
               {"type":"condition","enabled":true,"tf":"1D",
                "left":{"kind":"indicator","id":"CLOSE"},
                "right":{"kind":"value","value":100},
                "right2":{"kind":"indicator","id":"HIGH","tf":"1M"}},
               {"type":"condition","enabled":false,"tf":"1D",
                "right":{"kind":"indicator","id":"LOW","tf":"5m"}}]}}""");
        assertThat(RuleScanService.clauseTimeframes(rule))
            .containsExactlyInAnyOrder("1D", "1W", "1M")
            .doesNotContain("5m");   // the switched-off clause is still skipped whole
    }

    @Test
    void mapsBetweenEngineAndChartCodes() {
        assertThat(RuleScanService.chartTf("1h")).isEqualTo("1H");
        assertThat(RuleScanService.chartTf("1D")).isEqualTo("1D");
        assertThat(RuleScanService.engineTf("1H")).isEqualTo("1h");
        assertThat(RuleScanService.engineTf("5m")).isEqualTo("5m");
    }

    @Test
    void buildsWidthsFromTheLargestStoredWidthThatDividesThem() {
        var d = TimeframeRegistryService.derivedWidths(List.of("5m", "1h", "1D"));
        assertThat(d).containsEntry("15m", "5m").containsEntry("30m", "5m").containsEntry("2h", "1h").containsEntry("3h", "1h")
            .containsEntry("75m", "5m").doesNotContainKey("1h").doesNotContainKey("5m").doesNotContainKey("3m").doesNotContainKey("1D");
        // No daily candles stored: daily is built from the longest stored intraday width.
        assertThat(TimeframeRegistryService.derivedWidths(List.of("1m", "1h"))).containsEntry("1D", "1h").containsEntry("3m", "1m");
        assertThat(TimeframeRegistryService.derivedWidths(List.of("1D"))).isEmpty();
    }

    @Test
    void followsBuiltFromBuiltBackToStoredCandles() {
        var sources = java.util.Map.of("1W", "1D", "1D", "1h", "2h", "1h");
        assertThat(TimeframeRegistryService.root("1W", sources)).isEqualTo("1h");
        assertThat(TimeframeRegistryService.root("1h", sources)).isEqualTo("1h");
        assertThat(TimeframeRegistryService.root("loop", java.util.Map.of("loop", "loop"))).isEqualTo("loop");
    }

    @Test
    void acceptsAnyWidthUpToOneSession() {
        assertThat(RuleEngine.knownTimeframe("10m")).isTrue();
        assertThat(RuleEngine.knownTimeframe("3h")).isTrue();
        assertThat(RuleEngine.knownTimeframe("1M")).isTrue();
        assertThat(RuleEngine.knownTimeframe("7h")).isFalse();
        assertThat(RuleEngine.knownTimeframe("0m")).isFalse();
        assertThat(RuleEngine.knownTimeframe("5x")).isFalse();
    }

    @Test
    void readsAboutSixtySessionsOfIntradayAndSixHundredDays() {
        assertThat(RuleScanService.candlesFor("1D")).isEqualTo(600);
        assertThat(RuleScanService.candlesFor("1h")).isEqualTo(600);
        assertThat(RuleScanService.candlesFor("5m")).isEqualTo(4500);
        assertThat(RuleScanService.candlesFor("1m")).isEqualTo(7500);
    }
    private static TimeframeRegistryService.Entry tf(String code, boolean hasData, boolean enabled) {
        return new TimeframeRegistryService.Entry("CASH", code, TimeframeRegistryService.label(code),
            TimeframeRegistryService.lengthMinutes(code), "STORED", null, null, null, 0, 0, hasData, enabled, null);
    }

    
    @Test
    void offersEveryLoadedWidthForAlerts_narrowestFirst_inTheChartsSpelling() {
        List<TimeframeRegistryService.Entry> entries = List.of(
            tf("1D", true, true), tf("5m", true, true), tf("1h", true, true), tf("1W", true, true));
        assertThat(TimeframeRegistryService.alertTimeframes(entries)).containsExactly("5m", "1H", "1D", "1W");
    }

    
    @Test
    void leavesOutAWidthWithNoDataOrSwitchedOff() {
        List<TimeframeRegistryService.Entry> entries = List.of(
            tf("1D", true, true), tf("5m", false, true), tf("1h", true, false));
        assertThat(TimeframeRegistryService.alertTimeframes(entries)).containsExactly("1D");
    }

    
    @Test
    void aNewWidthIsOfferedWithNoCodeChange() {
        // 5-minute data arrives later: it appears purely because the registry row says it has data.
        assertThat(TimeframeRegistryService.alertTimeframes(List.of(tf("1D", true, true)))).containsExactly("1D");
        assertThat(TimeframeRegistryService.alertTimeframes(List.of(tf("1D", true, true), tf("5m", true, true))))
            .containsExactly("5m", "1D");
    }

    
    @Test
    void namesTheLoadedWidthsWhenOneIsRefused() {
        assertThat(TimeframeRegistryService.alertTimeframeProblem(List.of(tf("1D", true, true), tf("1h", true, true))))
            .isEqualTo("Alerts run on candles that are loaded: 1-hour, daily.");
        assertThat(TimeframeRegistryService.alertTimeframeProblem(List.of(tf("1D", false, true))))
            .isEqualTo("No candles are loaded yet, so an alert cannot run.");
    }

}
