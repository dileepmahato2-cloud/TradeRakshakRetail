package com.traderakshak.broker;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.traderakshak.broker.BrokerModels.BrokerAccount;
import com.traderakshak.broker.BrokerModels.BrokerException;
import com.traderakshak.broker.BrokerModels.Candle;
import com.traderakshak.broker.BrokerModels.CandleRequest;
import com.traderakshak.broker.BrokerModels.Interval;
import com.traderakshak.broker.BrokerModels.OrderRequest;
import com.traderakshak.broker.BrokerModels.OrderResult;
import com.traderakshak.broker.BrokerModels.Quote;
import com.traderakshak.broker.BrokerPreferenceService.BrokerPreferences;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 8, demonstrated without touching a real broker.
 *
 * <p>Trading = Dhan, Market Data = Fyers, Backfill = Upstox, exactly the combination the
 * specification names - with stand-in adapters, because a real buy and sell would spend real
 * money and Fyers and Upstox have no API code in this application yet. What is being proven is
 * the routing, which is the part the abstraction layer owns: each role reaches its own broker and
 * nothing else, read-only roles fail over and log it, and orders never do.
 */
class BrokerRegistryTest {

    /** A broker that records every call and can be told to fail. */
    static class FakeBroker implements AuthenticationProvider, OrderExecutionProvider,
            PortfolioProvider, MarketDataProvider, HistoricalDataProvider {
        final String key;
        final Set<BrokerCapability> caps;
        final List<String> calls = new ArrayList<>();
        boolean fail;

        FakeBroker(String key, Set<BrokerCapability> caps) { this.key = key; this.caps = caps; }

        @Override public String key() { return key; }
        @Override public String displayName() { return key.toUpperCase(); }
        @Override public Set<BrokerCapability> capabilities() { return caps; }
        @Override public BrokerModels.ConnectionStatus connectionStatus(long userId) {
            return new BrokerModels.ConnectionStatus(true, null, "ok");
        }
        @Override public OrderResult placeOrder(BrokerAccount a, OrderRequest r) throws BrokerException {
            calls.add("order:" + r.side());
            if (fail) throw new BrokerException("TRADING-" + key, key + " timed out");
            return new OrderResult(JsonNodeFactory.instance.textNode(key), Map.of(), Map.of());
        }
        @Override public JsonNode holdings(BrokerAccount a) { calls.add("holdings"); return null; }
        @Override public JsonNode positions(BrokerAccount a) { calls.add("positions"); return null; }
        @Override public JsonNode funds(BrokerAccount a) { calls.add("funds"); return null; }
        @Override public JsonNode tradeBook(BrokerAccount a) { calls.add("trades"); return null; }
        @Override public JsonNode orderBook(BrokerAccount a) { calls.add("orderBook"); return null; }
        @Override public JsonNode orderByCorrelation(BrokerAccount a, String c) { calls.add("order:" + c); return null; }
        @Override public Map<String, Quote> latestQuotes(Collection<String> s) {
            calls.add("quotes");
            if (fail) throw new IllegalStateException(key + " feed down");
            return Map.of("X", new Quote("X", 1, 1, 1, 1, 1, 1, key));
        }
        @Override public Set<Interval> supportedIntervals() { return EnumSet.of(Interval.DAY_1); }
        @Override public List<Candle> candles(BrokerAccount a, CandleRequest r) throws BrokerException {
            calls.add("candles");
            if (fail) throw new BrokerException("BACKFILL-" + key, key + " unavailable");
            return List.of(new Candle(key, 1, 1, 1, 1, 1));
        }
    }

    static class FixedPreferences extends BrokerPreferenceService {
        BrokerPreferences p;
        FixedPreferences(BrokerPreferences p) { this.p = p; }
        @Override public BrokerPreferences get(long userId) { return p; }
    }

    record Switch(BrokerRole role, String from, String to) {}

    static class RecordingLog implements FailoverLog {
        final List<Switch> switches = new ArrayList<>();
        @Override public void record(long u, BrokerRole role, String op, String from, String to, String why) {
            switches.add(new Switch(role, from, to));
        }
    }

    final Set<BrokerCapability> all = EnumSet.allOf(BrokerCapability.class);
    final FakeBroker dhan = new FakeBroker("dhan", all);
    final FakeBroker fyers = new FakeBroker("fyers", all);
    final FakeBroker upstox = new FakeBroker("upstox", all);
    final FakeBroker zerodha = new FakeBroker("zerodha", all);
    final RecordingLog log = new RecordingLog();
    final BrokerAccount acct = new BrokerAccount(1, "x", "c", "t");
    final OrderRequest buy = new OrderRequest("TCS", "BUY", 1, "MARKET", 0, 0, "CNC", "c1", "", "");

    BrokerRegistry registry(List<String> failover) {
        return new BrokerRegistry(List.of(dhan, fyers, upstox, zerodha),
            new FixedPreferences(new BrokerPreferences("dhan", "fyers", "upstox", failover, true)), log);
    }

