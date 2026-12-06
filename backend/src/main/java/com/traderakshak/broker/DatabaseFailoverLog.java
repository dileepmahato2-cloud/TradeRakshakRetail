package com.traderakshak.broker;

import com.traderakshak.util.DateUtil;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Every failover kept as a row, not only as a log line.
 *
 * <p>A failover is exactly the event someone asks about days later - "why did the 2 Dec backfill
 * come from Upstox" - and an application log line from that night has usually scrolled away.
 * REQUIRES_NEW so the record survives even when the operation that triggered it rolls back.
 */
@Slf4j
@Component
public class DatabaseFailoverLog implements FailoverLog {

    @PersistenceContext
    private EntityManager em;

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(long userId, BrokerRole role, String operation, String fromBroker,
                       String toBroker, String reason) {
        log.warn("[BrokerFailover] user={} role={} op={} {} -> {} : {}",
                 userId, role, operation, fromBroker, toBroker, reason);
        try {
            em.createNativeQuery(
                "INSERT INTO broker_failover_log(user_id, role, operation, from_broker, "
              + "to_broker, reason, created_at) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)")
                .setParameter(1, userId)
                .setParameter(2, role.name())
                .setParameter(3, operation)
                .setParameter(4, fromBroker)
                .setParameter(5, toBroker)
                .setParameter(6, reason == null ? null
                    : reason.length() > 1000 ? reason.substring(0, 1000) : reason)
                .setParameter(7, DateUtil.now())
                .executeUpdate();
        } catch (Exception e) {
            // The warning above already carries everything; a failed audit insert must never
            // become the reason the data call itself fails.
            log.debug("[BrokerFailover] could not store failover row: {}", e.getMessage());
        }
    }
}
