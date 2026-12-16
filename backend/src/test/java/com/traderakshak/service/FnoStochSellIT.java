package com.traderakshak.service;

import com.traderakshak.broker.BrokerAccounts;
import com.traderakshak.broker.BrokerModels;
import com.traderakshak.broker.BrokerRegistry;
import com.traderakshak.broker.HistoricalDataProvider;
import com.traderakshak.service.FnoStochSellRules.Bar;
import com.traderakshak.service.FnoStochSellRules.Reading;
import com.traderakshak.service.FnoStochSellRules.Timeframe;
import com.traderakshak.service.FnoVolumeSellService.Candidate;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * F&O Volume Sell Signals, the one four-condition list: a trading day from check to screen, and a
 * day worked out later from stored candles. Builds its own database from all migrations and drops
 * it afterwards; the broker and the live scan are fakes.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {"spring.datasource.password=123456", "sync.enabled=false", "server.ssl.enabled=false",
                                  "volbreakout.entry930.enabled=false", "spring.flyway.enabled=true"})
class FnoStochSellIT {

    private static final String DB = "traderakshak_fno_test", HOST = "jdbc:postgresql://localhost:5432/";

    private static void admin(String... sql) throws Exception {
        try (Connection c = DriverManager.getConnection(HOST + "postgres", "postgres", "123456"); Statement s = c.createStatement()) {
            for (String q : sql) s.execute(q);
        }
    }

    @DynamicPropertySource
    static void ownDatabase(DynamicPropertyRegistry r) throws Exception {
        admin("DROP DATABASE IF EXISTS " + DB + " WITH (FORCE)", "CREATE DATABASE " + DB);
        var dir = Files.createTempDirectory("tr-fno");
        r.add("spring.datasource.url", () -> HOST + DB);
        r.add("app.storage.data-dir", dir::toString);
    }

    @AfterAll
    static void dropDatabase() throws Exception { admin("DROP DATABASE IF EXISTS " + DB + " WITH (FORCE)"); }

    static final LocalDate DAY = LocalDate.of(2000, 1, 5);               // a Wednesday

    @PersistenceContext EntityManager em;
    @Autowired TransactionTemplate tx;
    @Autowired TechnicalIndicatorEngine engine;
    @Autowired FnoStochSellService wired;
    @Autowired FnoVolumeSellService realScanner;
    @Autowired FnoSellEnrichmentService layer;
    @Autowired JdbcTemplate jdbc;

    FnoVolumeSellService scanner;
    BrokerAccounts accounts;
    MarketCalendarService calendar;
    HistoricalDataProvider broker;
    FnoStochSellService service;

    @BeforeEach
    void setUp() throws Exception {
        cleanup();
        scanner = mock(FnoVolumeSellService.class);
        accounts = mock(BrokerAccounts.class);
        broker = mock(HistoricalDataProvider.class);
        BrokerRegistry registry = mock(BrokerRegistry.class);
        calendar = mock(MarketCalendarService.class);
        when(calendar.isTradingDay(any())).thenAnswer(i -> FnoStochSellRulesTest.WEEKDAYS.test(i.getArgument(0)));
        when(calendar.isAutomationWindowOpen()).thenReturn(true);
        when(accounts.registry()).thenReturn(registry);
        when(accounts.active(anyLong(), any())).thenReturn(new BrokerModels.BrokerAccount(1L, "fake", "c", "t"));
        when(broker.key()).thenReturn("fake");
        when(broker.displayName()).thenReturn("Fake");
        when(registry.call(anyLong(), any(), any(), anyString(), any())).thenAnswer(i -> {
            BrokerRegistry.BrokerCall<HistoricalDataProvider, Object> c = i.getArgument(4);
            return c.apply(broker);
        });
        service = new FnoStochSellService(scanner, calendar, accounts, engine, tx, layer);
        ReflectionTestUtils.setField(service, "em", em);
    }

