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
