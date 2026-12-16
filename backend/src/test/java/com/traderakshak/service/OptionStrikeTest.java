package com.traderakshak.service;

import com.traderakshak.broker.BrokerAccounts;
import com.traderakshak.broker.BrokerModels;
import com.traderakshak.broker.BrokerModels.BrokerException;
import com.traderakshak.broker.BrokerModels.ContractBar;
import com.traderakshak.broker.BrokerModels.OptionLeg;
import com.traderakshak.broker.BrokerRegistry;
import com.traderakshak.broker.HistoricalDataProvider;
import com.traderakshak.broker.MarketDataProvider;
import com.traderakshak.service.OptionStrikeRules.BuildUp;
import com.traderakshak.service.OptionStrikeRules.Contract;
import com.traderakshak.service.OptionStrikeRules.Day;
import com.traderakshak.service.OptionStrikeRules.Market;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Option Strike Price, checked against NSE's own daily F&amp;O reports for Pidilite, 25 Nov to 14 Dec 2026:
 * the fake broker sends what a broker sends (traded days only, no change, no previous price), and what
 * the module works out from it has to be what NSE published.
 */
class OptionStrikeTest {

    record Nse(LocalDate date, String type, double strike, double open, double high, double low, double close, double prevClose,
               double oi, double oiChange, double shares, double underlying, double premium) {
        Contract contract() { return new Contract(type, strike); }
    }

    static final LocalDate FEB = LocalDate.of(2027, 2, 23), DEC = LocalDate.of(2026, 12, 29);

    static List<Nse> published(LocalDate expiry) throws Exception {
        List<Nse> out = new ArrayList<>();
        List<String> lines = Files.readAllLines(Path.of("src/test/resources/nse/pidilitind-options-expiry-" + expiry + ".csv"));
        for (String l : lines.subList(1, lines.size())) {
            String[] c = l.split(",");
            double[] v = new double[c.length];
            for (int i = 2; i < c.length; i++) v[i] = Double.parseDouble(c[i]);
            double shares = v[10] * v[11];
            out.add(new Nse(LocalDate.parse(c[0]), c[1], v[2], v[3], v[4], v[5], v[6], v[7], v[8], v[9], shares, v[12], v[13] - v[2] * shares));
        }
        return out;
    }

    static Map<Contract, List<Nse>> byContract(List<Nse> rows) {
        Map<Contract, List<Nse>> m = new LinkedHashMap<>();
        rows.forEach(r -> m.computeIfAbsent(r.contract(), k -> new ArrayList<>()).add(r));
        return m;
    }

    static List<ContractBar> asBroker(List<Nse> rows) {
        return rows.stream().filter(r -> r.shares() > 0)
            .map(r -> new ContractBar(r.date(), r.open(), r.high(), r.low(), r.close(), r.shares(), r.oi())).toList();
    }

    // ── The figures ──────────────────────────────────────────────────────────

