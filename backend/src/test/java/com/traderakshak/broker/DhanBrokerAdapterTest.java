package com.traderakshak.broker;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.broker.BrokerModels.Candle;
import com.traderakshak.broker.BrokerModels.OrderRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The Dhan order body and candle parsing, checked without sending anything.
 *
 * <p>The body is pinned field by field because it moved out of TradingController into the
 * adapter: the point of the move is that nothing about what Dhan receives changed.
 */
class DhanBrokerAdapterTest {

    @Test
    @DisplayName("the order body is exactly what TradingController used to send")
    void orderBodyUnchanged() {
        var ins = new DhanBrokerAdapter.Instrument("2885", "NSE_EQ", "EQUITY", "RELIANCE", "RELIANCE-EQ");
        Map<String, Object> b = DhanBrokerAdapter.orderBody("1100000001",
            new OrderRequest("RELIANCE", "BUY", 3, "limit order", 2501.5, 0, "CNC", "TRK-abc", "", ""), ins);
        assertEquals(List.of("dhanClientId", "correlationId", "transactionType", "exchangeSegment",
            "productType", "orderType", "validity", "securityId", "quantity", "price", "triggerPrice"),
            List.copyOf(b.keySet()), "same fields, same order");
        assertEquals("1100000001", b.get("dhanClientId"));
        assertEquals("TRK-abc", b.get("correlationId"));
        assertEquals("BUY", b.get("transactionType"));
        assertEquals("NSE_EQ", b.get("exchangeSegment"));
        assertEquals("CNC", b.get("productType"));
        assertEquals("LIMIT", b.get("orderType"), "the same LIMIT/STOP_LOSS/MARKET mapping as before");
        assertEquals("DAY", b.get("validity"));
        assertEquals("2885", b.get("securityId"));
        assertEquals(3, b.get("quantity"));
        assertEquals(2501.5, b.get("price"));
    }

    @Test
    @DisplayName("order types normalise the way the order screen always did")
    void orderTypes() {
        assertEquals("MARKET", BrokerModels.normalizeOrderType(null));
        assertEquals("MARKET", BrokerModels.normalizeOrderType("market"));
        assertEquals("LIMIT", BrokerModels.normalizeOrderType("Limit"));
        assertEquals("STOP_LOSS", BrokerModels.normalizeOrderType("stop loss market"));
    }

    @Test
    @DisplayName("every listed option comes back, also one that has no quote")
    void listedOptionsParse() throws Exception {
        var quotes = new ObjectMapper().readTree("{\"101\":{\"last_price\":20,\"oi\":1000,\"volume\":500},\"102\":{\"last_price\":3.5,\"oi\":0,\"volume\":0}}");
        var l = DhanBrokerAdapter.parseListed(List.of(new Object[]{"101", "PIDILITIND", "CE", 1840.0, 500}, new Object[]{"102", "PIDILITIND", "PE", 1840.0, 500},
            new Object[]{"103", "TCS", "CE", 3000.0, null}), quotes);
        assertEquals(new BrokerModels.ListedOption("PIDILITIND", "CE", 1840, "101", 500, 20.0, 1000.0, 500.0), l.get(0));
        assertEquals(new BrokerModels.ListedOption("PIDILITIND", "PE", 1840, "102", 500, 3.5, null, null), l.get(1));
        assertEquals(new BrokerModels.ListedOption("TCS", "CE", 3000, "103", null, null, null, null), l.get(2));
    }

    @Test
    @DisplayName("a contract's history carries its open interest, and a missing figure stays missing")
    void contractHistoryParses() throws Exception {
        var json = new ObjectMapper().readTree("{\"open\":[14,18],\"high\":[14,18],\"low\":[14,18],\"close\":[14,18],"
            + "\"volume\":[1000,500],\"timestamp\":[1795631400,1795977000],\"open_interest\":[1000,null]}");
        var b = DhanBrokerAdapter.parseContractBars(json);
        assertEquals(List.of("2026-11-26", "2026-11-30"), b.stream().map(x -> x.date().toString()).toList());
        assertEquals(1000.0, b.get(0).openInterest());
        assertEquals(null, b.get(1).openInterest());
        assertEquals(0, DhanBrokerAdapter.parseContractBars(new ObjectMapper().readTree("{}")).size());
        assertEquals(List.of("2026-12-29", "2027-02-23"), DhanBrokerAdapter.parseExpiries(new ObjectMapper().readTree(
            "{\"data\":[\"2027-02-23\",\"2026-12-29\",\"\"],\"status\":\"success\"}")).stream().map(Object::toString).toList());
    }

    @Test
    @DisplayName("Dhan's parallel arrays become one candle per timestamp, in IST")
    void candlesParse() throws Exception {
        var json = new ObjectMapper().readTree(
            "{\"open\":[100,101],\"high\":[105,106],\"low\":[99,100],\"close\":[104,102],"
          + "\"volume\":[5000,6000],\"timestamp\":[1764560700,1764564300]}");
        List<Candle> c = DhanBrokerAdapter.parseCandles(json);
        assertEquals(2, c.size());
        assertEquals("2025-12-01T09:15:00", c.get(0).time(), "epoch seconds rendered in IST");
        assertEquals(104, c.get(0).close());
        assertEquals(6000, c.get(1).volume());
    }

    @Test
    @DisplayName("symbol suffixes are stripped the same way as before the move")
    void symbolNormalisation() {
        assertEquals("RELIANCE", DhanBrokerAdapter.normalizeSymbol("reliance-eq"));
        assertEquals("TCS", DhanBrokerAdapter.normalizeSymbol("TCS.NS"));
        assertEquals("ABC", DhanBrokerAdapter.normalizeSymbol(" ABC-BE "));
    }
}
