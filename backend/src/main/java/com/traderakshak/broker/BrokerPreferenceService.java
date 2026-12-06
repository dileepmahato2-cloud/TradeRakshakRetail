package com.traderakshak.broker;

import com.traderakshak.util.DateUtil;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Which broker a user has given each role. Stored in user_broker_preferences (V71).
 *
 * <p>A user with no row gets Dhan for all three roles, which is exactly what the application did
 * before roles existed - so introducing the table changes nothing until someone chooses
 * differently.
 */
@Service
public class BrokerPreferenceService {

    /** Today's behaviour, and the default until a user chooses otherwise. */
    public static final String DEFAULT_BROKER = "dhan";

    public record BrokerPreferences(String tradingBroker, String marketDataBroker,
                                    String backfillBroker, List<String> failoverOrder,
                                    boolean stored) {
        public String brokerFor(BrokerRole role) {
            return switch (role) {
                case TRADING -> tradingBroker;
                case MARKET_DATA -> marketDataBroker;
                case BACKFILL -> backfillBroker;
            };
        }
    }

    @PersistenceContext
    private EntityManager em;

    public BrokerPreferences get(long userId) {
        try {
            @SuppressWarnings("unchecked")
            List<Object[]> rows = em.createNativeQuery(
                "SELECT trading_broker, market_data_broker, backfill_broker, failover_order "
              + "FROM user_broker_preferences WHERE user_id=?1")
                .setParameter(1, userId).getResultList();
            if (!rows.isEmpty()) {
                Object[] r = rows.get(0);
                return new BrokerPreferences(key(r[0]), key(r[1]), key(r[2]), list(r[3]), true);
            }
        } catch (Exception ignored) {
            // Table missing (migration not yet applied) reads as "no preference", which is the
            // pre-roles behaviour - better than failing every order and every screen over it.
        }
        return new BrokerPreferences(DEFAULT_BROKER, DEFAULT_BROKER, DEFAULT_BROKER, List.of(), false);
    }

    @Transactional
    public void save(long userId, Long institutionId, BrokerPreferences p) {
        em.createNativeQuery(
            "INSERT INTO user_broker_preferences(user_id, institution_id, trading_broker, "
          + "market_data_broker, backfill_broker, failover_order, updated_at) "
          + "VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7) "
          + "ON CONFLICT (user_id) DO UPDATE SET institution_id=EXCLUDED.institution_id, "
          + "trading_broker=EXCLUDED.trading_broker, market_data_broker=EXCLUDED.market_data_broker, "
          + "backfill_broker=EXCLUDED.backfill_broker, failover_order=EXCLUDED.failover_order, "
          + "updated_at=EXCLUDED.updated_at")
            .setParameter(1, userId)
            .setParameter(2, institutionId == null ? 1L : institutionId)
            .setParameter(3, key(p.tradingBroker()))
            .setParameter(4, key(p.marketDataBroker()))
            .setParameter(5, key(p.backfillBroker()))
            .setParameter(6, String.join(",", p.failoverOrder() == null ? List.of() : p.failoverOrder()))
            .setParameter(7, DateUtil.now())
            .executeUpdate();
    }

    static String key(Object v) {
        String s = v == null ? "" : String.valueOf(v).trim().toLowerCase(Locale.ROOT);
        return s.isEmpty() ? DEFAULT_BROKER : s;
    }

    static List<String> list(Object v) {
        if (v == null) return List.of();
        List<String> out = new ArrayList<>();
        for (String s : Arrays.asList(String.valueOf(v).split("[,\\s]+"))) {
            String k = s.trim().toLowerCase(Locale.ROOT);
            if (!k.isEmpty() && !out.contains(k)) out.add(k);
        }
        return out;
    }
}
