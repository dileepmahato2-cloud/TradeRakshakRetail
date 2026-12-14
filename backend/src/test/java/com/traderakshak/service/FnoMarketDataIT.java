package com.traderakshak.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import com.traderakshak.service.FnoStochSellRules.Bar;
import com.traderakshak.service.FnoStochSellRules.Reading;
import com.traderakshak.service.FnoStochSellRules.Timeframe;
import com.traderakshak.service.FnoVolumeSellService.Candidate;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * F&O Volume Sell Signals on the LOCAL database's real contract list and candles. Reads only; the
 * broker is a fake where one is needed.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {"spring.datasource.password=123456", "sync.enabled=false",
                                  "server.ssl.enabled=false", "volbreakout.entry930.enabled=false"})
class FnoMarketDataIT {

    @PersistenceContext EntityManager em;
    @Autowired FnoVolumeSellService service;
    @Autowired FnoSellEnrichmentService layer;
    @Autowired TransactionTemplate tx;
    @Autowired TechnicalIndicatorEngine engine;
    @Autowired AppConfigService settings;
    @Autowired MarketCalendarService calendar;

    /** All five conditions replayed on daily candles; the first three alone must find more. */
    @Test
    @SuppressWarnings("unchecked")
    void theBacktestComparesFiveConditionsWithThree() {
        Map<String, Object> bt = layer.backtest(120);
        List<Map<String, Object>> groups = (List<Map<String, Object>>) bt.get("groups");
        System.out.println("BACKTEST " + bt.get("from") + " .. " + bt.get("to") + " sessions=" + bt.get("sessions") + " " + bt.get("note"));
        for (Map<String, Object> g : groups) if (((Number) g.get("signals")).intValue() > 0) System.out.println("  " + g);
        assertEquals("ALL", groups.get(0).get("key"));
        assertEquals("VOLUME_PRICE", groups.get(1).get("key"));
        assertTrue(((Number) groups.get(1).get("signals")).intValue() > ((Number) groups.get(0).get("signals")).intValue());
    }

    /** The list the scan starts from, against the real contract table. */
    @Test
    @SuppressWarnings("unchecked")
    void everyScannedStockIsAnFnoStock() {
        LocalDate day = LocalDate.of(2026, 12, 10);
        List<String> universe = service.fnoUniverse(day);
        List<String> options = em.createNativeQuery("SELECT DISTINCT UPPER(TRIM(underlying_symbol)) FROM dhan_instruments "
            + "WHERE exchange_segment='NSE_FNO' AND instrument='OPTSTK' AND expiry_date >= '2026-12-10'").getResultList();
        List<String> futures = em.createNativeQuery("SELECT DISTINCT UPPER(TRIM(underlying_symbol)) FROM dhan_instruments "
            + "WHERE exchange_segment='NSE_FNO' AND instrument='FUTSTK' AND expiry_date >= '2026-12-10'").getResultList();
        System.out.println("UNIVERSE " + universe.size() + " of " + futures.size() + " future underlyings; left out: "
            + futures.stream().filter(x -> !universe.contains(x)).toList());
        assertTrue(universe.size() > 150, "the F&O list is loaded");
        assertTrue(options.containsAll(universe) && futures.containsAll(universe));
        assertTrue(universe.stream().noneMatch(x -> x.contains("NSETEST")));
        assertTrue(universe.contains("RELIANCE"));

        // A stored row for a stock outside F&O is not shown.
        List<Map<String, Object>> rows = new ArrayList<>(List.of(new HashMap<>(Map.of("symbol", "RELIANCE")),
            new HashMap<>(Map.of("symbol", "011NSETEST")), new HashMap<>(Map.of("symbol", "CANTABIL"))));
        service.keepFnoOnly(day, rows);
        assertEquals(List.of("RELIANCE"), rows.stream().map(r -> r.get("symbol")).toList());
    }

