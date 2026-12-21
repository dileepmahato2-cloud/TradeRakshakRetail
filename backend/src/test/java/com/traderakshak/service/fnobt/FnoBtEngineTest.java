package com.traderakshak.service.fnobt;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The engine's three load-bearing promises: no look-ahead, a short is not a mirrored long, and the
 * same-bar conflict resolves against the position.
 *
 * <p>These are built on hand-made series with the indicator forced, because the point is to test the
 * walking - which bar is used, at which price, in which direction - and a random series would leave
 * it to chance whether the interesting case ever occurred.
 */
class FnoBtEngineTest {

    /** A series whose %K and %D are dictated, so a rule fires exactly where intended. */
    private static FnoBtIndicator.Series series(double[] o, double[] h, double[] l, double[] c,
                                                double[] k, double[] d, int firstUsable) {
        List<FnoBtBars.Bar> bars = new ArrayList<>();
        LocalDate day = LocalDate.parse("2026-01-01");
        for (int i = 0; i < c.length; i++)
            bars.add(new FnoBtBars.Bar(day.plusDays(i), null, o[i], h[i], l[i], c[i], 500_000));
        return new FnoBtIndicator.Series(bars, k, d, firstUsable);
    }

    private static FnoBtConfig cfg() {
        return FnoBtConfig.withDefaults()
            .put("cap.sizingMethod", "FIXED_QTY").put("cap.fixedQty", "100")
            .put("risk.slippageBps", "0")
            .put("risk.protectivePct", "0").put("risk.objectivePct", "0")
            .put("risk.maxHoldDays", "0").put("risk.maxHoldBars", "0");
    }

    private static final FnoBtConfig.Rule OPEN_BELOW_80 =
        new FnoBtConfig.Rule("OPEN", "K", "CROSSES_BELOW", "LEVEL", 80.0, null, 0, false, true, null);
    private static final FnoBtConfig.Rule CLOSE_ABOVE_30 =
        new FnoBtConfig.Rule("CLOSE", "K", "CROSSES_ABOVE", "LEVEL", 30.0, null, 0, false, true, null);

    @Test
    void opensAtTheNextBarsOpenNotTheSignalBarsClose() {
        //                 bar:    0     1     2     3     4
        double[] o = { 100, 100, 90, 80, 70 };
        double[] h = { 100, 100, 95, 85, 75 };
        double[] l = { 100, 100, 85, 75, 65 };
        double[] c = { 100, 100, 92, 82, 72 };
        double[] k = {  85,  85, 75, 20, 40 };          // crosses below 80 at bar 2
        double[] d = {  85,  85, 75, 20, 40 };
        var s = series(o, h, l, c, k, d, 0);

        var trades = FnoBtEngine.run("TEST", s, null, OPEN_BELOW_80, CLOSE_ABOVE_30, cfg(), null,
            LocalDate.parse("2026-01-01"), LocalDate.parse("2026-01-10"));

        assertEquals(1, trades.size());
        assertEquals(80.0, trades.get(0).openPrice(), 0.001,
            "must open at bar 3's OPEN (80), never at bar 2's close (92) which was not yet knowable");
        assertEquals(LocalDate.parse("2026-01-04"), trades.get(0).openDate());
    }

    @Test
    void aFallingPriceIsAGainBecauseThePositionIsShort() {
        double[] o = { 100, 100, 100, 100, 100 };
        double[] h = { 100, 100, 100, 100, 100 };
        double[] l = { 100, 100, 100,  90,  90 };
        double[] c = { 100, 100, 100,  90,  90 };
        double[] k = {  85,  85,  75,  20,  40 };
        double[] d = {  85,  85,  75,  20,  40 };
        var s = series(o, h, l, c, k, d, 0);

        var trades = FnoBtEngine.run("TEST", s, null, OPEN_BELOW_80, CLOSE_ABOVE_30,
            cfg().put("risk.maxHoldBars", "2"), null,
            LocalDate.parse("2026-01-01"), LocalDate.parse("2026-01-10"));

        assertEquals(1, trades.size());
        var t = trades.get(0);
        assertEquals(100.0, t.openPrice(), 0.001);
        assertTrue(t.grossPnl() > 0,
            "sold at 100 and bought back at 90 is a GAIN on a short, not a loss: " + t.grossPnl());
        assertEquals("WIN", t.outcome());
    }

    @Test
    void bothLevelsInsideOneBarTakesTheProtectiveOne() {
        // Opens at bar 1's open of 100. Bar 2 spans 88 to 104, so a 2% protective (102) and a 4%
        // objective (96) BOTH sit inside it. The bar cannot say which came first.
        double[] o = { 100, 100, 100 };
        double[] h = { 100, 100, 104 };
        double[] l = { 100, 100,  88 };
        double[] c = { 100, 100,  95 };
        double[] k = {  85,  75,  75 };
        double[] d = {  85,  75,  75 };
        var s = series(o, h, l, c, k, d, 0);

        var trades = FnoBtEngine.run("TEST", s, null, OPEN_BELOW_80, CLOSE_ABOVE_30,
            cfg().put("risk.protectivePct", "2").put("risk.objectivePct", "4"), null,
            LocalDate.parse("2026-01-01"), LocalDate.parse("2026-01-10"));

        assertEquals(1, trades.size());
        var t = trades.get(0);
        assertEquals("PROTECTIVE", t.closeRule(),
            "with both levels in one bar the worst outcome is assumed, which is the protective level");
        assertEquals(102.0, t.closePrice(), 0.001);
        assertTrue(t.grossPnl() < 0, "a short closed above its opening price is a loss");
    }

