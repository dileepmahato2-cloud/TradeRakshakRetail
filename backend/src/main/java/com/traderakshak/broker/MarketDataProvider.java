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

    /**
     * The option chain of one underlying for one expiry, from the broker's own chain endpoint:
     * the strikes are the ones the exchange actually lists, never computed from an interval.
     * Addressed by NSE symbol so each broker resolves its own instrument ids.
     *
     * <p>Not every broker serves a chain; the default says so rather than returning an empty one,
     * which would read as "no strikes listed".
     */
    default BrokerModels.OptionChain optionChain(BrokerModels.BrokerAccount account,
                                                 String underlyingSymbol,
                                                 java.time.LocalDate expiry) throws BrokerModels.BrokerException {
        throw new BrokerModels.BrokerException("OPTION-CHAIN-UNSUPPORTED",
            displayName() + " does not provide an option chain.");
    }

    /** Every option of these underlyings listed for one expiry, with its latest quote: thousands of contracts in a few requests. */
    default java.util.List<BrokerModels.ListedOption> listedOptions(BrokerModels.BrokerAccount account, Collection<String> underlyings,
                                                                    java.time.LocalDate expiry) throws BrokerModels.BrokerException {
        throw new BrokerModels.BrokerException("LISTED-OPTIONS-UNSUPPORTED",
            displayName() + " does not provide quotes of all listed options.");
    }

    /** The option expiries the exchange lists for an underlying now, nearest first. */
    default java.util.List<java.time.LocalDate> optionExpiries(BrokerModels.BrokerAccount account, String underlyingSymbol)
            throws BrokerModels.BrokerException {
        throw new BrokerModels.BrokerException("OPTION-EXPIRIES-UNSUPPORTED",
            displayName() + " does not provide the list of option expiries.");
    }

    /**
     * Last traded price of futures and options contracts. Contracts with no price are absent from
     * the result, never zero. A broker that cannot price contracts says so rather than returning
     * an empty map, which would read as "no trade yet".
     */
    /**
     * Session VWAP, OHLC and open interest for equities and contracts. A broker that cannot serve
     * them says so; an instrument with no quote is absent from the result.
     */
    default BrokerModels.DetailedQuotes detailedQuotes(BrokerModels.BrokerAccount account,
                                                       Collection<String> equities,
                                                       Collection<BrokerModels.ContractRef> contracts)
            throws BrokerModels.BrokerException {
        throw new BrokerModels.BrokerException("DETAILED-QUOTE-UNSUPPORTED",
            displayName() + " does not provide VWAP and open-interest quotes.");
    }

    default Map<BrokerModels.ContractRef, Double> contractPrices(BrokerModels.BrokerAccount account,
                                                                 Collection<BrokerModels.ContractRef> contracts)
            throws BrokerModels.BrokerException {
        throw new BrokerModels.BrokerException("CONTRACT-PRICE-UNSUPPORTED",
            displayName() + " does not provide futures and options prices.");
    }
}