    /**
     * OI buildup from the broker's answer to the row the screen gets, over a morning: the previous
     * session's OI fails first, then arrives, then the futures price and OI move. The broker is a fake.
     */
    @Test
    void oiBuildupFollowsNewData() throws Exception {
        LocalDate day = LocalDate.of(2026, 12, 10), prev = LocalDate.of(2026, 12, 9);
        var accounts = org.mockito.Mockito.mock(com.traderakshak.broker.BrokerAccounts.class);
        var registry = org.mockito.Mockito.mock(com.traderakshak.broker.BrokerRegistry.class);
        var market = org.mockito.Mockito.mock(com.traderakshak.broker.MarketDataProvider.class);
        var history = org.mockito.Mockito.mock(com.traderakshak.broker.HistoricalDataProvider.class);
        var any = new com.traderakshak.broker.BrokerModels.BrokerAccount(1L, "fake", "c", "t");
        org.mockito.Mockito.when(accounts.registry()).thenReturn(registry);
        org.mockito.Mockito.when(accounts.active(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any())).thenReturn(any);
        org.mockito.Mockito.when(registry.call(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any())).thenAnswer(i -> {
                com.traderakshak.broker.BrokerRegistry.BrokerCall<com.traderakshak.broker.BrokerAdapter, Object> c = i.getArgument(4);
                return c.apply(i.getArgument(2) == com.traderakshak.broker.MarketDataProvider.class ? market : history);
            });
        double[] fut = {1490, 1_100_000};                        // price (previous close 1500), OI
        boolean[] historyUp = {false};
        org.mockito.Mockito.when(market.detailedQuotes(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any())).thenAnswer(i -> {
                Map<com.traderakshak.broker.BrokerModels.ContractRef, com.traderakshak.broker.BrokerModels.DetailedQuote> m = new HashMap<>();
                for (com.traderakshak.broker.BrokerModels.ContractRef c : i.<Collection<com.traderakshak.broker.BrokerModels.ContractRef>>getArgument(2))
                    m.put(c, new com.traderakshak.broker.BrokerModels.DetailedQuote(fut[0], 1500.0, null, fut[1], 1.0, null, null, null, null));
                return new com.traderakshak.broker.BrokerModels.DetailedQuotes(Map.of(), m);
            });
        org.mockito.Mockito.when(history.contractDailyOpenInterest(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenAnswer(i -> {
                if (!historyUp[0]) throw new com.traderakshak.broker.BrokerModels.BrokerException("X", "token expired");
                return Map.of(prev, 1_000_000.0);
            });
        var fresh = new FnoSellEnrichmentService(settings, accounts, calendar, tx, engine);
        org.springframework.test.util.ReflectionTestUtils.setField(fresh, "em", em);

        Map<String, Object> r = enrichOne(fresh, day);
        assertEquals("UNKNOWN", r.get("buildup"));
        assertTrue(String.valueOf(r.get("buildup_note")).contains("token expired"), String.valueOf(r.get("buildup_note")));

        historyUp[0] = true;                                     // the login is renewed; three minutes pass
        ((Map<?, ?>) org.springframework.test.util.ReflectionTestUtils.getField(fresh, "prevOiFailed")).clear();
        r = enrichOne(fresh, day);
        assertEquals("SHORT_BUILDUP", r.get("buildup"));
        assertEquals(10.0, r.get("fut_oi_change_pct"));
        assertNull(r.get("buildup_note"));
        fut[1] = 900_000;
        assertEquals("LONG_UNWINDING", enrichOne(fresh, day).get("buildup"));
        fut[0] = 1512;
        assertEquals("SHORT_COVERING", enrichOne(fresh, day).get("buildup"));
        fut[1] = 1_200_000;
        assertEquals("LONG_BUILDUP", enrichOne(fresh, day).get("buildup"));
    }

    private Map<String, Object> enrichOne(FnoSellEnrichmentService layer, LocalDate day) {
        layer.refreshMarket(day, List.of("INFY"));
        Map<String, Object> row = new HashMap<>(Map.of("symbol", "INFY", "close", 1490.0, "volume", 1.0, "avg_volume_20", 1.0));
        layer.enrich(day, day.atTime(11, 0), List.of(row), k -> null);
        assertNull(row.get("enrichment_error"));
        return row;
    }

    /** All five conditions on the stored one-hour candles of Apr-Sep 2025, at every candle close. */
    @Test
    @SuppressWarnings("unchecked")
    void replayOnStoredMarketData() {
        List<String> syms = tx.execute(s -> em.createNativeQuery("SELECT DISTINCT UPPER(TRIM(underlying_symbol)) FROM dhan_instruments "
            + "WHERE exchange_segment='NSE_FNO' AND instrument='FUTSTK'").getResultList());
        List<Object[]> h = tx.execute(s -> em.createNativeQuery("SELECT DISTINCT ON (UPPER(TRIM(symbol)), candle_time) UPPER(TRIM(symbol)), candle_time, close, volume "
            + "FROM broker_market_candles WHERE candle_mode='INTRADAY' AND interval_minutes=60 AND close>0 AND trade_date BETWEEN '2025-04-01' AND '2025-09-30' "
            + "AND UPPER(TRIM(symbol)) IN (:s) ORDER BY UPPER(TRIM(symbol)), candle_time, updated_at DESC NULLS LAST").setParameter("s", syms).getResultList());
        List<Object[]> d = tx.execute(s -> em.createNativeQuery("SELECT DISTINCT ON (UPPER(TRIM(symbol)), trade_date) UPPER(TRIM(symbol)), trade_date, close, COALESCE(total_volume,volume) "
            + "FROM broker_market_candles WHERE candle_mode='DAILY' AND close>0 AND trade_date BETWEEN '2025-04-01' AND '2025-09-30' "
            + "AND UPPER(TRIM(symbol)) IN (:s) ORDER BY UPPER(TRIM(symbol)), trade_date, updated_at DESC NULLS LAST").setParameter("s", syms).getResultList());
        org.junit.jupiter.api.Assumptions.assumeTrue(h.size() > 10_000, "no stored one-hour candles for 2025");
        Map<String, List<Bar>> bars = new TreeMap<>();
        Map<String, Map<String, Double>> cum = new HashMap<>(), full = new HashMap<>();
        for (Object[] r : h) {
            String sym = (String) r[0];
            LocalDateTime t = FnoStochSellService.parseTime(String.valueOf(r[1]));
            bars.computeIfAbsent(sym, k -> new ArrayList<>()).add(new Bar(t, ((Number) r[2]).doubleValue()));
            full.computeIfAbsent(sym, k -> new HashMap<>()).merge(t.toLocalDate().toString(), ((Number) r[3]).doubleValue(), Double::sum);
            cum.computeIfAbsent(sym, k -> new HashMap<>()).put(t.toString(), full.get(sym).get(t.toLocalDate().toString()));
        }
        Map<String, TreeMap<String, double[]>> daily = new HashMap<>();
        for (Object[] r : d) daily.computeIfAbsent((String) r[0], k -> new TreeMap<>()).put(String.valueOf(r[1]),
            new double[]{((Number) r[2]).doubleValue(), ((Number) r[3]).doubleValue()});

        // The stored holiday calendar starts in 2026, so for 2025 a session is a day with daily candles.
        Set<String> sessions = new HashSet<>();
        daily.values().forEach(m -> sessions.addAll(m.keySet()));

        // Cumulative intraday volume against the stored full-day volume.
        int days = 0, within = 0;
        for (String s : full.keySet()) for (Map.Entry<String, Double> e : full.get(s).entrySet()) {
            double[] x = daily.getOrDefault(s, new TreeMap<>()).get(e.getKey());
            if (x == null || x[1] <= 0) continue;
            days++;
            if (Math.abs(e.getValue() - x[1]) / x[1] <= 0.05) within++;
        }

        int judged = 0, cross = 0, zone = 0, both = 0;
        List<String> signals = new ArrayList<>();
        for (Map.Entry<String, List<Bar>> e : bars.entrySet()) {
            List<Bar> b = e.getValue();
            TreeMap<String, double[]> dd = daily.getOrDefault(e.getKey(), new TreeMap<>());
            for (int i = 149; i < b.size(); i++) {
                LocalDateTime now = Timeframe.HOUR.endOf(b.get(i).start()).plusMinutes(2);
                // The bars after this one are in the list on purpose: the rule has to ignore them.
                Reading r = FnoStochSellRules.read(engine, b.subList(Math.max(0, i - 219), Math.min(b.size(), i + 2)), Timeframe.HOUR, now,
                    b.get(i).start(), true, x -> sessions.contains(x.toString())).reading();
                if (r == null) continue;
                judged++;
                if (r.bearishCross()) cross++;
                if (r.overbought()) zone++;
                if (!r.qualifies()) continue;
                both++;
                String day = b.get(i).start().toLocalDate().toString();
                List<double[]> past = new ArrayList<>(dd.headMap(day, false).descendingMap().values());
                if (past.size() < 20) continue;
                Candidate c = FnoVolumeSellService.evaluate(e.getKey(), null, b.get(i).close(), cum.get(e.getKey()).get(b.get(i).start().toString()),
                    past.subList(0, 20), "");
                if (c != null) signals.add(b.get(i).start() + " " + e.getKey());
            }
        }
        Collections.sort(signals);
        System.out.println("VOLUME days=" + days + " within5pct=" + within);
        System.out.println("REPLAY judged=" + judged + " cross=" + cross + " zone=" + zone + " cross+zone=" + both + " allFive=" + signals.size());
        signals.forEach(x -> System.out.println("SIG " + x));
        assertTrue(judged > 10_000);
        assertTrue(signals.size() > 0 && signals.size() < both && both < cross);
    }
}