    @Test
    void everyFigureIsTheOneNsePublished() throws Exception {
        for (LocalDate expiry : List.of(FEB, DEC)) {
            List<Nse> all = published(expiry);
            TreeSet<LocalDate> sessions = new TreeSet<>(all.stream().map(Nse::date).toList());
            Map<LocalDate, Market> market = new TreeMap<>();
            for (Nse r : all) if (r.type().equals("FUT")) market.put(r.date(), new Market(r.underlying(), r.shares() > 0 ? r.close() : null, r.date().atTime(15, 30)));
            int compared = 0, untraded = 0, iv = 0;
            double published = 0, estimated = 0;
            for (Map.Entry<Contract, List<Nse>> e : byContract(all).entrySet()) {
                if (e.getKey().type().equals("FUT")) continue;
                Map<LocalDate, Nse> nse = new HashMap<>();
                e.getValue().forEach(r -> nse.put(r.date(), r));
                // December was listed in September: its story before 25 Nov is not in these files, so its first row is not judged.
                boolean whole = expiry.equals(FEB);
                List<Day> days = OptionStrikeRules.days(e.getKey(), asBroker(e.getValue()), sessions, market, expiry, 0.0525, null);
                for (Day d : whole ? days : days.subList(Math.min(1, days.size()), days.size())) {
                    Nse n = nse.get(d.date());
                    String at = e.getKey() + " " + d.date();
                    assertEquals(n.oi(), d.oi(), at);
                    assertEquals(n.oiChange(), d.oiChange(), at);
                    assertEquals(n.oi() - n.oiChange(), d.prevOi(), at);
                    assertEquals(n.shares(), d.volume(), at);
                    if (d.buildUp() != BuildUp.FIRST_TRADE) assertEquals(n.prevClose(), d.prevPrice(), at);
                    if (n.shares() == 0) {
                        assertNull(d.price(), at);
                        assertEquals(BuildUp.NO_TRADE, d.buildUp(), at);
                        assertNull(d.greeks(), at);
                        untraded++;
                    } else {
                        assertEquals(n.close(), d.price(), at);
                        if (d.buildUp() != BuildUp.FIRST_TRADE) assertEquals(
                            n.close() == n.prevClose() || n.oiChange() == 0 ? BuildUp.NO_CHANGE
                                : n.oiChange() > 0 ? n.close() > n.prevClose() ? BuildUp.LONG_BUILDUP : BuildUp.SHORT_BUILDUP
                                : n.close() > n.prevClose() ? BuildUp.SHORT_COVERING : BuildUp.LONG_UNWINDING, d.buildUp(), at);
                        published += n.premium();
                        estimated += d.turnover();
                        if (d.greeks() != null) {
                            iv++;
                            assertTrue(d.greeks().iv() > 3 && d.greeks().iv() < 150, at + " IV " + d.greeks().iv());
                            assertTrue(e.getKey().call() == d.greeks().delta() > 0 && Math.abs(d.greeks().delta()) <= 1.01, at);
                        }
                    }
                    compared++;
                }
            }
            System.out.println("NSE " + expiry + ": " + compared + " contract days equal, " + untraded + " without a trade, " + iv
                + " with IV, premium turnover estimate " + Math.round(estimated / published * 1000) / 10.0 + "% of the published one");
            assertTrue(compared > (expiry.equals(FEB) ? 20 : 500));
            assertEquals(1, estimated / published, 0.05, "the estimate stays near what was really traded");
        }
    }

    @Test
    void theFourBuildUpsAndWhatIsNone() {
        assertEquals(BuildUp.LONG_BUILDUP, OptionStrikeRules.classify(10.0, 12.0, 100.0, 150.0));
        assertEquals(BuildUp.SHORT_BUILDUP, OptionStrikeRules.classify(12.0, 10.0, 100.0, 150.0));
        assertEquals(BuildUp.SHORT_COVERING, OptionStrikeRules.classify(10.0, 12.0, 150.0, 100.0));
        assertEquals(BuildUp.LONG_UNWINDING, OptionStrikeRules.classify(12.0, 10.0, 150.0, 100.0));
        assertEquals(BuildUp.NO_CHANGE, OptionStrikeRules.classify(10.0, 10.0, 100.0, 150.0));
        assertEquals(BuildUp.NO_CHANGE, OptionStrikeRules.classify(10.0, 12.0, 100.0, 100.0));
        assertEquals(BuildUp.UNKNOWN, OptionStrikeRules.classify(null, 12.0, 100.0, 150.0));
        assertEquals(BuildUp.UNKNOWN, OptionStrikeRules.classify(10.0, 12.0, 100.0, null));
    }

    @Test
    void aBrokerWithoutOpenInterestShowsNoneRatherThanZero() {
        LocalDate d = LocalDate.of(2026, 12, 1);
        List<Day> days = OptionStrikeRules.days(new Contract("CE", 100), List.of(new ContractBar(d, 5, 5, 5, 5, 100, 0.0), new ContractBar(d.plusDays(1), 6, 6, 6, 6, 100, null)),
            List.of(d, d.plusDays(1), d.plusDays(2)), Map.of(), FEB, 0.05, null);
        assertEquals(3, days.size());
        days.forEach(x -> { assertNull(x.oi()); assertNull(x.oiChange()); assertNull(x.greeks(), "no share price, no IV"); });
        assertEquals(BuildUp.UNKNOWN, days.get(1).buildUp());
    }

