package com.traderakshak.service;

import com.traderakshak.broker.*;
import com.traderakshak.broker.BrokerModels.*;
import com.traderakshak.service.OptionStrikeService.Refused;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

import static com.traderakshak.service.OptionStrikeTest.FEB;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** The search over all F&O stocks, on NSE's figures for Pidilite February 2027 under two stock names. */
class OptionFirstTradeTest {

    List<OptionStrikeTest.Nse> all;
    LocalDateTime clock = LocalDateTime.parse("2026-12-11T18:00");
    LocalDate upTo = LocalDate.parse("2026-12-10");
    MarketDataProvider quotes = mock(MarketDataProvider.class);
    HistoricalDataProvider history = mock(HistoricalDataProvider.class);
    OptionFirstTradeService service;
    List<String> read = Collections.synchronizedList(new ArrayList<>());
    volatile boolean down;

    @BeforeEach
    void broker() throws Exception {
        all = OptionStrikeTest.published(FEB);
        BrokerRegistry registry = mock(BrokerRegistry.class);
        BrokerAccounts accounts = mock(BrokerAccounts.class);
        FnoVolumeSellService fno = mock(FnoVolumeSellService.class);
        MarketCalendarService calendar = mock(MarketCalendarService.class);
        AppConfigService settings = mock(AppConfigService.class);
        when(accounts.registry()).thenReturn(registry);
        when(accounts.active(anyLong(), any())).thenReturn(new BrokerAccount(1L, "fake", "c", "t"));
        when(registry.call(anyLong(), any(), any(), anyString(), any())).thenAnswer(i -> {
            BrokerRegistry.BrokerCall<Object, Object> c = i.getArgument(4);
            return c.apply(i.getArgument(2).equals(MarketDataProvider.class) ? quotes : history);
        });
        for (var p : List.of(quotes, history)) { when(p.key()).thenReturn("fake"); when(p.displayName()).thenReturn("Fake"); }
        when(fno.fnoUniverse(any())).thenReturn(List.of("PIDILITIND", "TCS"));
        when(settings.getDouble(anyString(), anyDouble())).thenAnswer(i -> i.getArgument(1));
        when(calendar.isTradingDay(any())).thenAnswer(i -> i.<LocalDate>getArgument(0).getDayOfWeek().getValue() < 6);
        when(quotes.optionExpiries(any(), any())).thenReturn(List.of(FEB));
        when(quotes.listedOptions(any(), any(), any())).thenAnswer(i -> {
            List<ListedOption> out = new ArrayList<>();
            for (String s : List.of("PIDILITIND", "TCS")) for (var r : all) if (r.date().equals(clock.toLocalDate()) && !r.type().equals("FUT"))
                out.add(new ListedOption(s, r.type(), r.strike(), s + r.type() + r.strike(), 500, r.close() > 0 ? r.close() : null, r.oi() > 0 ? r.oi() : null, r.shares() > 0 ? r.shares() : null));
            return out;
        });
        when(quotes.detailedQuotes(any(), any(), any())).thenReturn(new DetailedQuotes(Map.of("PIDILITIND", new DetailedQuote(1637.97, null, null, null, null, null, null, null, null)), Map.of()));
        when(history.contractDailyHistory(any(), any(), any(), any(), any())).thenAnswer(i -> {
            ContractRef ref = i.getArgument(1);
            if (!ref.instrumentType().equals("FUT")) {
                if (down) throw new BrokerException("X", "Too many requests");
                read.add(i.getArgument(2));
            }
            return OptionStrikeTest.asBroker(all.stream().filter(r -> r.type().equals(ref.instrumentType()) && (ref.strike() == null || ref.strike() == r.strike()) && !r.date().isAfter(upTo)).toList());
        });
        when(history.candles(any(), any())).thenAnswer(i -> all.stream().filter(r -> r.type().equals("FUT") && !r.date().isAfter(upTo)).map(r -> new Candle(r.date() + "T00:00:00", 0, 0, 0, r.underlying(), 1)).toList());
        service = new OptionFirstTradeService(new OptionStrikeService(fno, mock(JournalMarketService.class), accounts, calendar, settings) {
            @Override LocalDateTime now() { return clock; }
        });
    }

    Map<String, Object> find(String from, String to, String type) throws Exception {
        LocalDate f = LocalDate.parse(from), t = LocalDate.parse(to);
        Map<String, Object> r = service.find(FEB, f, t, type, "start", null);
        for (int i = 0; "RUNNING".equals(r.get("status")); i++) {
            assertTrue(i < 500, "the search ends");
            Thread.sleep(10);
            r = service.find(FEB, f, t, type, "", null);
        }
        return r;
    }

