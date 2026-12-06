package com.traderakshak.broker;

import java.util.Set;

/**
 * The common root of every broker integration. A Spring bean implementing this is discovered by
 * {@link BrokerRegistry}; nothing else needs registering.
 *
 * <p>To add a broker, implement the capability interfaces it supports - {@link
 * AuthenticationProvider}, {@link OrderExecutionProvider}, {@link PortfolioProvider}, {@link
 * MarketDataProvider}, {@link HistoricalDataProvider} - and declare them in {@link
 * #capabilities()}. Application code never names the class.
 */
public interface BrokerAdapter {

    /** Lower-case key, matching broker_credentials.broker_name: "dhan", "zerodha", ... */
    String key();

    /** Shown on screen. */
    String displayName();

    /** What this adapter genuinely implements. */
    Set<BrokerCapability> capabilities();

    default boolean supports(BrokerCapability c) {
        return capabilities().contains(c);
    }
}