    /** The standard textbook case: share 100, strike 100, one year, 5%, volatility 20%. */
    @Test
    void ivAndGreeksMatchTheKnownValues() {
        double f = 100 * Math.exp(0.05);
        assertEquals(10.450584, OptionMath.price(true, f, 100, 1, Math.exp(-0.05), 0.2), 1e-6);
        assertEquals(5.573526, OptionMath.price(false, f, 100, 1, Math.exp(-0.05), 0.2), 1e-6);
        var c = OptionMath.of(true, 10.450584, 100, f, 100, 1, 0.05);
        var p = OptionMath.of(false, 5.573526, 100, f, 100, 1, 0.05);
        assertEquals(20, c.iv(), 1e-4);
        assertEquals(20, p.iv(), 1e-4);
        assertEquals(0.636831, c.delta(), 1e-5);
        assertEquals(-0.363169, p.delta(), 1e-5);
        assertEquals(0.018762, c.gamma(), 1e-5);
        assertEquals(0.375240, c.vega(), 1e-5);
        assertEquals(-6.414028 / 365, c.theta(), 1e-5);
        assertEquals(-1.657880 / 365, p.theta(), 1e-5);
        assertNull(OptionMath.of(true, 4, 110, 110, 100, 0.2, 0.05), "below what it is worth at once");
        assertNull(OptionMath.of(true, 10, 100, 100, 100, 0, 0.05), "no time left");
    }

    // ── A search, from the broker's answers to the screen ────────────────────

    FnoVolumeSellService fno = mock(FnoVolumeSellService.class);
    JournalMarketService instruments = mock(JournalMarketService.class);
    BrokerAccounts accounts = mock(BrokerAccounts.class);
    MarketCalendarService calendar = mock(MarketCalendarService.class);
    AppConfigService settings = mock(AppConfigService.class);
    MarketDataProvider chains = mock(MarketDataProvider.class);
    HistoricalDataProvider history = mock(HistoricalDataProvider.class);
    OptionStrikeService service;
    LocalDateTime clock;
    /** What the broker's daily data reaches up to. */
    LocalDate upTo;

    @BeforeEach
    void broker() throws Exception {
        List<Nse> all = published(FEB);
        BrokerRegistry registry = mock(BrokerRegistry.class);
        when(accounts.registry()).thenReturn(registry);
        when(accounts.active(anyLong(), any())).thenReturn(new BrokerModels.BrokerAccount(1L, "fake", "c", "t"));
        when(registry.call(anyLong(), any(), any(), anyString(), any())).thenAnswer(i -> {
            BrokerRegistry.BrokerCall<Object, Object> c = i.getArgument(4);
            return c.apply(i.getArgument(2).equals(MarketDataProvider.class) ? chains : history);
        });
        for (var p : List.of(chains, history)) { when(p.key()).thenReturn("fake"); when(p.displayName()).thenReturn("Fake"); }
        when(fno.fnoUniverse(any())).thenReturn(List.of("PIDILITIND", "TCS"));
        when(instruments.fnoMeta(any())).thenReturn(Map.of("lotSize", 500, "lotSizeByExpiry", Map.of()));
        when(settings.getDouble(anyString(), anyDouble())).thenAnswer(i -> i.getArgument(1));
        when(calendar.isTradingDay(any())).thenAnswer(i -> i.<LocalDate>getArgument(0).getDayOfWeek().getValue() < 6);
        when(chains.optionExpiries(any(), any())).thenReturn(List.of(DEC, FEB));
        when(chains.optionChain(any(), any(), any())).thenAnswer(i -> {
            Map<Contract, Nse> today = new LinkedHashMap<>();
            for (Nse r : all) if (!r.type().equals("FUT") && !r.date().isAfter(clock.toLocalDate())) today.put(r.contract(), r);
            double spot = today.values().iterator().next().underlying();
            return new BrokerModels.OptionChain("1", FEB.toString(), spot, today.values().stream().map(r -> new OptionLeg(r.strike(), r.type(), "id" + r.type() + r.strike(),
                r.close(), r.oi(), r.shares(), r.oi() - r.oiChange(), null, null, null, null, null)).toList(), "x", "now");
        });
        when(history.contractDailyHistory(any(), any(), any(), any(), any())).thenAnswer(i -> {
            BrokerModels.ContractRef ref = i.getArgument(1);
            if (!ref.instrumentType().equals("FUT")) assertEquals("id" + ref.instrumentType() + ref.strike(), i.getArgument(2), "the id the chain gave");
            return asBroker(all.stream().filter(r -> r.type().equals(ref.instrumentType()) && (ref.strike() == null || ref.strike() == r.strike()) && !r.date().isAfter(upTo)).toList());
        });
        when(history.candles(any(), any())).thenAnswer(i -> all.stream().filter(r -> r.type().equals("FUT") && !r.date().isAfter(upTo))
            .map(r -> new BrokerModels.Candle(r.date() + "T00:00:00", 0, 0, 0, r.underlying(), 1)).toList());
        service = new OptionStrikeService(fno, instruments, accounts, calendar, settings) {
            @Override LocalDateTime now() { return clock; }
        };
        at("2026-12-11T18:00", "2026-12-10");
    }

