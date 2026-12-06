package com.traderakshak.broker;

import com.fasterxml.jackson.databind.JsonNode;
import com.traderakshak.broker.BrokerModels.BrokerAccount;
import com.traderakshak.broker.BrokerModels.BrokerException;

/**
 * Read-only account state at the trading broker.
 *
 * <p>Returned as the broker's own JSON in this first stage. Every caller today stores that JSON
 * as received (broker_data_snapshots) and normalises it there; a neutral holdings model belongs
 * with the second broker that needs one, not before it.
 */
public interface PortfolioProvider extends BrokerAdapter {

    JsonNode holdings(BrokerAccount account) throws BrokerException;

    JsonNode positions(BrokerAccount account) throws BrokerException;
}
