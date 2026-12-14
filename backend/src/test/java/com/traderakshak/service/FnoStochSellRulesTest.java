package com.traderakshak.service;

import com.traderakshak.service.FnoStochSellRules.Bar;
import com.traderakshak.service.FnoStochSellRules.Reading;
import com.traderakshak.service.FnoStochSellRules.Result;
import com.traderakshak.service.FnoStochSellRules.Timeframe;
import com.traderakshak.service.FnoVolumeSellService.Candidate;
import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

/** The two Stoch RSI conditions of F&O Volume Sell Signals, and which candles may feed them. */
class FnoStochSellRulesTest {

    static final Predicate<LocalDate> WEEKDAYS = d -> d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY;
    static final LocalDate DAY = LocalDate.of(2026, 12, 9);             // a Wednesday
    final TechnicalIndicatorEngine engine = new TechnicalIndicatorEngine();

    static Reading r(double k, double d, double kp, double dp) {
        return new Reading(k, d, kp, dp, DAY.atTime(10, 15), DAY.atTime(11, 15));
    }

    // ── Conditions 4 and 5, each on its own ──────────────────────────────────

    @Test
    void crossNeedsKAtOrAboveDThenBelow() {
        assertTrue(r(85, 88, 92, 90).bearishCross());
        assertTrue(r(85, 88, 90, 90).bearishCross(), "equal on the previous candle counts as at or above");
        assertFalse(r(88, 88, 92, 90).bearishCross(), "equal on the latest candle is not below");
        assertFalse(r(85, 88, 89, 90).bearishCross(), "already below before: no new cross");
        assertFalse(r(93, 91, 92, 90).bearishCross());
    }

    @Test
    void bothLinesMustBeAboveEighty() {
        assertTrue(r(80.01, 80.02, 90, 85).overbought());
        assertFalse(r(80, 85, 90, 85).overbought(), "exactly 80 is not above 80");
        assertFalse(r(79.99, 85, 90, 85).overbought());
        assertFalse(r(85, 80, 90, 85).overbought());
        assertFalse(r(70, 75, 90, 85).qualifies(), "a cross below the zone does not qualify");
        assertFalse(r(92, 90, 91, 89).qualifies(), "overbought without a cross does not qualify");
        assertTrue(r(85, 88, 92, 90).qualifies());
    }

    // ── Only completed candles ───────────────────────────────────────────────

    /** One-hour bars of the weekdays up to and including {@code end}, closes from {@code price}. */
    static List<Bar> hours(LocalDateTime end, int count, java.util.function.IntToDoubleFunction price) {
        LinkedList<LocalDateTime> starts = new LinkedList<>();
        for (LocalDate d = end.toLocalDate(); starts.size() < count; d = d.minusDays(1)) {
            if (!WEEKDAYS.test(d)) continue;
            for (int h = 15; h >= 9 && starts.size() < count; h--) {
                LocalDateTime s = d.atTime(h, 15);
                if (!s.isAfter(end)) starts.addFirst(s);
            }
        }
        List<Bar> out = new ArrayList<>();
        for (int i = 0; i < starts.size(); i++) out.add(new Bar(starts.get(i), price.applyAsDouble(i)));
        return out;
    }

    @Test
    void theFormingCandleIsNeverRead() {
        List<Bar> bars = hours(DAY.atTime(11, 15), 5, i -> 100 + i);
        // 12:14 and 12:15:30: the 11:15 candle ends 12:15 and needs a minute to settle.
        assertEquals(DAY.atTime(10, 15), last(FnoStochSellRules.completed(bars, Timeframe.HOUR, DAY.atTime(12, 14))).start());
        assertEquals(DAY.atTime(10, 15), last(FnoStochSellRules.completed(bars, Timeframe.HOUR, DAY.atTime(12, 15, 30))).start());
        assertEquals(DAY.atTime(11, 15), last(FnoStochSellRules.completed(bars, Timeframe.HOUR, DAY.atTime(12, 16))).start());
    }

    @Test
    void aWildPriceInTheFormingCandleChangesNothing() {
        Random rnd = new Random(7);
        double[] p = walk(rnd, 200);
        List<Bar> bars = hours(DAY.atTime(11, 15), 200, i -> p[i]);
        LocalDateTime now = DAY.atTime(11, 40);                          // newest completed: 10:15
        Result before = FnoStochSellRules.read(engine, bars, Timeframe.HOUR, now, DAY.atTime(10, 15), true, WEEKDAYS);
        List<Bar> moved = new ArrayList<>(bars);
        moved.set(199, new Bar(bars.get(199).start(), p[199] * 1.12));
        assertNotNull(before.reading(), before.reason());
        assertEquals(before, FnoStochSellRules.read(engine, moved, Timeframe.HOUR, now, DAY.atTime(10, 15), true, WEEKDAYS));
        assertEquals(DAY.atTime(11, 15), before.reading().candleEnd());
    }

