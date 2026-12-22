package com.traderakshak.service.mhc;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** The worked examples of docs/04, plus the edge rules around them. */
class EngineGoldenTest {

    // ── Health Score ─────────────────────────────────────────────────────────────────────────

    @Test
    void healthScoreWorkedExample() {
        var fii = HealthScoreEngine.scoreOne("FII", 38.0, 32.0, 4.0, 1);
        var vix = HealthScoreEngine.scoreOne("VIX", 13.2, 14.0, 0.8, -1);
        var skew = HealthScoreEngine.scoreOne("SKEW", 3.1, 3.0, 0.5, -1);
        var mom = HealthScoreEngine.scoreOne("MOMENTUM", 1.2, 1.5, 0.6, 1);
        var br = HealthScoreEngine.scoreOne("BREADTH", 0.95, 1.00, 0.20, -1);
        var ps = HealthScoreEngine.scoreOne("PRICE_STRENGTH", 12, 8, 10, 1);
        var gold = HealthScoreEngine.scoreOne("GOLD", 0.8, 0.2, 1.5, -1);
        assertEquals(93.32, fii.score(), 0.005);
        assertEquals(84.13, vix.score(), 0.005);
        assertEquals(42.07, skew.score(), 0.005);
        double volSkew = (vix.score() + skew.score()) / 2;
        assertEquals(63.10, volSkew, 0.005);
        assertEquals(30.85, mom.score(), 0.005);
        assertEquals(59.87, br.score(), 0.005);
        assertEquals(65.54, ps.score(), 0.005);
        assertEquals(34.46, gold.score(), 0.005);
        double hs = HealthScoreEngine.healthScore(fii.score(), volSkew, mom.score(), br.score(), ps.score(), gold.score());
        assertEquals(57.86, hs, 0.005);
        assertEquals(57.9, HealthScoreEngine.round1(hs));
        assertEquals("GREED", HealthScoreEngine.zoneOf(hs));
        assertEquals(15.6, HealthScoreEngine.round1(fii.score() / 6));
    }

    @Test
    void zoneEdgesUseTheShownValue() {
        assertEquals("EXTREME_FEAR", HealthScoreEngine.zoneOf(29.94));
        assertEquals("FEAR", HealthScoreEngine.zoneOf(29.95));      // shows 30.0
        assertEquals("FEAR", HealthScoreEngine.zoneOf(49.9));
        assertEquals("GREED", HealthScoreEngine.zoneOf(49.95));     // shows 50.0
        assertEquals("GREED", HealthScoreEngine.zoneOf(70.04));     // shows 70.0
        assertEquals("EXTREME_GREED", HealthScoreEngine.zoneOf(70.05));
    }

    @Test
    void needleAndNormalCurve() {
        assertEquals(-90, HealthScoreEngine.needleAngle(0), 1e-9);
        assertEquals(0, HealthScoreEngine.needleAngle(50), 1e-9);
        assertEquals(90, HealthScoreEngine.needleAngle(100), 1e-9);
        assertEquals(14.22, HealthScoreEngine.needleAngle(57.9), 1e-9);
        assertEquals(50.0, 100 * HealthScoreEngine.phi(0), 1e-6);
        assertEquals(84.13, 100 * HealthScoreEngine.phi(1), 0.005);
        assertEquals(15.87, 100 * HealthScoreEngine.phi(-1), 0.005);
        assertEquals(3.16712e-5, HealthScoreEngine.phi(-4), 1e-10);
        assertEquals(1 - 3.16712e-5, HealthScoreEngine.phi(4), 1e-10);
    }

    @Test
    void zeroSpreadScoresFiftyAndZIsClipped() {
        assertEquals(50.0, HealthScoreEngine.scoreOne("FII", 5, 5, 0, 1).score());
        assertEquals(100 * HealthScoreEngine.phi(3), HealthScoreEngine.scoreOne("FII", 100, 0, 1, 1).score(), 1e-9);
    }

