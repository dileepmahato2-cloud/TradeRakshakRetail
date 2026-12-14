package com.traderakshak.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.broker.BrokerModels.OptionLeg;
import com.traderakshak.broker.DhanBrokerAdapterAccess;
import com.traderakshak.service.FnoSellRules.*;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** The F&O Volume Sell secondary layer: buildup, score, PE strikes, plan, outcome, stats, Strict mode. */
class FnoSellRulesTest {

    final Config c = Config.defaults();

    // ── Buildup ──────────────────────────────────────────────────────────────

    @Test
    void eachBuildupCase() {
        assertEquals(Buildup.LONG_BUILDUP, FnoSellRules.buildup(1.2, 5.0, 3));
        assertEquals(Buildup.SHORT_BUILDUP, FnoSellRules.buildup(-1.2, 5.0, 3));
        assertEquals(Buildup.LONG_UNWINDING, FnoSellRules.buildup(-1.2, -5.0, 3));
        assertEquals(Buildup.SHORT_COVERING, FnoSellRules.buildup(1.2, -5.0, 3));
    }

    @Test
    void smallOiChangeOrFlatPriceIsNeutralAndMissingIsUnknown() {
        assertEquals(Buildup.NEUTRAL, FnoSellRules.buildup(-2.0, 2.99, 3));
        assertEquals(Buildup.NEUTRAL, FnoSellRules.buildup(-2.0, -2.5, 3));
        assertEquals(Buildup.SHORT_BUILDUP, FnoSellRules.buildup(-2.0, 3.0, 3));   // the band is exclusive
        assertEquals(Buildup.NEUTRAL, FnoSellRules.buildup(0.0, 8.0, 3));
        assertEquals(Buildup.UNKNOWN, FnoSellRules.buildup(null, 8.0, 3));
        assertEquals(Buildup.UNKNOWN, FnoSellRules.buildup(-1.0, null, 3));
        assertEquals(Buildup.SHORT_BUILDUP, FnoSellRules.buildup(-1.0, 2.0, 1));  // configurable band
    }

    // ── Score ────────────────────────────────────────────────────────────────

    private ScoreInputs inputs(Buildup b, Double vwap, Double prevLow, Double ema, Double nifty, Double callChg, Double putChg,
                               Boolean next, LocalTime seen, Boolean event) {
        return new ScoreInputs(b, -1.0, 5.0, 100, vwap, prevLow, null, ema, 1_500_000, 1_000_000,
            nifty, null, null, callChg, putChg, next, seen, event, event != null && event ? "Results" : null);
    }

    @Test
    void everyConfirmationAddsUpAndClampsAt100() {
        ScoreResult r = FnoSellRules.score(inputs(Buildup.SHORT_BUILDUP, 101.0, 100.5, 102.0, -0.4, 5000.0, -3000.0,
            true, LocalTime.of(11, 0), false), c);
        // 50 + 15 buildup + 0 volume + 5 VWAP + 5 low + 5 EMA + 5 index + 5 chain + 5 next candle = 95
        assertEquals(95, r.score());
        assertEquals("Strong", r.label());
        assertTrue(r.checks().stream().allMatch(ch -> ch.status() == Status.PASS));
        assertEquals(FnoSellRules.CHECK_KEYS, r.checks().stream().map(Check::key).toList());

        Config generous = new Config(3, 80, 30, 8, -20, 1.5, 0, 5, 5, 5, 20, 5, 5, 5, 15, -5, 15, 30, -10, true,
            75, 60, 60, 0.45, 0.6, 2, 60, 1, 50, 10, 5, 20, 2, 3, 3);
        assertEquals(100, FnoSellRules.score(inputs(Buildup.SHORT_BUILDUP, 101.0, 100.5, 102.0, -0.4, 5000.0, -3000.0,
            true, LocalTime.of(11, 0), false), generous).score());
    }

    @Test
    void shortCoveringAndPenaltiesSubtract() {
        // 50 - 20 short covering - 5 closing window - 10 event = 15
        ScoreResult r = FnoSellRules.score(inputs(Buildup.SHORT_COVERING, 99.0, 99.0, 99.0, 0.3, -1.0, 1.0,
            false, LocalTime.of(15, 15), true), c);
        assertEquals(15, r.score());
        assertEquals("Weak", r.label());
        assertEquals(-5, r.checks().stream().filter(ch -> ch.key().equals("TIMING")).findFirst().orElseThrow().points());
        // The opening window is penalised too.
        ScoreResult open = FnoSellRules.score(inputs(Buildup.LONG_UNWINDING, null, null, null, null, null, null,
            null, LocalTime.of(9, 20), false), c);
        assertEquals(50 + 8 - 5, open.score());
    }

