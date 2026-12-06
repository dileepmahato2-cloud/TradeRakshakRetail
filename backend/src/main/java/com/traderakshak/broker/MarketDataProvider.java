package com.traderakshak.broker;

import com.traderakshak.broker.BrokerModels.Quote;

import java.util.Collection;
import java.util.Map;

/**
 * Live prices: LTP, OHLC, volume.
 *
 * <p>Pull-style on purpose. Brokers push ticks over sockets with five different wire formats;
 * the adapter owns its socket and keeps the latest quote per symbol, and the application asks for
 * what it needs. That keeps the feed's threading inside the adapter instead of leaking a callback
 * protocol into every screen.
 */
public interface MarketDataProvider extends BrokerAdapter {

    /** Latest known quote per requested symbol; symbols with no quote are absent, never zero. */
    Map<String, Quote> latestQuotes(Collection<String> symbols);
}
