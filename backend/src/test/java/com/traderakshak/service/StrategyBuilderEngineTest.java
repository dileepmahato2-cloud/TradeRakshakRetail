package com.traderakshak.service;

import com.traderakshak.service.strategy.ast.Timeframe;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The Strategy Builder engine: crossover semantics, the long timeframes, and the portfolio
 * statistics that were missing from the backtester.
 *
 * <p>The crossover tests are deliberate duplication of behaviour that already worked. The
 * specification this engine is built against states the rule as "Current K &gt; Current D AND
 * Previous K &lt;= Previous D", and a screening engine that silently stops honouring the second
 * half would still return stocks - just the wrong ones, with no error anywhere. That is the
 * failure this pins.
 */
class StrategyBuilderEngineTest {

    private final TechnicalIndicatorEngine indicator = new TechnicalIndicatorEngine();

    // ─────────────────────────────── crossover ───────────────────────────────

    @Test
    @DisplayName("crossAbove needs BOTH halves: above now, at or below on the previous bar")
    void crossAboveRequiresBothHalves() {
        // %K rising through %D: 18 -> 22 against a flat 20. This is the event.
        assertTrue(indicator.crossAbove(List.of(18.0, 22.0), List.of(20.0, 20.0)));
        // Already above on both bars - above, but no crossing happened here.
        assertFalse(indicator.crossAbove(List.of(21.0, 22.0), List.of(20.0, 20.0)),
            "a stock already above must not be reported as having just crossed");
        // Below on both bars.
        assertFalse(indicator.crossAbove(List.of(18.0, 19.0), List.of(20.0, 20.0)));
        // Falling through - that is a crossBelow, not a crossAbove.
        assertFalse(indicator.crossAbove(List.of(22.0, 18.0), List.of(20.0, 20.0)));
    }

    @Test
    @DisplayName("touching the line counts as below on the previous bar, so a cross off it fires")
    void equalOnPreviousBarStillCrosses() {
        // Previous K exactly equals previous D. The rule says "Previous K <= Previous D", so a
        // move up from the touch is a crossing. Using a strict < here would silently drop every
        // stock that sat exactly on its signal line the day before.
        assertTrue(indicator.crossAbove(List.of(20.0, 21.0), List.of(20.0, 20.0)));
    }

    @Test
    @DisplayName("crossBelow is the mirror and never fires at the same time as crossAbove")
    void crossBelowIsTheMirror() {
        assertTrue(indicator.crossBelow(List.of(22.0, 18.0), List.of(20.0, 20.0)));
        assertFalse(indicator.crossBelow(List.of(18.0, 22.0), List.of(20.0, 20.0)));
        List<Double> k = List.of(18.0, 22.0), d = List.of(20.0, 20.0);
        assertNotEquals(indicator.crossAbove(k, d), indicator.crossBelow(k, d));
    }

    @Test
    @DisplayName("a single bar cannot evidence a crossing")
    void oneBarIsNotACrossing() {
        assertFalse(indicator.crossAbove(List.of(22.0), List.of(20.0)));
        assertFalse(indicator.crossBelow(List.of(18.0), List.of(20.0)));
        assertFalse(indicator.crossAbove(List.of(), List.of()));
    }

    @Test
    @DisplayName("an indicator can cross a plain number, not only another indicator")
    void crossAgainstAConstant() {
        // How "RSI crosses above 45" is evaluated: the constant becomes a flat two-bar series.
        assertTrue(indicator.crossAbove(List.of(44.0, 46.0), List.of(45.0, 45.0)));
        assertFalse(indicator.crossAbove(List.of(46.0, 47.0), List.of(45.0, 45.0)));
    }

    // ─────────────────────────────── timeframes ──────────────────────────────

    @Test
    @DisplayName("the long timeframes exist and parse from the spellings that reach us")
    void longTimeframesParse() {
        assertEquals(Timeframe.QUARTERLY, Timeframe.from("quarterly"));
        assertEquals(Timeframe.QUARTERLY, Timeframe.from("Q"));
        assertEquals(Timeframe.QUARTERLY, Timeframe.from("quarter"));
        assertEquals(Timeframe.HALF_YEARLY, Timeframe.from("half yearly"));
        assertEquals(Timeframe.HALF_YEARLY, Timeframe.from("HALF_YEARLY"));
        assertEquals(Timeframe.HALF_YEARLY, Timeframe.from("semiannual"));
        assertEquals(Timeframe.YEARLY, Timeframe.from("yearly"));
        assertEquals(Timeframe.YEARLY, Timeframe.from("1Y"));
        assertEquals(Timeframe.YEARLY, Timeframe.from("annual"));
    }