    @Test
    void missingDataIsNaAndScoresNothing() {
        ScoreResult r = FnoSellRules.score(new ScoreInputs(Buildup.UNKNOWN, null, null, 100, null, null, null, null,
            0, 0, null, null, null, null, null, null, null, null, null), c);
        assertEquals(50, r.score());
        assertEquals("Weak", r.label());
        assertTrue(r.checks().stream().allMatch(ch -> ch.status() == Status.NA && ch.points() == 0));
    }

    @Test
    void labelsFollowTheThresholds() {
        assertEquals("Strong", FnoSellRules.label(75, c));
        assertEquals("Moderate", FnoSellRules.label(74, c));
        assertEquals("Moderate", FnoSellRules.label(60, c));
        assertEquals("Weak", FnoSellRules.label(59, c));
    }

    @Test
    void settingsOverrideDefaultsAndBadValuesFallBack() {
        Map<String, Double> s = Map.of("fno.sell.score.short_buildup", 20.0, "fno.sell.label.strong_min", 80.0);
        Config cfg = Config.from((k, d) -> s.getOrDefault(k, d));
        assertEquals(20, cfg.ptsShortBuildup());
        assertEquals(80, cfg.strongMin());
        assertEquals(8, cfg.ptsLongUnwinding());
        assertEquals(c, Config.from((k, d) -> d));
    }

    @Test
    void emaNextCandleAndOptionOiFlow() {
        List<Double> closes = new ArrayList<>();
        for (int i = 0; i < 20; i++) closes.add(100.0);
        assertEquals(100.0, FnoSellRules.ema(closes, 20), 1e-9);
        closes.add(121.0);
        assertEquals(102.0, FnoSellRules.ema(closes, 20), 1e-9);          // 121*2/21 + 100*19/21
        assertNull(FnoSellRules.ema(List.of(1.0, 2.0), 20));

        // First seen 10:02 lives in the 10:00-10:15 candle; valid from 10:15.
        assertNull(FnoSellRules.nextCandleValid(LocalTime.of(10, 2), LocalTime.of(10, 14), 15));
        assertEquals(Boolean.TRUE, FnoSellRules.nextCandleValid(LocalTime.of(10, 2), LocalTime.of(10, 15), 15));
        assertEquals(Boolean.TRUE, FnoSellRules.nextCandleValid(LocalTime.of(15, 5), LocalTime.of(15, 15), 15));
        assertNull(FnoSellRules.nextCandleValid(null, LocalTime.of(15, 15), 15));

        List<OptionLeg> legs = new ArrayList<>();
        for (double k : new double[]{90, 95, 100, 105, 110}) {
            legs.add(leg(k, "CE", 5, 1000, 1100, 900, -0.5, null, null, null));   // call OI +200 each
            legs.add(leg(k, "PE", 5, 1000, 900, 1100, -0.5, null, null, null));   // put OI -200 each
        }
        Double[] flow = FnoSellRules.optionOiChange(legs, 101);
        assertEquals(600.0, flow[0]);     // calls at 100, 105, 110
        assertEquals(-600.0, flow[1]);    // puts at 100, 95, 90
        legs.set(0, new OptionLeg(90, "CE", "x", 5.0, 1000.0, 10.0));        // a leg with no previous OI outside the window
        assertEquals(600.0, FnoSellRules.optionOiChange(legs, 101)[0]);
        legs.set(5, new OptionLeg(100, "PE", "x", 5.0, 1000.0, 10.0));       // inside the put window: unknown
        assertNull(FnoSellRules.optionOiChange(legs, 101)[1]);
    }

    // ── PE strike scoring ────────────────────────────────────────────────────

    private static OptionLeg leg(double k, String t, double ltp, double vol, double oi, double prevOi,
                                 Double delta, Double theta, Double bid, Double ask) {
        return new OptionLeg(k, t, "id" + k, ltp, oi, vol, prevOi, delta, theta, 20.0, bid, ask);
    }