    @Test
    @DisplayName("Trading=Dhan, Market Data=Fyers, Backfill=Upstox: each role reaches only its own broker")
    void rolesAreIndependent() throws Exception {
        BrokerRegistry r = registry(List.of());
        OrderResult o = r.call(7, BrokerRole.TRADING, OrderExecutionProvider.class, "BUY", p -> p.placeOrder(acct, buy));
        OrderResult s = r.call(7, BrokerRole.TRADING, OrderExecutionProvider.class, "SELL",
            p -> p.placeOrder(acct, new OrderRequest("TCS", "SELL", 1, "MARKET", 0, 0, "CNC", "c2", "", "")));
        Map<String, Quote> q = r.call(7, BrokerRole.MARKET_DATA, MarketDataProvider.class, "quotes", p -> p.latestQuotes(List.of("X")));
        List<Candle> c = r.call(7, BrokerRole.BACKFILL, HistoricalDataProvider.class, "candles",
            p -> p.candles(acct, new CandleRequest("X", Interval.DAY_1, LocalDate.now(), LocalDate.now(), "", "")));

        assertEquals("dhan", o.brokerResponse().asText());
        assertEquals("dhan", s.brokerResponse().asText());
        assertEquals("fyers", q.get("X").updatedAt());
        assertEquals("upstox", c.get(0).time());

        assertEquals(List.of("order:BUY", "order:SELL"), dhan.calls, "orders went to the trading broker only");
        assertEquals(List.of("quotes"), fyers.calls, "live data came from the market data broker only");
        assertEquals(List.of("candles"), upstox.calls, "history came from the backfill broker only");
        assertTrue(zerodha.calls.isEmpty(), "an unselected broker is never touched");
        assertTrue(log.switches.isEmpty());
    }

    @Test
    @DisplayName("Market data fails over to the backup, and the switch is logged")
    void marketDataFailsOver() throws Exception {
        fyers.fail = true;
        Map<String, Quote> q = registry(List.of("zerodha", "upstox"))
            .call(7, BrokerRole.MARKET_DATA, MarketDataProvider.class, "quotes", p -> p.latestQuotes(List.of("X")));
        assertEquals("zerodha", q.get("X").updatedAt(), "first backup served");
        assertEquals(List.of(new Switch(BrokerRole.MARKET_DATA, "fyers", "zerodha")), log.switches);
        assertTrue(upstox.calls.isEmpty(), "the second backup is not tried once the first succeeds");
    }

    @Test
    @DisplayName("Backfill walks the whole failover order, logging each switch")
    void backfillWalksTheChain() throws Exception {
        upstox.fail = true;
        zerodha.fail = true;
        List<Candle> c = registry(List.of("zerodha", "dhan"))
            .call(7, BrokerRole.BACKFILL, HistoricalDataProvider.class, "candles",
                p -> p.candles(acct, new CandleRequest("X", Interval.DAY_1, LocalDate.now(), LocalDate.now(), "", "")));
        assertEquals("dhan", c.get(0).time());
        assertEquals(List.of(new Switch(BrokerRole.BACKFILL, "upstox", "zerodha"),
                             new Switch(BrokerRole.BACKFILL, "zerodha", "dhan")), log.switches);
    }

    @Test
    @DisplayName("An order NEVER fails over to another broker")
    void ordersNeverFailOver() {
        dhan.fail = true;
        BrokerException e = assertThrows(BrokerException.class, () -> registry(List.of("zerodha", "fyers"))
            .call(7, BrokerRole.TRADING, OrderExecutionProvider.class, "BUY", p -> p.placeOrder(acct, buy)));
        assertEquals("TRADING-dhan", e.code(), "the trading broker's own error reaches the user");
        assertTrue(zerodha.calls.isEmpty() && fyers.calls.isEmpty(),
            "a timed-out order may still have been accepted - re-sending it elsewhere opens the position twice");
        assertTrue(log.switches.isEmpty());
    }

    @Test
    @DisplayName("A backup that cannot serve the role is skipped, not tried")
    void incapableBackupIsSkipped() {
        FakeBroker dataless = new FakeBroker("angel", EnumSet.of(BrokerCapability.AUTHENTICATION));
        BrokerRegistry r = new BrokerRegistry(List.of(dhan, fyers, dataless),
            new FixedPreferences(new BrokerPreferences("dhan", "fyers", "dhan", List.of("angel", "dhan"), true)), log);
        List<MarketDataProvider> c = r.candidates(7, BrokerRole.MARKET_DATA, MarketDataProvider.class);
        assertEquals(List.of("fyers", "dhan"), c.stream().map(BrokerAdapter::key).toList());
    }

    @Test
    @DisplayName("Choosing a broker with no adapter is refused at save time, in words")
    void validationNamesTheProblem() {
        BrokerRegistry r = new BrokerRegistry(List.of(dhan), new FixedPreferences(null), log);
        List<String> errors = r.validate(new BrokerPreferences("dhan", "angel", "dhan", List.of("upstox"), true));
        assertEquals(2, errors.size());
        assertTrue(errors.get(0).contains("Market data broker") && errors.get(0).contains("angel"));
        assertTrue(errors.get(1).contains("Failover") && errors.get(1).contains("upstox"));
        assertTrue(r.validate(new BrokerPreferences("dhan", "dhan", "dhan", List.of(), true)).isEmpty());
    }

    @Test
    @DisplayName("No adapter at all gives a clear BROKER-UNAVAILABLE, not a null")
    void unavailableIsExplained() {
        BrokerRegistry r = new BrokerRegistry(List.of(dhan),
            new FixedPreferences(new BrokerPreferences("dhan", "angel", "dhan", List.of(), true)), log);
        BrokerException e = assertThrows(BrokerException.class,
            () -> r.call(7, BrokerRole.MARKET_DATA, MarketDataProvider.class, "quotes", p -> p.latestQuotes(List.of())));
        assertEquals("BROKER-UNAVAILABLE", e.code());
        assertTrue(e.getMessage().contains("angel"));
    }
}