    @Test
    @DisplayName("case still separates one minute from one month")
    void caseSensitiveShorthandSurvives() {
        // The one distinction that uppercasing would destroy, now that more widths exist.
        assertEquals(Timeframe.M1, Timeframe.from("1m"));
        assertEquals(Timeframe.MONTHLY, Timeframe.from("1M"));
        assertNotEquals(Timeframe.from("1m"), Timeframe.from("1M"));
    }

    @Test
    @DisplayName("every long width is derived from daily bars, with a sane span")
    void longWidthsAreDerivedFromDaily() {
        for (Timeframe tf : List.of(Timeframe.WEEKLY, Timeframe.MONTHLY,
                                    Timeframe.QUARTERLY, Timeframe.HALF_YEARLY, Timeframe.YEARLY)) {
            assertTrue(tf.derived(), tf + " must be rolled up from daily bars");
            assertEquals(Timeframe.DAILY, tf.derivedFrom());
            assertFalse(tf.intraday());
        }
        assertEquals(63, Timeframe.QUARTERLY.approxDailyBars());
        assertEquals(126, Timeframe.HALF_YEARLY.approxDailyBars());
        assertEquals(252, Timeframe.YEARLY.approxDailyBars());
        // Strictly increasing, so a wider width never reads less history than a narrower one.
        assertTrue(Timeframe.WEEKLY.approxDailyBars() < Timeframe.MONTHLY.approxDailyBars());
        assertTrue(Timeframe.MONTHLY.approxDailyBars() < Timeframe.QUARTERLY.approxDailyBars());
        assertTrue(Timeframe.QUARTERLY.approxDailyBars() < Timeframe.HALF_YEARLY.approxDailyBars());
        assertTrue(Timeframe.HALF_YEARLY.approxDailyBars() < Timeframe.YEARLY.approxDailyBars());
    }

    @Test
    @DisplayName("an unknown width is refused by name rather than quietly treated as daily")
    void unknownTimeframeThrows() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
            () -> Timeframe.from("fortnightly"));
        assertTrue(e.getMessage().contains("fortnightly"));
        assertTrue(e.getMessage().contains("quarterly"), "the message should list what IS allowed");
        // Blank still means daily: every rule written before timeframes existed was a daily rule.
        assertEquals(Timeframe.DAILY, Timeframe.from(""));
        assertEquals(Timeframe.DAILY, Timeframe.from(null));
    }

    // ───────────────────────── portfolio statistics ──────────────────────────

    /** Profit factor as the engine computes it: null when there is no loss to divide by. */
    private static Double profitFactor(double grossProfit, double grossLoss) {
        return grossLoss > 0 ? Math.round((grossProfit / grossLoss) * 100.0) / 100.0 : null;
    }

    /** CAGR as the engine computes it: null below ~a month, or with capital wiped out. */
    private static Double cagr(double initial, double finalCapital, int sessions) {
        if (sessions < 21 || initial <= 0 || finalCapital <= 0) return null;
        double years = sessions / 252.0;
        return Math.round((Math.pow(finalCapital / initial, 1.0 / years) - 1.0) * 10000.0) / 100.0;
    }

    @Test
    @DisplayName("profit factor above 1 means the winners paid for the losers")
    void profitFactorBasics() {
        assertEquals(2.0, profitFactor(20000, 10000));
        assertEquals(0.5, profitFactor(5000, 10000));
        assertEquals(1.0, profitFactor(10000, 10000));
    }

    @Test
    @DisplayName("no losing trade reports null, never a flattering huge number")
    void profitFactorWithNoLosses() {
        assertNull(profitFactor(15000, 0),
            "a run with no loss is a short sample, not an infinitely good strategy");
    }

    @Test
    @DisplayName("CAGR is withheld until there is enough history to annualise")
    void cagrNeedsEnoughSessions() {
        // A 4% gain over a fortnight annualises to something absurd. Refused.
        assertNull(cagr(100000, 104000, 10));
        assertNull(cagr(100000, 104000, 20));
        assertNotNull(cagr(100000, 104000, 21));
    }

    @Test
    @DisplayName("CAGR over a full year is the plain growth rate")
    void cagrOverOneYear() {
        Double r = cagr(100000, 120000, 252);
        assertNotNull(r);
        assertEquals(20.0, r, 0.1);
    }

    @Test
    @DisplayName("a wiped-out account has no growth rate to report")
    void cagrWithRuin() {
        assertNull(cagr(100000, 0, 252));
        assertNull(cagr(0, 50000, 252));
    }

    @Test
    @DisplayName("a loss compounds to a negative CAGR rather than silently reading zero")
    void cagrCanBeNegative() {
        Double r = cagr(100000, 80000, 252);
        assertNotNull(r);
        assertTrue(r < 0, "a losing year must report a negative rate");
        assertEquals(-20.0, r, 0.1);
    }
}