    @Test
    void trajectoryNamesWhereTheScoreCameFrom() {
        assertEquals("FEAR_EASING", HealthScoreEngine.trajectory("FEAR", HealthScoreEngine.cameFrom("FEAR", List.of("FEAR", "EXTREME_FEAR"))));
        assertEquals("FEAR_RISING", HealthScoreEngine.trajectory("FEAR", "GREED"));
        assertEquals("GREED_RISING", HealthScoreEngine.trajectory("GREED", "FEAR"));
        assertEquals("GREED_EASING", HealthScoreEngine.trajectory("GREED", "EXTREME_GREED"));
        assertEquals("EXTREME_GREED", HealthScoreEngine.trajectory("EXTREME_GREED", "GREED"));
        assertEquals("FEAR", HealthScoreEngine.trajectory("FEAR", null));
    }

    @Test
    void emaIsSeededWithTheSimpleAverage() {
        Double[] v = {1.0, 2.0, 3.0, 4.0};
        Double[] e = HealthScoreEngine.ema(v, 3);
        assertNull(e[1]);
        assertEquals(2.0, e[2], 1e-12);
        assertEquals(0.5 * 4 + 0.5 * 2.0, e[3], 1e-12);
    }

    @Test
    void armsIsCappedBeforeTheLog() {
        assertEquals(Math.log(10), HealthScoreEngine.lnArms(5.0, 0.0, 10.0, 10.0), 1e-12);
        assertEquals(Math.log(0.1), HealthScoreEngine.lnArms(5.0, 5.0, 10.0, 0.0), 1e-12);
        assertEquals(Math.log((300.0 / 200) / (600.0 / 300)), HealthScoreEngine.lnArms(300.0, 200.0, 600.0, 300.0), 1e-12);
    }

    @Test
    void markersMergeRunsWithinFiveDays() {
        List<HealthScoreEngine.ScoreDay> days = new ArrayList<>();
        double[] s = {60, 72, 75, 65, 60, 60, 71, 60, 60, 60, 60, 60, 60, 73, 60};
        for (int i = 0; i < s.length; i++) days.add(new HealthScoreEngine.ScoreDay("2026-01-" + String.format("%02d", i + 1), s[i], HealthScoreEngine.zoneOf(s[i]), 6, false, Map.of(), 1000.0 + i));
        var m = HealthScoreEngine.markers(days, 5);
        assertEquals(2, m.size());
        assertEquals("2026-01-03", m.get(0).markerDate());               // runs 2-3 and 7 merged; highest 75
        assertEquals("2026-01-07", m.get(0).episodeEnd());
        assertEquals("2026-01-14", m.get(1).markerDate());               // 6 days apart: separate
    }

    // ── Support and resistance ───────────────────────────────────────────────────────────────

    @Test
    void nifty50PivotWorkedExample() {
        double[] p = LevelsEngine.pivots(24920.00, 24700.00, 24850.40);
        assertEquals(24823.47, p[0], 0.005);
        assertEquals(24946.93, p[1], 0.005);
        assertEquals(24726.93, p[2], 0.005);
        assertEquals(25043.47, p[3], 0.005);
        assertEquals(24603.47, p[4], 0.005);
        double close = 24850.40, atr = 180;
        assertEquals(-0.99, LevelsEngine.distancePct(24605.00, close), 0.005);

        // The swing group (4 touches) is in a bucket with 34 holds in 47 tests; S2 sits within 0.5 ATR of it.
        String b = LevelsEngine.bucket("SWING", 4, 10, (close - 24605) / atr);
        String bs2 = LevelsEngine.bucket("PIVOT", 1, 0, (close - 24603.47) / atr);
        LevelsEngine.Tally own = new LevelsEngine.Tally();
        for (int i = 0; i < 47; i++) own.add("SUPPORT", b, i < 34);
        for (int i = 0; i < 30; i++) own.add("SUPPORT", bs2, i < 21);   // 70%: shown alone, but lower than 72%
        var swing = new LevelsEngine.Level("SWING", 24605.00, 4, 0, "SUPPORT", b);
        var s2 = new LevelsEngine.Level("PIVOT", 24603.47, 1, 0, "SUPPORT", bs2);
        var shown = LevelsEngine.select(List.of(swing, s2), own, null, close, atr);
        assertEquals(1, shown.get(0).size(), "the two merge into one support");
        assertEquals("SWING", shown.get(0).get(0).level().kind(), "the higher hold rate (72%) is kept");
        assertEquals(34.0 / 47, shown.get(0).get(0).holdRate(), 1e-12);
        assertEquals(0, shown.get(1).size(), "no resistance passes, and the bar is not lowered");
    }

