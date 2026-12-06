package com.traderakshak.broker;

/**
 * What a broker adapter can actually do.
 *
 * <p>Declared by each adapter rather than assumed from its name. Of the eight brokers in the
 * Broker Connect catalogue only Dhan has API code behind it; an adapter that is registered but
 * does not declare a capability is never chosen for a role that needs it, so a missing
 * integration surfaces as "not available" instead of a call into nothing.
 */
public enum BrokerCapability {
    AUTHENTICATION,
    ORDER_EXECUTION,
    PORTFOLIO,
    MARKET_DATA,
    HISTORICAL_DATA
}
