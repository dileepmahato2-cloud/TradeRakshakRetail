package com.traderakshak.service.rules;

import com.traderakshak.entity.User;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Scanner Phase 4: role limits as the Super Admin types them, the wait between scans, and the data-quality helpers. */
class ScannerPhase4Test {

    @Test
    void timeframeListsAreCheckedAndEmptyMeansAll() {
        assertThat(RuleLimits.timeframes(List.of("1D", "1h", "15m"))).isEqualTo("1D,1h,15m");
        assertThat(RuleLimits.timeframes("1D, 1W")).isEqualTo("1D,1W");
        assertThat(RuleLimits.timeframes(List.of())).isNull();
        assertThat(RuleLimits.timeframes("all")).isNull();
        assertThat(RuleLimits.timeframes(null)).isNull();
        assertThatThrownBy(() -> RuleLimits.timeframes(List.of("1D", "7x"))).hasMessageContaining("\"7x\"");
        assertThatThrownBy(() -> RuleLimits.timeframes("1D; DROP TABLE users")).hasMessageContaining("not a timeframe");
    }

    @Test
    void segmentsAreCashFuturesOrBoth() {
        assertThat(RuleLimits.segments(List.of("cash"))).isEqualTo("CASH");
        assertThat(RuleLimits.segments(List.of("FUTURES", "CASH"))).isNull();
        assertThat(RuleLimits.segments(List.of())).isNull();
        assertThatThrownBy(() -> RuleLimits.segments(List.of("COMMODITY"))).hasMessageContaining("CASH or FUTURES");
    }

    @Test
    void storedListsReadBack() {
        assertThat(RuleLimits.csv("1D,1h")).containsExactly("1D", "1h");
        assertThat(RuleLimits.csv("")).isNull();
        assertThat(RuleLimits.csv(null)).isNull();
        RuleLimits.Limits lim = new RuleLimits.Limits("STUDENT", 20, 10, 5, 100, 10, 3, Set.of("1D"), Set.of("CASH"), 30, 365);
        assertThat(lim.timeframeAllowed("1D")).isTrue();
        assertThat(lim.timeframeAllowed("1h")).isFalse();
        assertThat(lim.segmentAllowed("FUTURES")).isFalse();
        assertThat(lim.backtestDays(true)).isEqualTo(30);
        assertThat(lim.backtestDays(false)).isEqualTo(365);
        RuleLimits.Limits open = new RuleLimits.Limits("ADMIN", 100, 20, 10);
        assertThat(open.timeframeAllowed("5m")).isTrue();
        assertThat(open.segmentAllowed("FUTURES")).isTrue();
        assertThat(open.toMap()).containsEntry("allowed_timeframes", null).containsEntry("max_stocks_per_scan", 500);
    }

    @Test
    void aSecondScanTooSoonWaitsAndOthersAreNotHeldUp() {
        RuleLimits limits = new RuleLimits(null, null);
        RuleLimits.Limits lim = new RuleLimits.Limits("STUDENT", 20, 10, 5, 100, 60, 3, null, null, 30, 365);
        User a = new User(); a.setId(1L);
        User b = new User(); b.setId(2L);
        limits.takeScanTurn(a, lim);
        assertThatThrownBy(() -> limits.takeScanTurn(a, lim)).hasMessageContaining("one scan every 60 seconds").hasMessageContaining("Try again in");
        limits.takeScanTurn(b, lim);                                                      // another person is not held up
        RuleLimits.Limits none = new RuleLimits.Limits("ADMIN", 100, 20, 10);
        limits.takeScanTurn(a, none);                                                     // a role with no wait
        limits.takeScanTurn(a, none);
    }

    @Test
    void dataQualityHelpers() {
        assertThat(CandleQualityService.perSession(60)).isEqualTo(7);      // 09:15 … 15:15, the last one short
        assertThat(CandleQualityService.perSession(5)).isEqualTo(75);
        assertThat(CandleQualityService.perSession(1)).isEqualTo(375);
        assertThat(CandleQualityService.perSession(75)).isEqualTo(5);
        assertThat(CandleQualityService.ratioName(0.5)).contains("1:2");
        assertThat(CandleQualityService.ratioName(0.101)).contains("1:10");
        assertThat(CandleQualityService.ratioName(0.66)).contains("bonus");
        assertThat(CandleQualityService.ratioName(0.62)).isNull();
        assertThat(CandleQualityService.maxDays("1D")).isEqualTo(366);
        assertThat(CandleQualityService.maxDays("5m")).isEqualTo(60);
    }
}
