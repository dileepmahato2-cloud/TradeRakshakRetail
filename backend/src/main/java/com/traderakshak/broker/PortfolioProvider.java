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

    /**
     * Funds, CANONICAL shape: {@code availableBalance} (Dhan's own spelling
     * {@code availabelBalance} is also read), {@code sodLimit}, {@code utilizedAmount},
     * {@code withdrawableBalance}, {@code collateralAmount}.
     */
    JsonNode funds(BrokerAccount account) throws BrokerException;

    /**
     * Today's executed trades, JSON array, CANONICAL shape: {@code orderId, exchangeTradeId,
     * tradingSymbol, transactionType, tradedQuantity, tradedPrice, exchangeTime}.
     */
    JsonNode tradeBook(BrokerAccount account) throws BrokerException;
}
