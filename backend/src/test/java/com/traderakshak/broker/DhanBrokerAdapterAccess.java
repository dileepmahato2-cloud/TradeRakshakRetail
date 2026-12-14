package com.traderakshak.broker;

import com.fasterxml.jackson.databind.JsonNode;

/** Test bridge to the adapter's package-private chain parser. */
public final class DhanBrokerAdapterAccess {
    private DhanBrokerAdapterAccess() {}

    public static BrokerModels.OptionChain parse(JsonNode json) {
        return DhanBrokerAdapter.parseOptionChain(json, "2885", "2026-12-29", "NSE_FNO");
    }

    public static BrokerModels.DetailedQuote detailedQuote(JsonNode json) {
        return DhanBrokerAdapter.parseDetailedQuote(json);
    }

    public static java.util.Map<java.time.LocalDate, Double> dailyOi(JsonNode json) {
        return DhanBrokerAdapter.parseDailyOpenInterest(json);
    }
}
