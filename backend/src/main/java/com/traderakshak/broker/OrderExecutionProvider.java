package com.traderakshak.broker;

import com.traderakshak.broker.BrokerModels.BrokerAccount;
import com.traderakshak.broker.BrokerModels.BrokerException;
import com.traderakshak.broker.BrokerModels.OrderRequest;
import com.traderakshak.broker.BrokerModels.OrderResult;

/**
 * Sends one order to one broker.
 *
 * <p>Only the broker-specific part lives here: mapping the symbol to the broker's instrument,
 * building its request body, sending it, and reading the reply. Everything that must be true of
 * an order whichever broker carries it - the trading gate, idempotency, the audit row, the
 * journal entry, price validation - stays in the application and runs before and after this
 * call, unchanged.
 *
 * <p>Never retried elsewhere by the registry. See {@link BrokerRole#TRADING}.
 */
public interface OrderExecutionProvider extends BrokerAdapter {

    OrderResult placeOrder(BrokerAccount account, OrderRequest request) throws BrokerException;
}