    void at(String now, String published) { clock = LocalDateTime.parse(now); upTo = LocalDate.parse(published); }

    Map<String, Object> find(String from, String to, String type, Double strike) throws Exception {
        LocalDate f = LocalDate.parse(from), t = LocalDate.parse(to);
        Map<String, Object> r = service.search("pidilitind", FEB, f, t, type, strike, true);
        for (int i = 0; "RUNNING".equals(r.get("status")); i++) {
            assertTrue(i < 500, "the search ends");
            Thread.sleep(10);
            r = service.search("PIDILITIND", FEB, f, t, type, strike, false);
        }
        return r;
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> rows(Map<String, Object> r, String key) { return (List<Map<String, Object>>) r.get(key); }

    @Test
    void pidiliteFebruaryInDecember() throws Exception {
        Map<String, Object> r = find("2026-12-01", "2026-12-31", "BOTH", null);
        assertEquals("DONE", r.get("status"), String.valueOf(r.get("message")));
        assertEquals("2026-12-11", r.get("live_date"));
        assertEquals(9, rows(r, "sessions").size(), "1 to 11 December");
        assertNull(r.get("not_published"));
        // Three strikes have traded; the rest are named, not shown with made-up figures.
        assertEquals(Set.of("1440 PE", "1480 PE", "1840 CE"), new HashSet<>(rows(r, "contracts").stream().map(c -> {
            String n = String.valueOf(c.get("contract"));
            return n.substring(n.indexOf("2027 ") + 5);
        }).toList()));
        assertEquals(23, ((List<?>) r.get("never_traded")).size());
        Map<String, Object> live = rows(r, "rows").stream().filter(x -> x.get("date").equals("2026-12-11") && x.get("strike").equals(1840.0)).findFirst().orElseThrow();
        assertEquals("PIDILITIND 23-FEB-2027 1840 CE", live.get("contract"));
        assertEquals(true, live.get("live"));
        assertEquals(500.0, live.get("prev_oi"));
        assertEquals(1000.0, live.get("oi"));
        assertEquals(100.0, live.get("oi_change_pct"));
        assertEquals(15.0, live.get("prev_price"));
        assertEquals(20.0, live.get("price"));
        assertEquals("LONG_BUILDUP", live.get("buildup"));
        assertEquals(74L, live.get("days_to_expiry"));
        assertNotNull(live.get("iv"));
        Map<String, Object> p1440 = rows(r, "contracts").stream().filter(x -> x.get("strike").equals(1440.0)).findFirst().orElseThrow();
        assertEquals(1500.0, p1440.get("start_oi"), "what was open before 1 December");
        assertEquals(2500.0, p1440.get("end_oi"));
        assertEquals("LONG_BUILDUP", p1440.get("buildup"));

        // The first position ever in a strike: 1840 CE, opened on 10 December.
        Map<String, Object> first = rows(r, "first_trades").stream().filter(x -> x.get("strike").equals(1840.0)).findFirst().orElseThrow();
        Map<String, Object> want = new LinkedHashMap<>();
        want.put("symbol", "PIDILITIND"); want.put("type", "CE"); want.put("expiry", "2027-02-23"); want.put("date", "2026-12-10");
        want.put("open", 15.0); want.put("price", 15.0); want.put("oi", 500.0); want.put("lots", 1.0); want.put("volume", 500.0);
        want.put("underlying", 1599.87); want.put("days_to_expiry", 75L); want.put("oi_now", 1000.0); want.put("price_now", 20.0); want.put("since_pct", 33.33);
        want.forEach((k, v) -> assertEquals(v, first.get(k), k));
        assertEquals(2, rows(r, "first_trades").size(), "1480 PE on 3 December too; 1440 PE first traded in November");

        // Other dates and a filter: a view of what was read, without another request.
        clearInvocations(chains, history);
        r = find("2026-11-25", "2026-11-30", "PE", null);
        assertEquals(List.of("2026-11-26", "2026-11-27", "2026-11-30"), rows(r, "rows").stream().map(x -> x.get("date")).toList());
        assertEquals("FIRST_TRADE", rows(r, "rows").get(0).get("buildup"));
        r = find("2026-11-01", "2026-11-20", "BOTH", null);
        assertEquals("These contracts first traded on 26-11-2026, after the dates you chose.", r.get("message"));
        verifyNoInteractions(history);
        verify(chains, never()).optionChain(any(), any(), any());
    }

    @Test
    void onlyTheContractsAskedForAreRead() throws Exception {
        find("2026-12-01", "2026-12-11", "CE", 1840.0);
        verify(history, times(1)).contractDailyHistory(any(), argThat(c -> !c.instrumentType().equals("FUT")), any(), any(), any());
        find("2026-12-01", "2026-12-11", "CE", null);
        verify(history, times(13)).contractDailyHistory(any(), argThat(c -> !c.instrumentType().equals("FUT")), any(), any(), any());
    }

    @Test
    void aBrokerThatStopsAnsweringIsContinuedNotRepeated() throws Exception {
        int[] asked = {0};
        boolean[] down = {true};
        List<Nse> all = published(FEB);
        doAnswer(i -> {
            BrokerModels.ContractRef ref = i.getArgument(1);
            if (ref.instrumentType().equals("FUT")) return List.of();
            if (++asked[0] > 10 && down[0]) throw new BrokerException("X", "Too many requests");
            return asBroker(all.stream().filter(r -> r.type().equals(ref.instrumentType()) && ref.strike() == r.strike() && !r.date().isAfter(upTo)).toList());
        }).when(history).contractDailyHistory(any(), any(), any(), any(), any());
        Map<String, Object> r = find("2026-12-01", "2026-12-11", "BOTH", null);
        assertEquals("PARTLY", r.get("status"));
        assertEquals(13, asked[0], "it stops after three failures in a row");
        assertEquals(16, ((List<?>) r.get("missing")).size());
        assertTrue(String.valueOf(r.get("message")).contains("Too many requests"));
        assertEquals(3, rows(r, "contracts").size(), "the ones with open interest were asked for first");
        // Asking how it went sends nothing; searching again reads only what is missing.
        service.search("PIDILITIND", FEB, LocalDate.parse("2026-12-01"), LocalDate.parse("2026-12-11"), null, null, false);
        assertEquals(13, asked[0]);
        down[0] = false;
        r = find("2026-12-01", "2026-12-11", "BOTH", null);
        assertEquals("DONE", r.get("status"));
        assertEquals(13 + 16, asked[0]);
    }

    @Test
    void theRunningDayIsNotComparedWithAnOlderOne() throws Exception {
        // Friday evening, and the broker's daily data still ends on Wednesday.
        at("2026-12-11T18:00", "2026-12-09");
        Map<String, Object> r = find("2026-12-01", "2026-12-11", "CE", null);
        assertEquals("2026-12-10", r.get("not_published"));
        Map<String, Object> live = rows(r, "rows").get(rows(r, "rows").size() - 1);
        assertEquals("2026-12-11", live.get("date"));
        assertEquals(500.0, live.get("prev_oi"), "from the chain");
        assertNull(live.get("prev_price"));
        assertEquals("UNKNOWN", live.get("buildup"), "500 shares were already open, so its first trade was on the day that is missing");
        assertEquals(List.of(), rows(r, "first_trades"));
        // Before the market opens the chain still shows the day before: no row for today.
        at("2026-12-14T08:30", "2026-12-11");
        r = find("2026-12-01", "2026-12-14", "CE", null);
        assertNull(r.get("live_date"));
        assertEquals("2026-12-11", rows(r, "rows").get(rows(r, "rows").size() - 1).get("date"));
    }

    @Test
    void whatCannotBeSearchedIsSaid() throws Exception {
        assertTrue(assertThrows(OptionStrikeService.Refused.class, () -> find("2026-12-11", "2026-12-01", null, null)).getMessage().contains("before"));
        assertTrue(assertThrows(OptionStrikeService.Refused.class, () -> service.expiries("CANTABIL")).getMessage().contains("not in NSE's futures and options list"));
        assertThrows(OptionStrikeService.Refused.class, () -> service.search("TCS", FEB, FEB, FEB, null, null, false), "a progress question never starts a search");
        assertEquals("FAILED", find("2026-12-01", "2026-12-11", "CE", 1.0).get("status"));
        at("2027-03-01T10:00", "2026-12-14");
        assertTrue(String.valueOf(find("2026-12-01", "2026-12-11", null, null).get("message")).contains("have expired"));
        at("2026-12-11T18:00", "2026-12-10");
        assertEquals(List.of("2026-12-29", "2027-02-23"), service.expiries("PIDILITIND").get("expiries"));
        when(accounts.active(anyLong(), any())).thenReturn(null);
        when(instruments.fnoMeta("TCS")).thenReturn(Map.of("optionExpiries", List.of("2026-11-24", "2026-12-29")));
        Map<String, Object> e = service.expiries("TCS");
        assertEquals(List.of("2026-12-29"), e.get("expiries"), "from the instrument list, the past one left out");
        assertTrue(String.valueOf(e.get("message")).contains("did not answer"));
    }

    @Test
    void theDownloadsHoldTheRowsOnTheScreen() throws Exception {
        LocalDate from = LocalDate.parse("2026-12-01"), to = LocalDate.parse("2026-12-11");
        assertThrows(OptionStrikeService.Refused.class, () -> service.export("PIDILITIND", List.of(FEB), from, to, null, null, null, null, null, null, null));
        int all = rows(find("2026-12-01", "2026-12-11", "BOTH", null), "rows").size();
        ByteArrayOutputStream csv = new ByteArrayOutputStream(), xlsx = new ByteArrayOutputStream();
        service.export("PIDILITIND", List.of(FEB), from, to, "BOTH", null, null, null, null, null, null).csv(csv);
        String[] lines = csv.toString(StandardCharsets.UTF_8).split("\r\n");
        assertEquals(all + 1, lines.length);
        assertTrue(lines[0].startsWith("﻿\"Activity Date\",\"Underlying\",\"Underlying Close (₹)\""));
        assertEquals("01-12-2026,\"PIDILITIND\",1600.1,23-02-2027,84,\"PE\",1440,\"PIDILITIND 23-FEB-2027 1440 PE\",1500,1500,0,0,18,,,0,500,0,,,,,,\"No trade\",\"\"", lines[1]);
        service.export("PIDILITIND", List.of(FEB), from, to, "CE", null, 500.0, null, null, null, "LONG_BUILDUP").excel(xlsx);
        try (XSSFWorkbook b = new XSSFWorkbook(new ByteArrayInputStream(xlsx.toByteArray()))) {
            Sheet s = b.getSheetAt(0);
            assertEquals(1, s.getLastRowNum(), "one contract day passes every filter");
            assertEquals(LocalDate.parse("2026-12-11"), s.getRow(1).getCell(0).getLocalDateTimeCellValue().toLocalDate());
            assertEquals("dd-mm-yyyy", s.getRow(1).getCell(0).getCellStyle().getDataFormatString());
            assertEquals(1840, s.getRow(1).getCell(6).getNumericCellValue());
        }
        assertThrows(OptionStrikeService.Refused.class, () -> service.export("PIDILITIND", List.of(FEB), from, to, null, null, 1e9, null, null, null, null));
    }
}
