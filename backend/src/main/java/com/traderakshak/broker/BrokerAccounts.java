package com.traderakshak.broker;

import com.traderakshak.broker.BrokerModels.BrokerAccount;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

/**
 * A user's usable login at a broker, from broker_credentials - for any broker.
 *
 * <p>Replaces DhanBrokerService.activeDhanCredential for code that should follow the user's broker
 * choice. Same rule as that method: active, verified, a token present, and the token not past its
 * expiry - is_verified stays 1 after a token dies, so the expiry is what actually decides.
 */
@Service
public class BrokerAccounts {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @PersistenceContext
    private EntityManager em;

    private final BrokerRegistry registry;

    public BrokerAccounts(BrokerRegistry registry) {
        this.registry = registry;
    }

    /**
     * The account whose broker choices govern system-wide work: the live feed, the scheduled
     * catch-up, the 15:15 freeze. Every scheduled job in this application already runs as user 1
     * of institution 1, so the system follows that account's choices rather than inventing a
     * second setting.
     */
    public static final long SYSTEM_USER_ID = 1L;

    public BrokerRegistry registry() {
        return registry;
    }

    /** The broker this user chose for {@code role}. */
    public String brokerFor(long userId, BrokerRole role) {
        return registry.brokerFor(userId, role);
    }

    /** The account for the broker this user chose for {@code role}, or null when there is none usable. */
    public BrokerAccount forRole(long userId, BrokerRole role) {
        return active(userId, registry.brokerFor(userId, role));
    }

    /** Shorthand for the Trading Broker: orders, order status, funds, trades. */
    public BrokerAccount trading(long userId) {
        return forRole(userId, BrokerRole.TRADING);
    }

    /** The adapter for this user's chosen broker in {@code role}, if it implements {@code type}. */
    public <T extends BrokerAdapter> T provider(long userId, BrokerRole role, Class<T> type) {
        return registry.provider(registry.brokerFor(userId, role), type).orElse(null);
    }

    /** The newest usable login this user has for {@code brokerKey}, or null. */
    public BrokerAccount active(long userId, String brokerKey) {
        if (brokerKey == null || brokerKey.isBlank()) return null;
        try {
            @SuppressWarnings("unchecked")
            List<Object[]> rows = em.createNativeQuery(
                "SELECT id, client_id, access_token_enc, token_expiry FROM broker_credentials "
              + "WHERE user_id=?1 AND LOWER(broker_name)=?2 AND is_active=1 AND is_verified=1 "
              + "AND access_token_enc IS NOT NULL AND access_token_enc<>'' "
              + "ORDER BY id DESC LIMIT 1")
                .setParameter(1, userId)
                .setParameter(2, brokerKey.toLowerCase(Locale.ROOT))
                .getResultList();
            if (rows.isEmpty()) return null;
            Object[] r = rows.get(0);
            if (expired(r[3])) return null;
            return new BrokerAccount(((Number) r[0]).longValue(), brokerKey.toLowerCase(Locale.ROOT),
                                     String.valueOf(r[1]), decode(String.valueOf(r[2])));
        } catch (Exception e) {
            return null;
        }
    }

    /** The credential id of the user's chosen Trading Broker login, or null. */
    public Long tradingCredentialId(long userId) {
        BrokerAccount a = trading(userId);
        return a == null ? null : a.credentialId();
    }

    static boolean expired(Object expiry) {
        if (expiry == null) return false;
        String s = String.valueOf(expiry).trim();
        if (s.isEmpty() || "null".equalsIgnoreCase(s)) return false;
        try {
            // The same parsing as DhanBrokerService.assertTokenLive: space or T, fraction dropped.
            String iso = s.replace(' ', 'T');
            int dot = iso.indexOf('.');
            if (dot > 0) iso = iso.substring(0, dot);
            return LocalDateTime.parse(iso).isBefore(LocalDateTime.now(IST));
        } catch (Exception e) {
            return false;   // an unreadable expiry is not evidence the token is dead
        }
    }

    /** Tokens are stored base64-encoded; a value that is not base64 is used as it is. */
    static String decode(String value) {
        if (value == null) return "";
        try {
            return new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return value;
        }
    }
}