    @AfterEach
    void cleanup() {
        tx.executeWithoutResult(s -> {
            em.createNativeQuery("DELETE FROM fno_stoch_sell_signals WHERE signal_date < '2001-01-01'").executeUpdate();
            em.createNativeQuery("DELETE FROM fno_stoch_sell_runs WHERE signal_date < '2001-01-01'").executeUpdate();
            em.createNativeQuery("DELETE FROM broker_market_candles WHERE trade_date < '2001-01-01'").executeUpdate();
            em.createNativeQuery("DELETE FROM dhan_instruments WHERE expiry_date < '2001-01-01'").executeUpdate();
        });
    }

    /** A price path whose candle at {@code crossAt} qualifies while the ones beside it do not. */
    private List<Bar> pathCrossingAt(LocalDateTime crossAt, LocalDateTime end) {
        for (int seed = 0; seed < 20000; seed++) {
            Random rnd = new Random(seed);
            double[] p = new double[200];
            double v = 500;
            for (int i = 0; i < p.length; i++) p[i] = v *= 1 + rnd.nextGaussian() * 0.004;
            List<Bar> bars = FnoStochSellRulesTest.hours(end, 200, i -> p[i]);
            boolean ok = true;
            for (Bar b : bars.subList(196, 200)) {
                LocalDateTime done = Timeframe.HOUR.endOf(b.start()).plusMinutes(2);
                Reading r = FnoStochSellRules.read(engine, bars, Timeframe.HOUR, done, b.start(), true, FnoStochSellRulesTest.WEEKDAYS).reading();
                if (r == null || r.qualifies() != b.start().equals(crossAt)) ok = false;
            }
            if (ok) return bars;
        }
        throw new AssertionError("no path found");
    }

    private FnoVolumeSellService.Scan scan(Candidate... c) {
        FnoVolumeSellService.Scan s = new FnoVolumeSellService.Scan();
        s.universe = 210;
        s.evaluated = 205;
        for (Candidate x : c) {
            s.candidates.add(x);
            s.quotes.put(x.symbol(), new BrokerModels.Quote(x.symbol(), x.price(), 0, 0, 0, 0, x.volume(), x.quoteTime()));
        }
        return s;
    }