    @Test
    void theStrikesThatGotTheirFirstPosition() throws Exception {
        assertEquals(List.of("2027-02-23"), service.expiries().get("expiries"));
        Map<String, Object> r = find("2026-12-01", "2026-12-31", "BOTH");
        assertEquals("DONE", r.get("status"), String.valueOf(r.get("message")));
        assertEquals(List.of("PIDILITIND 1840.0 CE 2026-12-10", "TCS 1840.0 CE 2026-12-10", "PIDILITIND 1480.0 PE 2026-12-03", "TCS 1480.0 PE 2026-12-03"),
            OptionStrikeTest.rows(r, "rows").stream().map(x -> x.get("symbol") + " " + x.get("strike") + " " + x.get("type") + " " + x.get("date")).toList());
        Map<String, Object> first = OptionStrikeTest.rows(r, "rows").get(0);
        assertEquals(15.0, first.get("open"));
        assertEquals(500.0, first.get("oi"));
        assertEquals(1.0, first.get("lots"));
        assertEquals(1000.0, first.get("oi_now"));
        assertEquals(20.0, first.get("price_now"));
        assertNotNull(first.get("iv"));
        assertEquals(6, read.size(), "only the three strikes of each stock that hold a position are read, not all 52");

        // Another type or range asks the broker nothing; searching again reads only what is not final.
        assertEquals(2, OptionStrikeTest.rows(service.find(FEB, LocalDate.parse("2026-11-01"), LocalDate.parse("2026-11-30"), "PE", "", null), "rows").size());
        assertEquals(6, read.size());
        find("2026-12-01", "2026-12-31", "BOTH");
        assertEquals(6, read.size());
        ByteArrayOutputStream csv = new ByteArrayOutputStream();
        service.export(FEB, LocalDate.parse("2026-12-01"), LocalDate.parse("2026-12-31"), "CE").csv(csv);
        String[] lines = csv.toString(StandardCharsets.UTF_8).split("\r\n");
        assertEquals(3, lines.length);
        assertTrue(lines[1].startsWith("\"PIDILITIND\",\"PIDILITIND\",1840,\"CE\",23-02-2027,\"PIDILITIND 23-FEB-2027 1840 CE\",10-12-2026,75,15,15,15,15,500,500,500,1,7500,1599.87,15.01,"), lines[1]);
    }

    @Test
    void aPositionOpenedTodayIsLive() throws Exception {
        clock = LocalDateTime.parse("2026-12-10T14:00");
        upTo = LocalDate.parse("2026-12-09");
        Map<String, Object> r = find("2026-12-10", "2026-12-10", "CE");
        assertEquals(2, OptionStrikeTest.rows(r, "rows").size(), r.toString());
        assertEquals(true, OptionStrikeTest.rows(r, "rows").get(0).get("live"));
        assertEquals(15.0, OptionStrikeTest.rows(r, "rows").get(0).get("price"));
        int before = read.size();
        find("2026-12-10", "2026-12-10", "CE");
        assertEquals(before + 2, read.size(), "today's are read again, the older ones are not");
    }

    @Test
    void aDayTheBrokerHasNotPublishedIsSaidNotGuessed() throws Exception {
        // Friday evening with daily data up to Wednesday: 1840 CE first traded on the missing Thursday.
        upTo = LocalDate.parse("2026-12-09");
        Map<String, Object> r = find("2026-12-01", "2026-12-31", "CE");
        assertEquals(0, r.get("count"));
        assertEquals(2, r.get("undated"));
        assertEquals("2026-12-10", r.get("not_published"));
    }

    @Test
    void aBrokerThatStopsAnsweringIsContinued() throws Exception {
        down = true;
        Map<String, Object> r = find("2026-12-01", "2026-12-31", "BOTH");
        assertEquals("FAILED", r.get("status"));
        assertTrue(String.valueOf(r.get("message")).contains("Too many requests"));
        down = false;
        r = find("2026-12-01", "2026-12-31", "BOTH");
        assertEquals("DONE", r.get("status"), String.valueOf(r.get("message")));
        assertEquals(4, r.get("count"));
        assertThrows(Refused.class, () -> service.find(FEB.minusDays(1), FEB, FEB, "", "", null), "a progress question never starts a search");
    }
}