    @Test
    void prefersDeltaBandTightSpreadAndLiquidity() {
        int lot = 100;
        List<OptionLeg> legs = List.of(
            leg(90, "PE", 0.8, 50_000, 900_000, 800_000, -0.10, -0.05, 0.75, 0.85),   // deep OTM
            leg(95, "PE", 2.5, 50_000, 900_000, 800_000, -0.30, -0.10, 2.45, 2.55),
            leg(100, "PE", 5.0, 50_000, 900_000, 800_000, -0.50, -0.15, 4.98, 5.02),  // ATM, in the band
            leg(105, "PE", 8.0, 50_000, 900_000, 800_000, -0.58, -0.15, 7.96, 8.04),  // 1 ITM, in the band
            leg(110, "PE", 12.0, 500, 2_000, 2_000, -0.75, -0.10, 11.0, 13.0));       // thin, wide
        TradePlan plan = FnoSellRules.plan(100, 101.0, 103.0, 2.0);
        List<StrikePick> picks = FnoSellRules.pickPuts(legs, 100, "2026-12-29", 40.0, lot, plan, c, 2);
        assertEquals(2, picks.size());
        assertEquals(Set.of(100.0, 105.0), Set.of(picks.get(0).strike(), picks.get(1).strike()));
        assertEquals(100.0, picks.get(0).strike());                    // 105 loses 10 for a 1% spread
        StrikePick atm = picks.get(0);
        assertEquals(30 + 10 + 10 + 10, atm.score());                  // delta, IV %ile, spread, liquidity
        assertEquals(100_000.0, atm.oiChange());
        // Premium levels follow the underlying plan through delta: stop 101 (VWAP), target 98.
        assertEquals(4.5, atm.stopLoss());
        assertEquals(6.0, atm.target());
        assertTrue(atm.reasons().stream().anyMatch(s -> s.startsWith("Delta -0.5")));
    }

    @Test
    void penalisesHighIvPercentileHighThetaAndDeepOtm() {
        List<OptionLeg> legs = List.of(
            leg(100, "PE", 2.0, 50_000, 900_000, 800_000, -0.50, -0.30, 1.995, 2.005), // theta 15% of premium a day
            leg(80, "PE", 0.5, 50_000, 900_000, 800_000, -0.05, -0.01, 0.49, 0.51));
        List<StrikePick> picks = FnoSellRules.pickPuts(legs, 100, "2026-12-29", 85.0, 100, null, c, 2);
        assertEquals(1, picks.size());
        assertEquals(30 - 10 + 10 + 10 - 10, picks.get(0).score());   // band, high IV %ile, spread, liquid, theta
        assertNull(picks.get(0).stopLoss());                           // no plan, no premium levels
    }

    @Test
    void withoutDeltaPrefersAtmAndOneItm() {
        List<OptionLeg> legs = new ArrayList<>();
        for (double k : new double[]{85, 90, 95, 100, 105, 110})
            legs.add(new OptionLeg(k, "PE", "i" + k, 3.0, null, null));
        List<StrikePick> picks = FnoSellRules.pickPuts(legs, 100, "2026-12-29", null, 1, null, c, 2);
        assertEquals(List.of(100.0, 105.0), picks.stream().map(StrikePick::strike).sorted().toList());
        assertTrue(FnoSellRules.useNextExpiry(1, c));
        assertFalse(FnoSellRules.useNextExpiry(2, c));
    }

    // ── Plan, outcome, stats ─────────────────────────────────────────────────

    @Test
    void planUsesTheNearerLevelAboveThePrice() {
        TradePlan p = FnoSellRules.plan(100, 101.0, 104.0, 2.0);
        assertEquals("VWAP", p.stopBasis());
        assertEquals(98.0, p.target(), 1e-9);
        TradePlan s = FnoSellRules.plan(100, 99.0, 104.0, 2.0);      // VWAP below the price: swing high
        assertEquals("Swing high", s.stopBasis());
        assertEquals(92.0, s.target(), 1e-9);
        assertNull(FnoSellRules.plan(100, 99.0, 99.5, 2.0).stopLoss());
    }

    @Test
    void outcomes() {
        LocalDate d = LocalDate.of(2026, 12, 1);
        DayBar quiet = new DayBar(d, 100.5, 99.5, 100);
        assertEquals("TARGET_HIT", FnoSellRules.outcome(100, 102.0, 96.0, List.of(quiet, new DayBar(d.plusDays(1), 101, 95.5, 96.5)), 3).result());
        assertEquals(2.0, FnoSellRules.outcome(100, 102.0, 96.0, List.of(new DayBar(d, 101, 95, 96)), 3).r());
        assertEquals("SL_HIT", FnoSellRules.outcome(100, 102.0, 96.0, List.of(new DayBar(d, 102.5, 99, 101)), 3).result());
        assertEquals("SL_HIT", FnoSellRules.outcome(100, 102.0, 96.0, List.of(new DayBar(d, 103, 95, 99)), 3).result());
        Outcome t = FnoSellRules.outcome(100, 102.0, 96.0, List.of(quiet, quiet, new DayBar(d, 100.5, 98.5, 99)), 3);
        assertEquals("TIME_EXIT", t.result());
        assertEquals(0.5, t.r());
        assertEquals("OPEN", FnoSellRules.outcome(100, 102.0, 96.0, List.of(quiet), 3).result());
        assertEquals("NO_PLAN", FnoSellRules.outcome(100, null, null, List.of(quiet), 3).result());
    }

