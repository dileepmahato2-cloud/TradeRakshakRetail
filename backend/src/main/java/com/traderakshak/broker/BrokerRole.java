package com.traderakshak.broker;

/**
 * The three jobs a broker can be given, each chosen independently.
 *
 * <p>{@link #failoverAllowed} is false for TRADING, and that is a safety rule rather than a
 * missing feature. When an order request to the primary broker times out, the order may still
 * have been accepted there. Re-sending it to a backup broker would then open the position twice,
 * at two brokers, with real money - and the second one is the one nobody asked for. Market data
 * and backfill are reads: retrying them elsewhere can only cost a request.
 */
public enum BrokerRole {
    TRADING(BrokerCapability.ORDER_EXECUTION, false),
    MARKET_DATA(BrokerCapability.MARKET_DATA, true),
    BACKFILL(BrokerCapability.HISTORICAL_DATA, true);

    private final BrokerCapability required;
    private final boolean failoverAllowed;

    BrokerRole(BrokerCapability required, boolean failoverAllowed) {
        this.required = required;
        this.failoverAllowed = failoverAllowed;
    }

    public BrokerCapability required() { return required; }

    public boolean failoverAllowed() { return failoverAllowed; }
}