    @Test
    void theLastCandleOfTheDayIsFifteenMinutesAndTheDailyOneEndsAtTheClose() {
        assertEquals(DAY.atTime(15, 30), Timeframe.HOUR.endOf(DAY.atTime(15, 15)));
        List<Bar> daily = List.of(new Bar(DAY.minusDays(1).atTime(9, 15), 100), new Bar(DAY.atTime(9, 15), 101));
        assertEquals(1, FnoStochSellRules.completed(daily, Timeframe.DAILY, DAY.atTime(15, 15)).size(), "today's daily candle is incomplete all day");
        assertEquals(2, FnoStochSellRules.completed(daily, Timeframe.DAILY, DAY.atTime(15, 45)).size());
    }

    @Test
    void newestHourFollowsTheSessionAndSkipsWeekendsAndHolidays() {
        LocalDate mon = LocalDate.of(2026, 12, 7);
        assertEquals(LocalDate.of(2026, 12, 4).atTime(15, 15), FnoStochSellRules.newestHour(mon.atTime(9, 40), WEEKDAYS));
        assertEquals(mon.atTime(9, 15), FnoStochSellRules.newestHour(mon.atTime(10, 16), WEEKDAYS));
        assertEquals(mon.atTime(14, 15), FnoStochSellRules.newestHour(mon.atTime(15, 20), WEEKDAYS));
        assertEquals(mon.atTime(15, 15), FnoStochSellRules.newestHour(mon.atTime(15, 45), WEEKDAYS));
        Predicate<LocalDate> fridayHoliday = d -> WEEKDAYS.test(d) && !d.equals(LocalDate.of(2026, 12, 4));
        assertEquals(LocalDate.of(2026, 12, 3).atTime(15, 15), FnoStochSellRules.newestHour(mon.atTime(9, 40), fridayHoliday));
    }

    // ── Missing, delayed and broken data ─────────────────────────────────────

    @Test
    void lateShortOrBrokenCandlesAreNotJudged() {
        double[] p = walk(new Random(3), 220);
        LocalDateTime now = DAY.atTime(12, 30), newest = DAY.atTime(11, 15);
        List<Bar> bars = hours(newest, 220, i -> p[i]);
        assertNotNull(FnoStochSellRules.read(engine, bars, Timeframe.HOUR, now, newest, true, WEEKDAYS).reading());
        assertEquals("latest completed candle not available yet",
            FnoStochSellRules.read(engine, bars.subList(0, 219), Timeframe.HOUR, now, newest, true, WEEKDAYS).reason());
        assertNull(FnoStochSellRules.read(engine, bars.subList(80, 220), Timeframe.HOUR, now, newest, true, WEEKDAYS).reading(), "too short");
        assertEquals("no completed candles", FnoStochSellRules.read(engine, List.of(), Timeframe.HOUR, now, newest, true, WEEKDAYS).reason());

        // One bar missing three sessions back: stored candles are refused, a broker's are taken as they are.
        List<Bar> hole = new ArrayList<>(bars);
        hole.remove(200);
        assertNull(FnoStochSellRules.read(engine, hole, Timeframe.HOUR, now, newest, true, WEEKDAYS).reading());
        assertNotNull(FnoStochSellRules.read(engine, hole, Timeframe.HOUR, now, newest, false, WEEKDAYS).reading());
        // A whole session missing is refused either way.
        LocalDate gone = DAY.minusDays(5);
        List<Bar> day = new ArrayList<>(bars);
        day.removeIf(b -> b.start().toLocalDate().equals(gone));
        assertTrue(day.size() < bars.size());
        assertNull(FnoStochSellRules.read(engine, day, Timeframe.HOUR, now, newest, false, WEEKDAYS).reading());
    }

    @Test
    void anUnadjustedSplitIsNotReadAsACrash() {
        double[] p = walk(new Random(5), 260);
        LocalDateTime now = DAY.atTime(12, 30), newest = DAY.atTime(11, 15);
        Result recent = FnoStochSellRules.read(engine, hours(newest, 260, i -> i < 230 ? p[i] * 2 : p[i]), Timeframe.HOUR, now, newest, true, WEEKDAYS);
        assertEquals("price step that looks like a split or bonus", recent.reason());
        Result old = FnoStochSellRules.read(engine, hours(newest, 260, i -> i < 60 ? p[i] * 2 : p[i]), Timeframe.HOUR, now, newest, true, WEEKDAYS);
        assertNotNull(old.reading(), "enough candles after the split");
        assertTrue(FnoStochSellRules.priceStep(200, 100));
        assertFalse(FnoStochSellRules.priceStep(100, 78), "a 22% fall is a real one");
    }

