package com.traderakshak.broker;

import com.fasterxml.jackson.databind.JsonNode;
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

    /**
     * Today's order book, as a JSON array in the CANONICAL shape - the fields
     * OrderReconciliationService reads, which happen to be Dhan's own names:
     * {@code orderId, correlationId, orderStatus, filledQty, averageTradedPrice}.
     *
     * <p>{@code orderStatus} uses the vocabulary BrokerOrderStatus understands (TRADED,
     * PART_TRADED, PENDING, TRANSIT, REJECTED, CANCELLED, EXPIRED). Another broker maps its own
     * names into these; it does not get a reconciler of its own.
     */
    JsonNode orderBook(BrokerAccount account) throws BrokerException;

    /** One order by the correlation id this application sent with it, canonical shape; null if none. */
    JsonNode orderByCorrelation(BrokerAccount account, String correlationId) throws BrokerException;
}