    @Test
    void theSeventyPercentBarIsNeverLowered() {
        LevelsEngine.Tally own = new LevelsEngine.Tally();
        String b = LevelsEngine.bucket("SWING", 2, 5, 0.5);
        for (int i = 0; i < 100; i++) own.add("SUPPORT", b, i < 69);           // 69%
        var lv = new LevelsEngine.Level("SWING", 99, 2, 0, "SUPPORT", b);
        assertTrue(LevelsEngine.select(List.of(lv), own, null, 100, 2).get(0).isEmpty());
        LevelsEngine.Tally few = new LevelsEngine.Tally();
        for (int i = 0; i < 29; i++) few.add("SUPPORT", b, true);               // 100% but 29 tests
        assertTrue(LevelsEngine.select(List.of(lv), few, null, 100, 2).get(0).isEmpty());
        assertEquals("POOL", LevelsEngine.select(List.of(lv), few, own("SUPPORT", b, 30, 21), 100, 2).get(0).get(0).scope());
    }

    private static LevelsEngine.Tally own(String side, String b, int tests, int holds) {
        LevelsEngine.Tally t = new LevelsEngine.Tally();
        for (int i = 0; i < tests; i++) t.add(side, b, i < holds);
        return t;
    }

    @Test
    void supportTestHoldsAndBreaks() {
        // Support at 100, ATR 4: touch band 101, target close 104, break close 98.
        List<LevelsEngine.Bar> held = bars(new double[][]{{106, 104, 105}, {103, 100.5, 102}, {103, 101, 102.5}, {105, 103, 104.2}});
        var lv = new LevelsEngine.Level("SWING", 100, 1, 0, "SUPPORT", "x");
        assertArrayEquals(new int[]{1, 1}, LevelsEngine.firstTest(held, lv, 4, 1));
        List<LevelsEngine.Bar> broke = bars(new double[][]{{106, 104, 105}, {103, 100.5, 102}, {100, 97, 97.9}});
        assertArrayEquals(new int[]{1, 0}, LevelsEngine.firstTest(broke, lv, 4, 1));
    }

    @Test
    void wilderAtrStartsWithASimpleAverage() {
        List<LevelsEngine.Bar> b = new ArrayList<>();
        for (int i = 0; i < 16; i++) b.add(new LevelsEngine.Bar(LocalDate.of(2026, 1, 1).plusDays(i), 100, 102, 98, 100));
        Double[] a = LevelsEngine.atr(b);
        assertNull(a[12]);
        assertEquals(4.0, a[13], 1e-12);
        assertEquals(4.0, a[15], 1e-12);
    }

    private static List<LevelsEngine.Bar> bars(double[][] hlc) {
        List<LevelsEngine.Bar> out = new ArrayList<>();
        for (int i = 0; i < hlc.length; i++) out.add(new LevelsEngine.Bar(LocalDate.of(2026, 1, 1).plusDays(i), hlc[i][2], hlc[i][0], hlc[i][1], hlc[i][2]));
        return out;
    }

    // ── Sector Strength ──────────────────────────────────────────────────────────────────────

    @Test
    void pharmaWorkedExample() {
        Map<String, Double> ranks = Map.of("momentum", 94.0, "strength", 100.0, "breadth", 90.0, "breadth_chg", 80.0, "volume", 95.0, "delivery", 92.0);
        double week = SectorEngine.score(SectorEngine.WEEK, ranks), month = SectorEngine.score(SectorEngine.MONTH, ranks);
        assertEquals(92.05, week, 1e-9);
        assertEquals(93.5, month, 1e-9);
        assertEquals(92, SectorEngine.shown(week));
        assertEquals(94, SectorEngine.shown(month));
        assertEquals("LEADING", SectorEngine.stage((5.2 + 7.6) / 2, 6.4 - 5.2));
        assertEquals(6.4, (5.2 + 7.6) / 2, 1e-12);
    }

