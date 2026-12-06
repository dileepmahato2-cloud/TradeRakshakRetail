package com.traderakshak.broker;

import com.traderakshak.broker.BrokerModels.ConnectionStatus;

/**
 * Whether a user's stored login for this broker can be used now.
 *
 * <p>Must check the token's expiry, not only the verified flag: broker_credentials.is_verified
 * stays 1 after a Dhan token dies (~24h), which has already sent one investigation into fetch
 * logic that was not at fault.
 */
public interface AuthenticationProvider extends BrokerAdapter {

    ConnectionStatus connectionStatus(long userId);
}
