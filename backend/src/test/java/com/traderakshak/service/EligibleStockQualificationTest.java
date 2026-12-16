package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static com.traderakshak.service.EligibleStockQualificationService.monthReturnQualifies;
import static com.traderakshak.service.EligibleStockQualificationService.rsiQualifies;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The two conditions added to Eligible Stocks (0% to 5%), at their boundaries.
 *
 * <p>The specification states them with different boundary rules - RSI inclusive at both ends,
 * the monthly return exclusive at both - so the one thing these tests exist to catch is the two
 * quietly converging on whichever convention was written last.
 */
class EligibleStockQualificationTest {

    // ───────────────────────────── RSI: inclusive ────────────────────────────

    @Test
    @DisplayName("RSI 45 and 65 both qualify - the band is inclusive")
    void rsiBoundsAreInclusive() {
        assertTrue(rsiQualifies(45.0), "45 is stated as qualifying");
        assertTrue(rsiQualifies(65.0), "65 is stated as qualifying");
        assertTrue(rsiQualifies(55.0));
    }

    @Test
    @DisplayName("RSI just outside the band fails")
    void rsiOutsideBandFails() {
        assertFalse(rsiQualifies(44.99));
        assertFalse(rsiQualifies(65.01));
        assertFalse(rsiQualifies(0.0));
        assertFalse(rsiQualifies(100.0));
    }

    @Test
    @DisplayName("an unmeasured RSI does not qualify, and does not throw")
    void rsiNullIsNotQualified() {
        assertFalse(rsiQualifies(null),
            "a stock whose RSI could not be measured has not met the condition");
    }

    // ──────────────────────── monthly return: exclusive ──────────────────────

    @Test
    @DisplayName("exactly 0% and exactly 10% both FAIL - the band is strict")
    void monthReturnBoundsAreExclusive() {
        assertFalse(monthReturnQualifies(0.0), "the specification says strictly greater than 0%");
        assertFalse(monthReturnQualifies(10.0), "the specification says strictly less than 10%");
    }

    @Test
    @DisplayName("just inside the band qualifies")
    void monthReturnJustInsideQualifies() {
        assertTrue(monthReturnQualifies(0.01));
        assertTrue(monthReturnQualifies(9.99));
        assertTrue(monthReturnQualifies(5.0));
    }

    @Test
    @DisplayName("a negative month does not qualify")
    void negativeMonthFails() {
        assertFalse(monthReturnQualifies(-0.01));
        assertFalse(monthReturnQualifies(-7.5));
    }

    @Test
    @DisplayName("an unmeasurable month return does not qualify")
    void monthReturnNullIsNotQualified() {
        // No stored close for the previous month-end means the denominator is unknown. That is
        // not a zero return, and it must not be treated as one.
        assertFalse(monthReturnQualifies(null));
    }

    @Test
    @DisplayName("the two bands do not share a convention")
    void theTwoBandsDifferDeliberately() {
        // RSI includes its endpoints; the monthly return excludes its own. If someone ever
        // unifies them, one of these flips.
        assertTrue(rsiQualifies(EligibleStockQualificationService.RSI_MIN));
        assertTrue(rsiQualifies(EligibleStockQualificationService.RSI_MAX));
        assertFalse(monthReturnQualifies(EligibleStockQualificationService.MONTH_RETURN_MIN));
        assertFalse(monthReturnQualifies(EligibleStockQualificationService.MONTH_RETURN_MAX));
    }

    // ───────────────────────── the combined verdict ──────────────────────────

    @Test
    @DisplayName("both conditions must hold for a stock to be eligible")
    void bothConditionsRequired() {
        assertTrue(rsiQualifies(50.0) && monthReturnQualifies(4.0));
        assertFalse(rsiQualifies(70.0) && monthReturnQualifies(4.0),  "RSI out of band");
        assertFalse(rsiQualifies(50.0) && monthReturnQualifies(12.0), "month return too high");
        assertFalse(rsiQualifies(50.0) && monthReturnQualifies(-2.0), "month return negative");
    }

    // ───────────────────────── the return arithmetic ─────────────────────────