    @Test
    void stagesAndLabels() {
        assertEquals("WEAKENING", SectorEngine.stage(1, -1));
        assertEquals("EMERGING", SectorEngine.stage(-1, 1));
        assertEquals("LAGGING", SectorEngine.stage(-1, -1));
        assertEquals("LAGGING", SectorEngine.stage(0, 0));
        assertEquals("Confirmed (strongest: ranked 1-10)", SectorEngine.actionLabel("LEADING", 3));
        assertEquals("Confirmed", SectorEngine.actionLabel("LEADING", 11));
        assertEquals("Sector not ranked", SectorEngine.neutralLabel(null));
    }

    @Test
    void sectorsNeedFiveCountedStocksAndIgnoreThinOnes() {
        // 7 stocks over 70 days: 5 in A, 2 in B (not ranked), all liquid except one in A (price below Rs 10).
        List<SectorEngine.StockDay> rows = new ArrayList<>();
        List<String> dates = new ArrayList<>();
        LocalDate d0 = LocalDate.of(2026, 1, 1);
        String[] syms = {"A1", "A2", "A3", "A4", "A5", "A6", "B1", "B2"};
        for (int t = 0; t < 120; t++) {
            String d = d0.plusDays(t).toString(); dates.add(d);
            for (int s = 0; s < syms.length; s++) {
                double base = syms[s].equals("A6") ? 5 : 100 + s;
                double close = base * (1 + 0.001 * t * (s + 1)), prev = base * (1 + 0.001 * Math.max(0, t - 1) * (s + 1));
                rows.add(new SectorEngine.StockDay(syms[s], d, "EQ", close, t == 0 ? close : prev, 1e8, 50.0));
            }
        }
        var values = SectorEngine.stockValues(rows);
        var out = SectorEngine.run(values, dates, (sym, d) -> sym.startsWith("A") ? "Alpha" : "Beta");
        var last = out.get(dates.get(dates.size() - 1));
        assertEquals(1, last.size(), "Beta has 2 counted stocks and is not ranked");
        assertEquals("Alpha", last.get(0).sector());
        assertEquals(5, last.get(0).liquidStocks(), "the stock below Rs 10 is not counted");
        assertEquals(1, last.get(0).rankWeek());
    }

    @Test
    void priceIndexChainsThroughASplit() {
        // A 1:2 split: close halves and NSE's previous close is adjusted the same day, so idx does not fall.
        List<SectorEngine.StockDay> rows = List.of(
            new SectorEngine.StockDay("X", "2026-01-01", "EQ", 200, 200, 1e8, null),
            new SectorEngine.StockDay("X", "2026-01-02", "EQ", 101, 100, 1e8, null));
        var v = SectorEngine.stockValues(rows).get("X");
        assertEquals(1.01, v.get(1).idx(), 1e-12);
    }

    @Test
    void percentileRanksShareTies() {
        var rows = new ArrayList<SectorEngine.SectorDay>();
        double[] m = {1, 2, 2, 4};
        for (int i = 0; i < m.length; i++)
            rows.add(new SectorEngine.SectorDay("d", "S" + i, 5, 0, 0, 0, m[i], 0, 0.0, 1.0, 0.0, null, null, null, null, null, null));
        var r = SectorEngine.percentileRanks(rows, "momentum");
        assertEquals(25.0, r.get("S0"));
        assertEquals(62.5, r.get("S1"));
        assertEquals(62.5, r.get("S2"));
        assertEquals(100.0, r.get("S3"));
    }

    // ── Stock Picks ──────────────────────────────────────────────────────────────────────────

    @Test
    void pickWorkedExample() {
        double r = StockPicksEngine.returnPct(1000.00, 1068.00);
        assertEquals(6.8, r, 1e-9);
        assertTrue(StockPicksEngine.win(r));
        assertTrue(StockPicksEngine.win(0.0));
        assertEquals("Day 22 · Win", StockPicksEngine.statusText(22, true, r));
        assertEquals("Day 7 · Open", StockPicksEngine.statusText(7, false, null));
    }