    @Test
    void statsCompareTheExistingLogicWithEachGroup() {
        List<Tracked> rows = List.of(
            new Tracked("SHORT_BUILDUP", 80, "Strong", Map.of("VWAP", "PASS"), "TARGET_HIT", 2.0),
            new Tracked("SHORT_BUILDUP", 76, "Strong", Map.of("VWAP", "PASS"), "SL_HIT", -1.0),
            new Tracked("SHORT_COVERING", 40, "Weak", Map.of("VWAP", "FAIL"), "SL_HIT", -1.0),
            new Tracked(null, null, null, null, "OPEN", null));
        Map<String, Map<String, Object>> g = new HashMap<>();
        for (Map<String, Object> m : FnoSellRules.stats(rows)) g.put(String.valueOf(m.get("key")), m);
        assertEquals(4, g.get("ALL").get("signals"));
        assertEquals(3, g.get("ALL").get("decided"));
        assertEquals(33.33, g.get("ALL").get("win_rate"));
        assertEquals(0.0, g.get("ALL").get("expectancy_r"));
        assertEquals(50.0, g.get("LABEL_STRONG").get("win_rate"));
        assertEquals(0.5, g.get("BUILDUP_SHORT_BUILDUP").get("expectancy_r"));
        assertEquals(0.0, g.get("BUILDUP_SHORT_COVERING").get("win_rate"));
        assertEquals(2, g.get("PASS_VWAP").get("signals"));
        assertNull(g.get("LABEL_MODERATE").get("win_rate"));
    }

    // ── Strict mode and the regression rule ──────────────────────────────────

    /** The existing rule on a fixed set of stocks, rows built as the service builds them, then the secondary layer. */
    private List<Map<String, Object>> existingSignalsWithSecondaryLayer() {
        List<Map<String, Object>> rows = new ArrayList<>();
        Random rnd = new Random(7);
        for (int s = 0; s < 60; s++) {
            List<double[]> past = new ArrayList<>();
            for (int i = 0; i < 20; i++) past.add(new double[]{100 + rnd.nextGaussian(), 1_000_000 * (0.7 + rnd.nextDouble() * 0.6)});
            double price = 100 + rnd.nextGaussian() * 2, vol = 1_000_000 * (0.5 + rnd.nextDouble() * 1.5);
            var cand = FnoVolumeSellService.evaluate("S" + s, "Sector", price, vol, past, "2026-12-10 15:15:00");
            if (cand == null) continue;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("symbol", cand.symbol());
            row.put("close", cand.price());
            row.put("change_pct", cand.changePct());
            row.put("volume", cand.volume());
            row.put("relative_volume", cand.relativeVolume());
            rows.add(row);
        }
        return rows;
    }

    private void addLayer(List<Map<String, Object>> rows) {
        Buildup[] kinds = Buildup.values();
        int i = 0;
        for (Map<String, Object> row : rows) {
            Buildup b = kinds[i++ % kinds.length];
            ScoreResult r = FnoSellRules.score(new ScoreInputs(b, -1.0, 5.0, (double) row.get("close"), i % 2 == 0 ? 200.0 : 1.0,
                null, null, null, (double) row.get("volume"), 1_000_000, null, null, null, null, null, null,
                LocalTime.of(11, 0), false, null), c);
            row.put("buildup", b.name());
            row.put("score", r.score());
            row.put("score_label", r.label());
            row.put("checks", r.checks().stream().map(Check::toMap).toList());
        }
    }

    @Test
    void strictModeOffReturnsExactlyTheExistingSignals() {
        List<Map<String, Object>> before = existingSignalsWithSecondaryLayer();
        List<Map<String, Object>> snapshot = new ArrayList<>();
        for (Map<String, Object> r : before) snapshot.add(new LinkedHashMap<>(r));
        assertTrue(before.size() >= 5, "the fixture must produce signals: " + before.size());

        addLayer(before);
        Set<String> everyFilter = new LinkedHashSet<>(FnoSellRules.CHECK_KEYS);
        everyFilter.addAll(List.of("BUILDUP_BEARISH", "BUILDUP_SHORT", "NO_SHORT_COVERING"));
        List<Map<String, Object>> off = FnoSellRules.strictFilter(before, false, everyFilter, 99);

        assertSame(before, off);
        assertEquals(snapshot.stream().map(r -> r.get("symbol")).toList(), off.stream().map(r -> r.get("symbol")).toList());
        for (int i = 0; i < snapshot.size(); i++)
            for (Map.Entry<String, Object> e : snapshot.get(i).entrySet())
                assertEquals(e.getValue(), off.get(i).get(e.getKey()), "existing field " + e.getKey() + " unchanged");
    }

