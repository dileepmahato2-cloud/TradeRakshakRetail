package com.traderakshak.broker;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.LocalDate;
import java.util.List;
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

    /**
     * One option contract at one strike, as the broker's option chain reports it. Fields the
     * broker did not send are null, never zero: a premium of 0 and an unknown premium are
     * different facts.
     */
    public record OptionLeg(double strike, String optionType, String securityId, Double ltp,
                            Double openInterest, Double volume, Double previousOi, Double delta,
                            Double theta, Double iv, Double bid, Double ask) {
        /** The six fields every chain carries; greeks, IV, previous OI and the book stay unknown. */
        public OptionLeg(double strike, String optionType, String securityId, Double ltp,
                         Double openInterest, Double volume) {
            this(strike, optionType, securityId, ltp, openInterest, volume, null, null, null, null, null, null);
        }
    }

    /**
     * A fuller quote than {@link Quote}: the volume-weighted average price of the session and,
     * for a futures or options contract, its open interest. Fields the broker did not send are
     * null, never zero.
     */
    public record DetailedQuote(Double ltp, Double prevClose, Double vwap, Double openInterest,
                                Double volume, Double open, Double high, Double low, String asOf) {}

    /** Detailed quotes of equities (by NSE symbol) and contracts, from one request where possible. */
    public record DetailedQuotes(Map<String, DetailedQuote> equities, Map<ContractRef, DetailedQuote> contracts) {}

    /**
     * An underlying's option chain for one expiry: its legs, the underlying price the broker
     * quoted with it, and the request that produced it (kept so a wrong segment code shows up in
     * the stored row instead of being guessed at later).
     */
    public record OptionChain(String underlyingSecurityId, String expiry, Double underlyingLtp,
                              List<OptionLeg> legs, String segmentUsed, String fetchedAt) {}

    /**
     * A futures or options contract, described the way the exchange lists it rather than by any
     * one broker's id: each broker resolves its own instrument from these four fields.
     *
     * @param instrumentType FUT, CE or PE
     * @param strike         null for a future
     */
    public record ContractRef(String underlying, java.time.LocalDate expiry, String instrumentType,
                              Double strike) {}

    /** One OHLCV bar. */
    public record Candle(String time, double open, double high, double low, double close,
                         double volume) {}

    /** One session of one futures or options contract. Volume and open interest in shares; a figure the broker did not send is null. */
    public record ContractBar(LocalDate date, double open, double high, double low, double close,
                              double volume, Double openInterest) {}

    /**
     * One listed stock option with its latest quote, and the id this broker knows it by. A figure the
     * broker did not send, such as the OI of a contract nobody holds, is null.
     */
    public record ListedOption(String underlying, String optionType, double strike, String instrumentId, Integer lotSize,
                               Double ltp, Double openInterest, Double volume) {}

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