    @Test
    void the22ndTradingDaySkipsHolidaysAndUsesTheLastClose() {
        List<String> days = new ArrayList<>();
        LocalDate d = LocalDate.of(2026, 3, 2);                       // Monday
        Set<LocalDate> holidays = Set.of(LocalDate.of(2026, 3, 3));     // a weekday holiday
        while (days.size() < 30) {
            if (d.getDayOfWeek().getValue() <= 5 && !holidays.contains(d)) days.add(d.toString());
            d = d.plusDays(1);
        }
        String exit = StockPicksEngine.exitDay(days, days.get(0));
        assertEquals(days.get(22), exit);
        assertEquals(22, StockPicksEngine.daysHeld(days, days.get(0), days.get(29)));
        assertEquals(3, StockPicksEngine.daysHeld(days, days.get(0), days.get(3)));
        NavigableMap<String, Double> closes = new TreeMap<>(Map.of(days.get(20), 990.0, days.get(21), 1001.0));
        assertEquals(1001.0, StockPicksEngine.exitPrice(closes, exit), "suspended on day 22: last close before it");
    }

    @Test
    void wilderRsiAndTooFewToJudge() {
        List<Double> up = new ArrayList<>();
        for (int i = 0; i < 20; i++) up.add(100.0 + i);
        assertEquals(100.0, StockPicksEngine.rsi14(up));
        List<Double> alt = new ArrayList<>();
        for (int i = 0; i < 15; i++) alt.add(i % 2 == 0 ? 100.0 : 101.0);
        assertEquals(50.0, StockPicksEngine.rsi14(alt), 1e-9);
        assertTrue(StockPicksEngine.group("Leading", List.of(1.0, 2.0)).tooFew());
        var g = StockPicksEngine.group("Leading", List.of(1.0, -1.0, 2.0, 0.0, 3.0, -2.0, 4.0, 5.0, 6.0, 7.0));
        assertFalse(g.tooFew());
        assertEquals(0.8, g.winRate(), 1e-12);
        assertEquals(2.5, g.medianReturn(), 1e-12);
        assertEquals("11-25", StockPicksEngine.rankBand(11));
    }

    @Test
    void entryNeedsSixtyEarlierSessions() {
        List<Double> closes = new ArrayList<>(), qty = new ArrayList<>();
        for (int i = 0; i < 60; i++) { closes.add(100.0 + i); qty.add(1000.0); }
        var e = StockPicksEngine.entry(closes, qty, 400.0);
        assertNull(e.rsi14());
        assertNull(e.sma60());
        assertEquals(40.0, e.deliveryPct(), 1e-12);
        assertEquals(1.0, e.volumeRatio(), 1e-12);
        closes.add(200.0); qty.add(1000.0);
        assertNotNull(StockPicksEngine.entry(closes, qty, null).sma60());
    }

    /** The Home card once said data was missing and listed none: only the newest day was looked at. */
    @Test
    void readinessCountsTheUnbrokenDaysEachMeasureHas() {
        java.util.List<HealthScoreEngine.Inputs> days = new java.util.ArrayList<>();
        java.time.LocalDate d = java.time.LocalDate.of(2026, 1, 1);
        for (int i = 0; i < 60; i++) {
            Double fii = i == 39 ? null : 1.0;   // one day's file never loaded
            days.add(new HealthScoreEngine.Inputs(d.plusDays(i).toString(), fii, fii, 12.0, 1.0, 100.0, 1.0, 1.0, 1.0, 1.0, null, null, 5.0));
        }
        java.util.Map<String, HealthScoreEngine.Readiness> r = new java.util.HashMap<>();
        for (var x : HealthScoreEngine.readiness(days)) r.put(x.name(), x);
        assertEquals(20, r.get("FII activity").stored());
        assertEquals(d.plusDays(39).toString(), r.get("FII activity").gap());
        assertFalse(r.get("FII activity").ready());
        assertTrue(r.get("Market breadth").ready());
        assertEquals(60, r.get("Momentum").stored());
        assertEquals(134, r.get("Momentum").need());
        assertEquals(60, r.get("Price strength").stored());
        assertEquals(294, r.get("Price strength").need());
        assertTrue(HealthScoreEngine.readiness(java.util.List.of()).stream().noneMatch(HealthScoreEngine.Readiness::ready));
    }
}