    private static Candidate cand(String sym, double price, double volume) {
        return new Candidate(sym, null, price, 100, price - 100, volume, 900_000, 1_000_000, Math.round(volume / 10_000) / 100.0, "q");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aTradingDayFromCheckToScreen() throws Exception {
        LocalDateTime cross = DAY.atTime(10, 15), end = DAY.atTime(12, 15);
        List<Bar> path = pathCrossingAt(cross, end);
        // The vendor returns everything up to the forming candle, as Dhan does - and that candle's
        // close is far from where it ends, so reading it (then, or later from a cache) would show.
        when(broker.candles(any(), any())).thenAnswer(i -> {
            BrokerModels.CandleRequest r = i.getArgument(1);
            if (!r.symbol().equals("RELIANCE")) throw new BrokerModels.BrokerException("X", "down");
            List<BrokerModels.Candle> out = new ArrayList<>();
            for (Bar b : path) if (!b.start().isAfter(clock)) out.add(new BrokerModels.Candle(b.start() + ":00", 0, 0, 0,
                Timeframe.HOUR.endOf(b.start()).isAfter(clock) ? b.close() * 1.05 : b.close(), 1));
            return out;
        });
        when(scanner.scan(DAY)).thenAnswer(i -> scan(cand("RELIANCE", 98, 1_500_000), cand("TCS", 99, 1_300_000)));

        // 10:40 - the crossing candle (10:15-11:15) is still forming: nothing.
        at(DAY.atTime(10, 40));
        Map<String, Object> v = service.view(DAY, Timeframe.HOUR, clock);
        assertEquals(List.of(), v.get("rows"));
        assertEquals("No F&O stock met all four conditions so far today.", v.get("message"));
        assertEquals(2, ((Map<String, Object>) v.get("check")).get("volume_price"));
        assertEquals(1, ((Map<String, Object>) v.get("check")).get("stoch_judged"), "TCS has no candles and is not judged");
        assertTrue(String.valueOf(((Map<String, Object>) v.get("check")).get("notes")).contains("TCS"));

        // 11:17 - it has closed: one signal, active, with its candle and time.
        at(DAY.atTime(11, 17));
        v = service.view(DAY, Timeframe.HOUR, clock);
        Map<String, Object> row = ((List<Map<String, Object>>) v.get("rows")).get(0);
        assertEquals("RELIANCE", row.get("symbol"));
        assertEquals("ACTIVE", row.get("status"));
        assertEquals("2000-01-05 10:15", row.get("candle_start"));
        assertEquals("2000-01-05 11:15", row.get("candle_end"));
        assertEquals("2000-01-05 11:17:00", row.get("signal_at"));
        assertEquals("fake", row.get("candle_source"));
        assertEquals("RELIANCE", row.get("company_name"), "no company name is stored here: the symbol stands in");
        assertTrue((double) row.get("stoch_k") > 80 && (double) row.get("stoch_d") > 80);
        for (String k : List.of("price", "prev_close", "volume", "avg_volume_20", "prev_volume", "volume_ratio")) assertNotNull(row.get(k), k);

        // The option chain and the futures quote have not arrived: what is there is stored, and stays open.
        assertEquals(false, jdbc.queryForObject("SELECT details_final FROM fno_stoch_sell_signals", Boolean.class));
        verify(scanner, atLeastOnce()).watch(eq(DAY), argThat(l -> l.size() == 1 && l.get(0).symbol().equals("RELIANCE")));

        // 11:18 - same candle, new price and volume: still one row; the stored values stay, the screen moves.
        when(scanner.scan(DAY)).thenAnswer(i -> scan(cand("RELIANCE", 97, 1_800_000)));
        when(scanner.describe(eq(DAY), any(), any())).thenAnswer(i -> {
            Candidate c = i.<List<Candidate>>getArgument(2).get(0);
            Map<String, Object> d = new HashMap<>(Map.of("symbol", "RELIANCE", "strike", c.price() - 2, "option_type", "PE", "premium", c.price() / 10,
                "oi", 5000.0, "lot_size", 500, "expiry", "2000-01-27", "buildup", "SHORT_BUILDUP", "buildup_label", "Short buildup", "score", 70));
            d.put("score_label", "Moderate");
            d.put("checks", List.of(Map.of("key", "VWAP", "status", "PASS")));
            d.put("plan", Map.of("entry", c.price(), "stop_loss", c.price() + 2, "target", c.price() - 4, "stop_basis", "Swing high"));
            return List.of(d);
        });
        at(DAY.atTime(11, 18));
        v = service.view(DAY, Timeframe.HOUR, clock);
        assertEquals(1, ((List<?>) v.get("rows")).size());
        row = ((List<Map<String, Object>>) v.get("rows")).get(0);
        assertEquals(97.0, row.get("price"));
        assertEquals(1.8, row.get("volume_ratio"));
        assertEquals(98.0, row.get("price_at_signal"));
        assertEquals("2000-01-05 11:17:00", row.get("signal_at"));
        // The extra columns: worked out on the price now, the trade plan on the price at the signal.
        assertEquals(95.0, row.get("strike"));
        assertEquals(9.7, (double) row.get("premium"), 1e-9);
        assertEquals("SHORT_BUILDUP", row.get("buildup"));
        assertEquals(100.0, ((Map<String, Object>) row.get("plan")).get("stop_loss"));
        assertEquals(true, jdbc.queryForObject("SELECT details_final FROM fno_stoch_sell_signals", Boolean.class));

        // 12:20 - the next candle closed below 80: the signal stays on record as an earlier one.
        at(DAY.atTime(12, 20));
        row = ((List<Map<String, Object>>) service.view(DAY, Timeframe.HOUR, clock).get("rows")).get(0);
        assertEquals("EARLIER", row.get("status"));

        // The next day, read back as history: the values at the signal.
        v = service.view(DAY, Timeframe.HOUR, DAY.plusDays(1).atTime(9, 0));
        row = ((List<Map<String, Object>>) v.get("rows")).get(0);
        assertEquals("RECORDED", row.get("status"));
        assertEquals(96.0, row.get("strike"), "what was stored with the signal, not the last live figure");
        assertEquals(9.8, (double) row.get("premium"), 1e-9);
        assertEquals(70, row.get("score"));
        assertEquals(4, ((Map<String, Object>) v.get("check")).get("checks"));

        // One broker request per stock and candle, not one per check (RELIANCE: 09:15, 10:15 and 11:15 candles).
        verify(broker, times(3)).candles(any(), argThat(r -> r.symbol().equals("RELIANCE")));
        // Daily candles are judged separately and found nothing stored for 2000.
        assertEquals(List.of(), service.view(DAY, Timeframe.DAILY, clock).get("rows"));
        // A day nobody checked is said to be one.
        assertTrue(String.valueOf(service.view(DAY.minusDays(1), Timeframe.HOUR, clock).get("message")).contains("No list for 2000-01-04"));
        assertTrue(String.valueOf(service.view(LocalDate.of(2000, 1, 2), Timeframe.HOUR, clock).get("message")).contains("not a trading day"));
    }

    LocalDateTime clock;

    private void at(LocalDateTime t) {
        clock = t;
        service.check(t);
    }

    /** A closed market: no date of a day without a market, and the last trading day on screen. */
    @Test
    void aClosedDayShowsTheLastTradingDay() {
        jdbc.update("INSERT INTO fno_stoch_sell_runs(signal_date,timeframe,first_check_at,last_check_at,universe_count,evaluated_count,volume_price,stoch_judged) VALUES "
            + "('2000-01-06','60','2000-01-06 09:16','2000-01-06 15:59',210,205,9,9), ('2000-01-07','60','2000-01-07 09:16','2000-01-07 15:59',210,205,7,7), "
            + "('2000-01-08','60','2000-01-08 09:16','2000-01-08 15:59',210,0,0,0)");
        // Sunday 9 Jan. The 8th is a Saturday: never offered, although a row for it exists.
        Map<String, Object> v = service.view(null, Timeframe.HOUR, LocalDateTime.of(2000, 1, 9, 12, 0));
        assertEquals("2000-01-07", v.get("date"));
        assertEquals(List.of("2000-01-07", "2000-01-06"), v.get("dates"));
        assertEquals(false, v.get("live"));
        assertNull(v.get("behind"));
        // Monday before the market opens: still Friday. From 09:15: Monday.
        v = service.view(null, Timeframe.HOUR, LocalDateTime.of(2000, 1, 10, 9, 0));
        assertEquals("2000-01-07", v.get("date"));
        assertFalse(((List<?>) v.get("dates")).contains("2000-01-10"));
        v = service.view(null, Timeframe.HOUR, LocalDateTime.of(2000, 1, 10, 9, 15));
        assertEquals("2000-01-10", v.get("date"));
        assertEquals(List.of("2000-01-10", "2000-01-07", "2000-01-06"), v.get("dates"));
        // Tuesday evening, Monday and Tuesday never checked: Friday's list, and it says what is missing.
        v = service.view(null, Timeframe.HOUR, LocalDateTime.of(2000, 1, 12, 8, 0));
        assertEquals("2000-01-07", v.get("date"));
        assertTrue(String.valueOf(v.get("behind")).startsWith("No list for 2000-01-11"), String.valueOf(v.get("behind")));
    }

    /** A day the application was off, worked out from its candles: F&O stocks only, and marked as such. */
    @Test
    @SuppressWarnings("unchecked")
    void aMissedDayIsWorkedOutFromItsCandles() throws Exception {
        LocalDateTime cross = DAY.atTime(10, 15), end = DAY.atTime(15, 15);
        List<Bar> path = null;
        for (int seed = 0; path == null && seed < 20000; seed++) {
            Random rnd = new Random(seed);
            double[] p = new double[200];
            double v = 500;
            for (int i = 0; i < p.length; i++) p[i] = v *= 1 + rnd.nextGaussian() * 0.004;
            List<Bar> b = FnoStochSellRulesTest.hours(end, 200, i -> p[i]);
            Bar at = b.stream().filter(x -> x.start().equals(cross)).findFirst().orElseThrow();
            Reading r = FnoStochSellRules.read(engine, b, Timeframe.HOUR, cross.plusMinutes(62), cross, true, FnoStochSellRulesTest.WEEKDAYS).reading();
            LocalDateTime first = DAY.atTime(9, 15);
            Reading before = FnoStochSellRules.read(engine, b, Timeframe.HOUR, first.plusMinutes(62), first, true, FnoStochSellRulesTest.WEEKDAYS).reading();
            if (r != null && r.qualifies() && before != null && !before.qualifies() && at.close() > 0) path = b;
        }
        assertNotNull(path);
        double priceAtCross = path.stream().filter(x -> x.start().equals(cross)).findFirst().orElseThrow().close();
        // RELIANCE is an F&O stock; CANTABIL has the same candles and no contract; INFY is in F&O and rises.
        for (String sym : List.of("RELIANCE", "CANTABIL", "INFY")) {
            for (Bar b : path) if (b.start().toLocalDate().equals(DAY) || sym.equals("RELIANCE") || sym.equals("CANTABIL")) candle(sym, "INTRADAY", b.start(), b.close(), 400_000);
            int n = 0;
            for (LocalDate d = DAY.minusDays(1); n < 25; d = d.minusDays(1)) if (FnoStochSellRulesTest.WEEKDAYS.test(d)) {
                candle(sym, "DAILY", d.atTime(9, 15), sym.equals("INFY") ? 1 : priceAtCross * 1.01, 500_000);
                n++;
            }
            candle(sym, "DAILY", DAY.atTime(9, 15), path.get(path.size() - 1).close(), 2_800_000);
            if (!sym.equals("CANTABIL")) for (String k : List.of("FUTSTK", "OPTSTK"))
                for (int strike : new int[]{100, 200}) jdbc.update("INSERT INTO dhan_instruments(security_id,exchange_segment,instrument,underlying_symbol,trading_symbol,expiry_date,option_type,strike_price,lot_size,updated_at) "
                    + "VALUES (?,'NSE_FNO',?,?,?,'2000-01-27',?,?,500,'2000-01-05 00:00:00')", sym + k + strike, k, sym, sym + k + strike, k.equals("OPTSTK") ? "PE" : null, k.equals("OPTSTK") ? strike : null);
        }
        ReflectionTestUtils.setField(service, "volumeSell", realScanner);
        Object was = ReflectionTestUtils.getField(realScanner, "calendar");
        when(calendar.tradingDays(any(), any())).thenReturn(List.of(DAY, DAY, DAY, DAY, DAY, DAY));
        ReflectionTestUtils.setField(realScanner, "calendar", calendar);
        try {
            LocalDateTime later = DAY.plusDays(1).atTime(8, 0);
            assertNull(service.rebuild(DAY, Timeframe.HOUR, later));
            Map<String, Object> v = service.view(null, Timeframe.HOUR, later);
            assertEquals(DAY.toString(), v.get("date"));
            List<Map<String, Object>> rows = (List<Map<String, Object>>) v.get("rows");
            assertEquals(List.of("RELIANCE"), rows.stream().map(r -> r.get("symbol")).toList(), "F&O stocks only");
            Map<String, Object> r = rows.get(0), c = (Map<String, Object>) v.get("check");
            assertEquals("REBUILT", r.get("candle_source"));
            assertEquals("2000-01-05 11:16:00", r.get("signal_at"));
            assertEquals(800_000.0, r.get("volume"), "the two hours traded by then, not the whole day");
            assertEquals(200.0, r.get("strike"));
            assertNull(r.get("premium"));
            assertNull(r.get("score"));
            assertEquals(true, c.get("rebuilt"));
            assertEquals(2, c.get("universe"));
            // Two weeks earlier not enough daily candles are stored: refused with the reason, nothing stored.
            assertTrue(service.rebuild(DAY.minusDays(14), Timeframe.HOUR, later).contains("0 of 2"));
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM fno_stoch_sell_runs", Integer.class));

            // Stored history without the 15:15 candle, which is how it usually is: refused while the
            // broker cannot be asked, and the same list once it answers.
            jdbc.update("DELETE FROM fno_stoch_sell_runs");
            jdbc.update("DELETE FROM fno_stoch_sell_signals");
            jdbc.update("DELETE FROM broker_market_candles WHERE candle_mode='INTRADAY' AND candle_time LIKE '%15:15:00'");
            when(calendar.automationStart()).thenReturn(java.time.LocalTime.of(8, 0));
            when(calendar.automationEnd()).thenReturn(java.time.LocalTime.of(16, 0));
            when(calendar.isAutomationWindowOpen()).thenReturn(false);
            clearInvocations(broker);
            service.rebuildMissing(later);
            v = service.view(null, Timeframe.HOUR, later);
            assertEquals("2000-01-04", v.get("date"), "the newest day there is a list for");
            assertTrue(String.valueOf(v.get("behind")).contains("2 of the 2 F&O stocks with enough volume"), String.valueOf(v.get("behind")));
            verify(broker, never()).candles(any(), any());
            when(calendar.isAutomationWindowOpen()).thenReturn(true);
            List<Bar> official = path;
            when(broker.candles(any(), any())).thenAnswer(i -> official.stream().map(b -> new BrokerModels.Candle(b.start().toString(),
                b.close(), b.close(), b.close(), b.close(), 400_000)).toList());
            service.onDailyCandlesChanged(null);
            service.rebuildMissing(later);
            rows = (List<Map<String, Object>>) service.view(null, Timeframe.HOUR, later).get("rows");
            assertEquals(List.of("RELIANCE"), rows.stream().map(x -> x.get("symbol")).toList());
            assertEquals("2000-01-05 11:16:00", rows.get(0).get("signal_at"));
            verify(broker, times(2)).candles(any(), any());
            // A day kept under the earlier rule is worked out again; the signal recorded then stays as it was.
            jdbc.update("UPDATE fno_stoch_sell_runs SET rule=1, rebuilt=FALSE");
            jdbc.update("UPDATE fno_stoch_sell_signals SET premium=12.5, candle_source='fake'");
            assertEquals(true, ((Map<String, Object>) service.view(DAY, Timeframe.HOUR, later).get("check")).get("old_rule"));
            service.rebuildMissing(later);
            v = service.view(DAY, Timeframe.HOUR, later);
            assertEquals(false, ((Map<String, Object>) v.get("check")).get("old_rule"));
            assertEquals(12.5, ((List<Map<String, Object>>) v.get("rows")).get(0).get("premium"));
            // The stored signal gets an outcome and counts in the stats.
            Map<String, Object> stats = layer.stats("60");
            assertEquals(1, ((List<Map<String, Object>>) stats.get("groups")).get(0).get("signals"));
            // The controller's own call, with Strict mode: a signal without a score is hidden and counted.
            Map<String, Object> strict = wired.view(DAY, "60", true, Set.of(), 60);
            assertEquals(0, ((List<?>) strict.get("rows")).size());
            assertEquals(1, strict.get("hidden_by_strict"));
        } finally {
            ReflectionTestUtils.setField(realScanner, "calendar", was);
        }
    }

    private void candle(String sym, String mode, LocalDateTime at, double close, double volume) {
        boolean daily = mode.equals("DAILY");
        jdbc.update("INSERT INTO broker_market_candles(broker_name,broker_security_id,symbol,candle_mode,interval_minutes,interval_key,trade_date,candle_time,open,high,low,close,volume,updated_at) "
            + "VALUES ('it',?,?,?,?,?,?,?,?,?,?,?,?,'2000-01-05 00:00:00')", sym, sym, mode, daily ? null : 60, daily ? 1440 : 60, at.toLocalDate().toString(),
            daily ? at.toLocalDate().toString() : at.toString().replace('T', ' ') + ":00", close, close, close, close, volume);
    }
}