    @Test
    void strictModeOnHidesSignalsFailingTheChosenFilters() {
        List<Map<String, Object>> rows = existingSignalsWithSecondaryLayer();
        addLayer(rows);
        List<Map<String, Object>> bearish = FnoSellRules.strictFilter(rows, true, Set.of("BUILDUP_BEARISH"), null);
        assertFalse(bearish.isEmpty());
        assertTrue(bearish.size() < rows.size());
        assertTrue(bearish.stream().allMatch(r -> Set.of("SHORT_BUILDUP", "LONG_UNWINDING").contains(r.get("buildup"))));
        List<Map<String, Object>> vwap = FnoSellRules.strictFilter(rows, true, Set.of("VWAP"), null);
        assertTrue(vwap.stream().allMatch(r -> ((List<?>) r.get("checks")).stream()
            .anyMatch(o -> o instanceof Map<?, ?> m && "VWAP".equals(m.get("key")) && "PASS".equals(m.get("status")))));
        assertTrue(FnoSellRules.strictFilter(rows, true, Set.of(), 101).isEmpty());
        assertEquals(rows.size(), FnoSellRules.strictFilter(rows, true, Set.of(), null).size());
        // NA does not pass in Strict mode: nothing has a stored EMA here.
        assertTrue(FnoSellRules.strictFilter(rows, true, Set.of("EMA"), null).isEmpty());
    }

    // ── Dhan parsing of the new fields ───────────────────────────────────────

    @Test
    void parsesGreeksPreviousOiAndBookFromTheChain() throws Exception {
        String json = "{\"data\":{\"last_price\":1341.6,\"oc\":{\"1340.000000\":{\"pe\":{\"last_price\":12.4,\"oi\":2400,"
            + "\"previous_oi\":2000,\"volume\":30,\"security_id\":112,\"implied_volatility\":24.5,"
            + "\"top_bid_price\":12.3,\"top_ask_price\":12.5,\"greeks\":{\"delta\":-0.48,\"theta\":-0.9}}},"
            + "\"1320.000000\":{\"pe\":{\"last_price\":6.2,\"oi\":800,\"volume\":5,\"security_id\":113,"
            + "\"implied_volatility\":0,\"top_bid_price\":0}}}}}";
        var chain = DhanBrokerAdapterAccess.parse(new ObjectMapper().readTree(json));
        OptionLeg atm = chain.legs().stream().filter(l -> l.strike() == 1340).findFirst().orElseThrow();
        assertEquals(2000.0, atm.previousOi());
        assertEquals(-0.48, atm.delta());
        assertEquals(-0.9, atm.theta());
        assertEquals(24.5, atm.iv());
        assertEquals(12.3, atm.bid());
        assertEquals(12.5, atm.ask());
        OptionLeg otm = chain.legs().stream().filter(l -> l.strike() == 1320).findFirst().orElseThrow();
        assertNull(otm.previousOi());
        assertNull(otm.iv());                        // 0 from Dhan means unknown
        assertNull(otm.bid());
        assertNull(otm.delta());
    }

    @Test
    void parsesDetailedQuoteAndDailyOi() throws Exception {
        ObjectMapper m = new ObjectMapper();
        var q = DhanBrokerAdapterAccess.detailedQuote(m.readTree("{\"last_price\":1335.5,\"average_price\":1342.1,"
            + "\"oi\":1250000,\"volume\":900000,\"ohlc\":{\"open\":1350,\"high\":1352,\"low\":1330,\"close\":1349.9},"
            + "\"last_trade_time\":\"10/12/2026 15:14:59\"}"));
        assertEquals(1335.5, q.ltp());
        assertEquals(1342.1, q.vwap());
        assertEquals(1349.9, q.prevClose());
        assertEquals(1250000.0, q.openInterest());
        assertEquals(1352.0, q.high());
        assertNull(DhanBrokerAdapterAccess.detailedQuote(m.readTree("{\"last_price\":0}")));

        // 2026-12-08 and 2026-12-09, 00:00 IST.
        var oi = DhanBrokerAdapterAccess.dailyOi(m.readTree(
            "{\"timestamp\":[1796668200,1796754600],\"open_interest\":[1100000,0]}"));
        assertEquals(1, oi.size());
        assertEquals(1100000.0, oi.get(LocalDate.of(2026, 12, 8)));
    }
}