    @Test
    void reorderingPriorityDoesNotLetTheFavourableLevelWinTheSameBar() {
        double[] o = { 100, 100, 100 };
        double[] h = { 100, 100, 104 };
        double[] l = { 100, 100,  88 };
        double[] c = { 100, 100,  95 };
        double[] k = {  85,  75,  75 };
        double[] d = {  85,  75,  75 };
        var s = series(o, h, l, c, k, d, 0);

        var trades = FnoBtEngine.run("TEST", s, null, OPEN_BELOW_80, CLOSE_ABOVE_30,
            cfg().put("risk.protectivePct", "2").put("risk.objectivePct", "4")
                 .put("risk.closePriority", "OBJECTIVE,PROTECTIVE,INDICATOR,MAX_HOLD,SESSION_CLOSE"),
            null, LocalDate.parse("2026-01-01"), LocalDate.parse("2026-01-10"));

        assertEquals("PROTECTIVE", trades.get(0).closeRule(),
            "the conservative rule outranks the reader's ordering when both levels share a bar");
    }

    @Test
    void aPositionStillOpenAtTheEndIsCountedNotDropped() {
        double[] o = { 100, 100, 100 };
        double[] h = { 100, 100, 100 };
        double[] l = { 100, 100, 100 };
        double[] c = { 100, 100, 110 };
        double[] k = {  85,  75,  75 };
        double[] d = {  85,  75,  75 };
        var s = series(o, h, l, c, k, d, 0);

        var trades = FnoBtEngine.run("TEST", s, null, OPEN_BELOW_80, CLOSE_ABOVE_30, cfg(), null,
            LocalDate.parse("2026-01-01"), LocalDate.parse("2026-01-10"));

        assertEquals(1, trades.size(), "a position the data outlives must still be reported");
        assertEquals("RANGE_END", trades.get(0).closeRule());
        assertTrue(trades.get(0).grossPnl() < 0,
            "it was a losing position and dropping it would have flattered the result");
    }

    @Test
    void noPositionOpensOnAnUnqualifiedSession() {
        double[] o = { 100, 100, 90 };
        double[] h = { 100, 100, 95 };
        double[] l = { 100, 100, 85 };
        double[] c = { 100, 100, 92 };
        double[] k = {  85,  75, 75 };
        double[] d = {  85,  75, 75 };
        var s = series(o, h, l, c, k, d, 0);

        var none = FnoBtEngine.run("TEST", s, new boolean[] { false, false, false },
            OPEN_BELOW_80, CLOSE_ABOVE_30, cfg(), null,
            LocalDate.parse("2026-01-01"), LocalDate.parse("2026-01-10"));
        assertTrue(none.isEmpty(), "the screening gates the study: an unqualified session opens nothing");
    }

    @Test
    void warmUpBarsCannotOpenAPosition() {
        double[] o = { 100, 100, 90, 80 };
        double[] h = { 100, 100, 95, 85 };
        double[] l = { 100, 100, 85, 75 };
        double[] c = { 100, 100, 92, 82 };
        double[] k = {  85,  75, 75, 75 };
        double[] d = {  85,  75, 75, 75 };
        // firstUsableIndex 3 means bars 0-2 are warm-up, so the crossing at bar 1 is not judgeable.
        var s = series(o, h, l, c, k, d, 3);
        assertTrue(FnoBtEngine.run("TEST", s, null, OPEN_BELOW_80, CLOSE_ABOVE_30, cfg(), null,
            LocalDate.parse("2026-01-01"), LocalDate.parse("2026-01-10")).isEmpty());
    }

    @Test
    void onlyOnePositionPerStockUnlessTheReaderAllowsMore() {
        int n = 12;
        double[] o = new double[n], h = new double[n], l = new double[n], c = new double[n];
        double[] k = new double[n], d = new double[n];
        for (int i = 0; i < n; i++) { o[i] = h[i] = l[i] = c[i] = 100; k[i] = d[i] = 75; }
        k[0] = d[0] = 85;                                  // one crossing, then %K stays below 80
        var s = series(o, h, l, c, k, d, 0);

        var one = FnoBtEngine.run("TEST", s, null, OPEN_BELOW_80, CLOSE_ABOVE_30,
            cfg().put("risk.maxHoldBars", "2"), null,
            LocalDate.parse("2026-01-01"), LocalDate.parse("2026-01-20"));
        assertEquals(1, one.size(), "%K crosses 80 once, so there is one position to take");
    }
}