    @Test
    @DisplayName("the monthly return is measured from the previous month-end close")
    void monthReturnArithmetic() {
        // Oct's last traded session closed at 200.00; the latest completed close is 208.00.
        double ref = 200.00, close = 208.00;
        double pct = Math.round(((close - ref) / ref) * 10000.0) / 100.0;
        assertEquals(4.0, pct, 0.001);
        assertTrue(monthReturnQualifies(pct));

        // A 12% month is outside the band even though it is a strong month.
        double strong = Math.round(((224.0 - ref) / ref) * 10000.0) / 100.0;
        assertEquals(12.0, strong, 0.001);
        assertFalse(monthReturnQualifies(strong));
    }

    // ───────────────────────── evaluate(): volume and month reference ──────────────────────

    /** Newest first, one bar per calendar day ending on 2026-12-07; volume 1000 except today's. */
    private static java.util.List<StockTrackerService.DayBar> bars(int n, double todayVolume) {
        java.util.List<StockTrackerService.DayBar> out = new java.util.ArrayList<>();
        java.time.LocalDate d = java.time.LocalDate.parse("2026-12-07");
        for (int i = 0; i < n; i++, d = d.minusDays(1)) {
            double c = 100 + (i % 3);
            out.add(new StockTrackerService.DayBar(d.toString(), c, c + 1, c - 1, i == 0 ? todayVolume : 1000));
        }
        return out;
    }

    private static java.util.Map<String, Object> eval(java.util.List<StockTrackerService.DayBar> b, double price) {
        return EligibleStockQualificationService.evaluate("TEST", 100, price, 99, 1.0, b,
            java.time.LocalDate.parse("2026-12-01"), new TechnicalIndicatorEngine(), "2026-12-07");
    }

    @Test
    @DisplayName("fewer than 20 completed sessions: volume is not measurable, and that rejects the stock")
    void volumeNotMeasurableRejects() {
        var r = eval(bars(10, 1_000_000), 101);
        assertEquals("NOT_MEASURABLE", r.get("volume_condition_status"));
        assertEquals("VOLUME", r.get("failed_condition"));
        assertEquals("NOT_ELIGIBLE", r.get("final_eligibility_status"));
    }

    @Test
    @DisplayName("volume must be strictly above the 20-session average; today is excluded from it")
    void volumeStrictlyAboveAverage() {
        var equal = eval(bars(40, 1000), 101);
        assertEquals("FAIL", equal.get("volume_condition_status"));
        assertEquals(1000L, equal.get("avg_20d_volume"));
        assertEquals(20, equal.get("volume_sessions"));

        var above = eval(bars(40, 1001), 101);
        assertEquals("PASS", above.get("volume_condition_status"));
        assertEquals(1000L, above.get("avg_20d_volume"), "today's own volume is not in the average");
    }

    @Test
    @DisplayName("month return is measured from the last session before the month began")
    void monthReferenceIsPreviousMonthEnd() {
        var b = bars(40, 5000);
        var r = eval(b, 104);
        // 2026-11-30 is the first bar dated before 2026-12-01; its close is 100 + (7 % 3) = 101.
        assertEquals("2026-11-30", r.get("prev_month_end_reference"));
        assertEquals(101.0, (Double) r.get("prev_month_end_close"), 1e-9);
        assertEquals(Math.round((104 - 101) / 101.0 * 10000.0) / 100.0,
            (Double) r.get("current_month_return_pct"), 1e-9);
    }

    @Test
    @DisplayName("too little history for the Stochastic RSI is not measurable, never a pass")
    void stochasticRsiNeedsHistory() {
        var r = eval(bars(46, 5000), 101);
        assertEquals("NOT_MEASURABLE", r.get("stoch_condition_status"));
        assertNotEquals("ELIGIBLE", r.get("final_eligibility_status"));
        assertNotEquals("NOT_MEASURABLE", eval(bars(47, 5000), 101).get("stoch_condition_status"));
    }

    // ───────────────────────── Stochastic RSI (RSI 14) 28,3,3 ─────────────────────────