    @Test
    void readingMatchesTheDefinitionOnRandomSeries() {
        Random rnd = new Random(11);
        int crosses = 0;
        for (int n = 0; n < 400; n++) {
            double[] p = walk(rnd, 180);
            LocalDateTime newest = DAY.atTime(13, 15);
            Reading x = FnoStochSellRules.read(engine, hours(newest, 180, i -> p[i]), Timeframe.HOUR, DAY.atTime(14, 20), newest, true, WEEKDAYS).reading();
            double[] e = naive(p);
            assertEquals(e[0], x.k(), 1e-6);
            assertEquals(e[1], x.d(), 1e-6);
            assertEquals(e[2], x.kPrev(), 1e-6);
            assertEquals(e[3], x.dPrev(), 1e-6);
            if (x.qualifies()) crosses++;
        }
        assertTrue(crosses > 0, "the sample has to contain real signals");
    }

    /** Wilder RSI 14, stochastic over 28, two 3-averages, written out from the definition. */
    static double[] naive(double[] p) {
        double[] rsi = new double[p.length];
        double g = 0, l = 0;
        for (int i = 1; i < p.length; i++) {
            double u = Math.max(p[i] - p[i - 1], 0), d = Math.max(p[i - 1] - p[i], 0);
            if (i <= 14) { g += u / 14; l += d / 14; } else { g = (g * 13 + u) / 14; l = (l * 13 + d) / 14; }
            if (i >= 14) rsi[i] = l == 0 ? 100 : 100 - 100 / (1 + g / l);
        }
        double[] raw = new double[p.length], k = new double[p.length], dd = new double[p.length];
        for (int i = 41; i < p.length; i++) {
            double hi = -1, lo = 101;
            for (int j = i - 27; j <= i; j++) { hi = Math.max(hi, rsi[j]); lo = Math.min(lo, rsi[j]); }
            raw[i] = (rsi[i] - lo) / (hi - lo) * 100;
            if (i >= 43) k[i] = (raw[i] + raw[i - 1] + raw[i - 2]) / 3;
            if (i >= 45) dd[i] = (k[i] + k[i - 1] + k[i - 2]) / 3;
        }
        int z = p.length - 1;
        return new double[]{k[z], dd[z], k[z - 1], dd[z - 1]};
    }

    // ── All five together ────────────────────────────────────────────────────

    static Candidate cand(String s, double ratio) {
        return new Candidate(s, null, 98, 100, -2, 1_000_000 * ratio, 900_000, 1_000_000, ratio, "2026-12-09 11:20:00");
    }

    @Test
    void judgeKeepsOnlyFullSignalsOncePerStockHighestRatioFirst() {
        Result good = new Result(r(85, 88, 92, 90), null), crossOnly = new Result(r(60, 70, 75, 72), null), hotOnly = new Result(r(92, 90, 91, 89), null);
        List<Candidate> c = List.of(cand("AAA", 1.2), cand("BBB", 3.4), cand("CCC", 2.0), cand("DDD", 2.5), cand("EEE", 5), cand("BBB", 3.4), cand("FFF", 9));
        Map<String, Result> res = Map.of("AAA", good, "BBB", good, "CCC", crossOnly, "DDD", hotOnly, "EEE", Result.none("no completed candles"), "FFF", good);
        FnoStochSellService.Check out = FnoStochSellService.judge(c, res, Map.of("BBB", "dhan"), Set.of("FFF"));
        assertEquals(List.of("BBB", "AAA"), out.signals.stream().map(s -> s.c().symbol()).toList());
        assertEquals("dhan", out.signals.get(0).source());
        assertEquals(4, out.judged);
        assertEquals(3, out.crossed);
        assertEquals(3, out.overbought);
        assertEquals(List.of("EEE"), out.notJudged.get("no completed candles"));
        assertEquals(List.of("FFF"), out.notJudged.get("price step that looks like a split or bonus"));
    }

    private static double[] walk(Random rnd, int n) {
        double[] p = new double[n];
        double v = 1000;
        for (int i = 0; i < n; i++) p[i] = v *= 1 + rnd.nextGaussian() * 0.004;
        return p;
    }

    private static Bar last(List<Bar> b) { return b.get(b.size() - 1); }
}
