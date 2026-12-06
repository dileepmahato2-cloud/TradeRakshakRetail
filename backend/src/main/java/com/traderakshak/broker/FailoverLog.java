package com.traderakshak.broker;

/**
 * Where a broker switch is recorded. An interface so the registry can be tested without a
 * database; the real one writes broker_failover_log.
 */
public interface FailoverLog {

    void record(long userId, BrokerRole role, String operation, String fromBroker,
                String toBroker, String reason);
}