    /** Straight from the definition, recomputed bar by bar: {%K, %D} on the last close. */
    private static double[] byDefinition(java.util.List<Double> c) {
        int n = c.size();
        double[] rsi = new double[n];
        double g = 0, l = 0;
        for (int i = 1; i < n; i++) {
            double ch = c.get(i) - c.get(i - 1), u = ch > 0 ? ch : 0, w = ch < 0 ? -ch : 0;
            if (i <= 14) { g += u; l += w; if (i == 14) { g /= 14; l /= 14; } }
            else { g = (g * 13 + u) / 14; l = (l * 13 + w) / 14; }
            rsi[i] = i < 14 ? Double.NaN : 100 * g / (g + l);
        }
        double d = 0, k0 = 0;
        for (int a = 0; a < 3; a++) {
            double k = 0;
            for (int b = 0; b < 3; b++) {
                int e = n - 1 - a - b;
                double hi = -1, lo = 101;
                for (int j = e - 27; j <= e; j++) { hi = Math.max(hi, rsi[j]); lo = Math.min(lo, rsi[j]); }
                k += 100 * (rsi[e] - lo) / (hi - lo) / 3;
            }
            if (a == 0) k0 = k;
            d += k / 3;
        }
        return new double[]{k0, d};
    }

    @Test
    @DisplayName("Stochastic RSI matches its definition on both sessions, and the rule is a cross today or the session before")
    void stochasticRsiCross() {
        var rnd = new java.util.Random(7);
        int crossed = 0, dayBefore = 0, fellBack = 0, differsFromPrice = 0;
        for (int run = 0; run < 300; run++) {
            java.util.List<StockTrackerService.DayBar> b = new java.util.ArrayList<>();
            java.util.List<Double> c = new java.util.ArrayList<>();
            double px = 100;
            java.time.LocalDate day = java.time.LocalDate.parse("2026-12-07").minusDays(119);
            for (int i = 0; i < 120; i++, day = day.plusDays(1)) {
                px *= 1 + rnd.nextGaussian() * 0.02;
                c.add(px);
                b.add(0, new StockTrackerService.DayBar(day.toString(), px, px * 1.01, px * 0.99, 1000));
            }
            double[] now = byDefinition(c), before = byDefinition(c.subList(0, 119));
            double[] got = new TechnicalIndicatorEngine().stochasticRsi(c, 14, 28, 3, 3);
            assertArrayEquals(new double[]{now[0], now[1], before[0], before[1]}, got, 1e-6);

            boolean cross = before[0] <= before[1] && now[0] > now[1];
            double[] twoBack = byDefinition(c.subList(0, 118));
            boolean crossBefore = twoBack[0] <= twoBack[1] && before[0] > before[1], above = now[0] > now[1];
            var r = eval(b, 101);
            assertEquals(cross || (crossBefore && above) ? "PASS" : "FAIL", r.get("stoch_condition_status"));
            if (cross) { crossed++; assertEquals(b.get(0).date(), r.get("stoch_last_cross")); }
            if (crossBefore && above) { dayBefore++; assertEquals(b.get(1).date(), r.get("stoch_last_cross")); }
            if (crossBefore && !above) fellBack++;                       // crossed, and back below: not a pass
            java.util.List<Double> h = c.stream().map(x -> x * 1.01).toList(), lo = c.stream().map(x -> x * 0.99).toList();
            double[] p1 = new TechnicalIndicatorEngine().stochastic(h, lo, c, 28, 3, 3);
            if (Math.abs(p1[0] - now[0]) > 1) differsFromPrice++;
        }
        assertTrue(crossed > 10 && dayBefore > 10 && fellBack > 0,
            "the sample must contain each case: " + crossed + " / " + dayBefore + " / " + fellBack);
        assertTrue(differsFromPrice > 200, "this is the stochastic of RSI, not of price");
    }

    @Test
    @DisplayName("an RSI that never moves has no Stochastic RSI")
    void flatRsiIsNotMeasurable() {
        assertNull(new TechnicalIndicatorEngine().stochasticRsi(java.util.Collections.nCopies(120, 100.0), 14, 28, 3, 3));
    }
}
