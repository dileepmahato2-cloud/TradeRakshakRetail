package com.traderakshak.service.rules;

import com.traderakshak.service.chart.ChartAlertService;
import com.traderakshak.service.qsw.QswMessages;
import com.traderakshak.util.DateUtil;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Scanner Phase 3: when scan alerts run, their message, clone names and backtest ranges. */
class ScannerPhase3Test {

    private static ScanAlertService.Alert alert(String tf, String schedule, LocalTime runAt, int delay, LocalDateTime lastRun) {
        return new ScanAlertService.Alert(1, 2, 3, tf, false, true, true, "NIFTY50", List.of(), schedule, runAt, delay,
            lastRun == null ? null : lastRun.atZone(DateUtil.IST).toInstant(), null, null, "NEW", null, false, false);
    }

    // Friday 2026-12-18
    private static LocalDateTime fri(int h, int m, int s) { return LocalDateTime.of(2026, 12, 18, h, m, s); }

    @Test
    void anHourlyAlertRunsOnceAfterEachCandleClosesPlusTheDelay() {
        // 1h candles: 09:15-10:15, 10:15-11:15 … the last one 15:15-15:30.
        assertThat(ScanAlertService.due(alert("1h", "CANDLE", null, 20, null), fri(10, 15, 10))).isFalse();   // before 10:15:20
        assertThat(ScanAlertService.due(alert("1h", "CANDLE", null, 20, null), fri(10, 15, 20))).isTrue();
        assertThat(ScanAlertService.due(alert("1h", "CANDLE", null, 20, fri(10, 15, 21)), fri(10, 50, 0))).isFalse(); // same candle
        assertThat(ScanAlertService.due(alert("1h", "CANDLE", null, 20, fri(10, 15, 21)), fri(11, 15, 25))).isTrue();
        assertThat(ScanAlertService.due(alert("1h", "CANDLE", null, 20, fri(15, 15, 30)), fri(15, 30, 20))).isTrue();  // the short last candle
        assertThat(ScanAlertService.due(alert("1h", "CANDLE", null, 20, fri(15, 30, 21)), fri(18, 0, 0))).isFalse();
        assertThat(ScanAlertService.due(alert("1h", "CANDLE", null, 20, null), fri(9, 40, 0))).isFalse();      // no candle closed yet
        assertThat(ScanAlertService.due(alert("1h", "CANDLE", null, 20, null), LocalDateTime.of(2026, 12, 19, 11, 0))).isFalse(); // Saturday
    }

    @Test
    void aFiveMinuteAlertFollowsFiveMinuteCandles() {
        assertThat(ScanAlertService.lastClose(fri(9, 31, 0), 5)).isEqualTo(fri(9, 30, 0));
        assertThat(ScanAlertService.lastClose(fri(9, 17, 0), 5)).isNull();
        assertThat(ScanAlertService.lastClose(fri(16, 0, 0), 5)).isEqualTo(fri(15, 30, 0));
        assertThat(ScanAlertService.due(alert("5m", "CANDLE", null, 20, fri(9, 30, 20)), fri(9, 35, 19))).isFalse();
        assertThat(ScanAlertService.due(alert("5m", "CANDLE", null, 20, fri(9, 30, 20)), fri(9, 35, 20))).isTrue();
    }

    @Test
    void aDailyScheduleRunsOnceEachWeekdayAtItsTime() {
        LocalTime at = LocalTime.of(16, 0);
        assertThat(ScanAlertService.due(alert("1D", "DAILY", at, 0, null), fri(15, 59, 0))).isFalse();
        assertThat(ScanAlertService.due(alert("1D", "DAILY", at, 0, null), fri(16, 0, 0))).isTrue();
        assertThat(ScanAlertService.due(alert("1D", "DAILY", at, 0, fri(16, 0, 5)), fri(17, 0, 0))).isFalse();
        assertThat(ScanAlertService.due(alert("1D", "DAILY", at, 0, fri(16, 0, 5)), LocalDateTime.of(2026, 12, 21, 16, 0))).isTrue();   // Monday
        assertThat(ScanAlertService.due(alert("1D", "DAILY", at, 0, null), LocalDateTime.of(2026, 12, 20, 16, 30))).isFalse();       // Sunday
    }

    @Test
    void aDailyCandleAlertChecksHourlyAfterTheCloseUntilTheCandleIsIn() {
        assertThat(ScanAlertService.due(alert("1D", "CANDLE", null, 20, null), fri(14, 0, 0))).isFalse();
        assertThat(ScanAlertService.due(alert("1D", "CANDLE", null, 20, null), fri(15, 31, 0))).isTrue();
        assertThat(ScanAlertService.due(alert("1D", "CANDLE", null, 20, fri(15, 31, 0)), fri(16, 0, 0))).isFalse();
        assertThat(ScanAlertService.due(alert("1D", "CANDLE", null, 20, fri(15, 31, 0)), fri(16, 31, 0))).isTrue();
        assertThat(ScanAlertService.due(alert("1D", "CANDLE", null, 20, fri(23, 0, 0)), LocalDateTime.of(2026, 12, 19, 8, 0))).isTrue();
    }

    @Test
    void theAlertMessageStartsWithTheDisclaimerAndNamesTheCandleClose() {
        var hits = List.of(new ChartAlertService.Hit("TCS", "Tata Consultancy", LocalDateTime.of(2026, 12, 18, 14, 15), 3300.5),
            new ChartAlertService.Hit("INFY", "Infosys", LocalDateTime.of(2026, 12, 18, 15, 15), 1500));
        List<String> parts = ScanAlertService.messages("Weekly trend conditions", hits, 60);
        assertThat(parts).hasSize(1);
        assertThat(parts.get(0)).startsWith(QswMessages.DISCLAIMER).contains("Scan: Weekly trend conditions").contains("15:15").contains("15:30");
        assertThat(com.traderakshak.service.chart.ChartWords.allowed(parts.get(0).replace(QswMessages.DISCLAIMER, ""))).isTrue();
        assertThatThrownBy(() -> ScanAlertService.messages("Buy now", hits, 60)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void sayWhenInPlainWords() {
        assertThat(ScanAlertService.whenText(alert("1h", "CANDLE", null, 20, null))).isEqualTo("After each 1 hour candle closes, plus 20 seconds");
        assertThat(ScanAlertService.whenText(alert("1D", "DAILY", LocalTime.of(16, 5), 0, null))).isEqualTo("Each weekday at 16:05 IST");
    }

    @Test
    void aCopyGetsAFreeNameWithinSixtyCharacters() {
        assertThat(RuleStrategyService.copyName("Moving average cross", Set.of())).isEqualTo("Moving average cross (copy)");
        assertThat(RuleStrategyService.copyName("Moving average cross", Set.of("moving average cross (copy)"))).isEqualTo("Moving average cross (copy 2)");
        String longName = "A".repeat(60);
        assertThat(RuleStrategyService.copyName(longName, Set.of())).hasSize(60).endsWith(" (copy)");
    }

    @Test
    void backtestRangesDependOnTheCandles() {
        assertThat(RuleScanService.maxRangeDays("1D")).isEqualTo(1096);
        assertThat(RuleScanService.maxRangeDays("1h")).isEqualTo(60);
        assertThat(RuleScanService.backtestCandles("1D", 30)).isEqualTo(31 + 600);
        assertThat(RuleScanService.backtestCandles("1h", 59)).isEqualTo(60 * 7 + 600);
        assertThat(RuleScanService.backtestCandles("1m", 59)).isEqualTo(RuleLimits.MAX_CANDLES);
    }
}
