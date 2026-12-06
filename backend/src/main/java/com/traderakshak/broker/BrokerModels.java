package com.traderakshak.broker;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.LocalDate;
import java.util.Locale;
import java.util.Map;

/**
 * The broker-neutral vocabulary every adapter speaks.
 *
 * <p>Application code builds these and reads these; only an adapter translates them into a
 * particular broker's request body and back. A field that exists for one broker only (Dhan's
 * security id, Zerodha's instrument token) travels as a hint the adapter may use or ignore, never
 * as a required argument of the interface.
 */
public final class BrokerModels {

    private BrokerModels() {}

    /** One stored, decoded broker login. Built from broker_credentials by the caller. */
    public record BrokerAccount(long credentialId, String brokerKey, String clientId,
                                String accessToken) {}

    /** Whether a broker can be used right now, and why not when it cannot. */
    public record ConnectionStatus(boolean connected, String tokenExpiry, String message) {}

    /** BUY or SELL, in any order type, broker-neutral. */
    public record OrderRequest(String symbol, String side, int quantity, String orderType,
                               double price, double triggerPrice, String productType,
                               String correlationId, String securityIdHint,
                               String exchangeSegmentHint) {}

    /** What was sent and what came back, kept for the audit trail and the journal. */
    public record OrderResult(JsonNode brokerResponse, Map<String, Object> sentBody,
                              Map<String, Object> resolvedInstrument) {}

    /** One live quote. */
    public record Quote(String symbol, double ltp, double open, double high, double low,
                        double close, double volume, String updatedAt) {}

    /** One OHLCV bar. */
    public record Candle(String time, double open, double high, double low, double close,
                         double volume) {}

    /** The bar widths Phase 7 asks every backfill provider to be addressed in. */
    public enum Interval {
        MIN_1, MIN_5, MIN_15, HOUR_1, DAY_1, WEEK_1, MONTH_1
    }

    /** A historical request. */
    public record CandleRequest(String symbol, Interval interval, LocalDate from, LocalDate to,
                                String securityIdHint, String exchangeSegmentHint) {}

    /**
     * Order types in one vocabulary. The same rule the order screen applied before the adapter
     * existed: anything containing LIMIT is a limit order, anything containing STOP a stop-loss,
     * otherwise market.
     */
    public static String normalizeOrderType(String value) {
        String v = value == null ? "MARKET" : value.trim().toUpperCase(Locale.ROOT);
        if (v.contains("LIMIT")) return "LIMIT";
        if (v.contains("STOP")) return "STOP_LOSS";
        return "MARKET";
    }

    /** A broker said no, or could not be reached. {@code code} is shown to the user. */
    public static class BrokerException extends Exception {
        private final String code;

        public BrokerException(String code, String message) {
            super(message);
            this.code = code;
        }

        public BrokerException(String code, String message, Throwable cause) {
            super(message, cause);
            this.code = code;
        }

        public String code() { return code; }
    }
}
