package com.traderakshak.security;

import com.traderakshak.entity.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * One row of login_activity per sign-in. A token carries the number of its row, so signing out
 * really ends that session: the server refuses the token from then on, whoever holds a copy.
 * A password reset or a switched-off login ends all sessions of the account, through token_version.
 */
@Service @RequiredArgsConstructor @Slf4j
public class SessionService {

    private static final int REMEMBERED = 5_000;

    private final JdbcTemplate jdbc;
    private final JwtService jwt;
    private final PlatformTransactionManager tm;

    /** Session number to "still open". */
    private final Map<Long, Boolean> open = new ConcurrentHashMap<>();
    /** Session number to when it was last used, until the next {@link #saveLastActive}. */
    private final Map<Long, Long> used = new ConcurrentHashMap<>();

    /**
     * Inside a sign-in's transaction the row is written in that transaction; outside one, in its own.
     *
     * <p>It used to be REQUIRES_NEW always, which takes a SECOND pool connection while the sign-in still
     * holds its first. With a pool of 6 (the 2 GB server's size), 6 sign-ins at the same moment held
     * all 6 connections and each waited for a seventh: every request to the server hung for the full
     * 30-second pool timeout (measured 2026-12-18, 6 concurrent logins on a server-sized copy), and six
     * wrong passwords sent at once could do the same on purpose. The sign-in transactions are
     * noRollbackFor TradeRakshakException, so a refused attempt is still kept when the sign-in fails.
     */
    private <T> T alone(java.util.function.Supplier<T> work) {
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) return work.get();
        TransactionTemplate tx = new TransactionTemplate(tm);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return tx.execute(s -> work.get());
    }

    public long opened(User u, String loginName, String loginType, String ip, String device) {
        Long id = alone(() -> jdbc.queryForObject("INSERT INTO login_activity(user_id,login_name,login_type,success,ip,device,token_version,last_active_at) "
            + "VALUES (?,?,?,TRUE,?,?,?,now()) RETURNING id", Long.class, u.getId(), cut(loginName, 120), loginType, ip, cut(device, 300), u.getTokenVersion()));
        return id == null ? 0 : id;
    }

    public void refused(Long userId, String loginName, String loginType, String reason, String ip, String device) {
        try {
            alone(() -> jdbc.update("INSERT INTO login_activity(user_id,login_name,login_type,success,reason,ip,device) VALUES (?,?,?,FALSE,?,?,?)",
                userId, cut(loginName, 120), loginType, reason, ip, cut(device, 300)));
        } catch (Exception e) {
            log.warn("[Login] A refused sign-in could not be written down: {}", e.getMessage());
        }
    }

    /** May this token open the application? Every place that accepts a token asks here. */
    public boolean accepts(String token, UserDetails user) {
        if (!jwt.isAccessToken(token, user)) return false;
        Long session = jwt.sessionOf(token);
        if (session == null) return true;                     // signed in before sessions were numbered
        if (!isOpen(session)) return false;
        used.put(session, System.currentTimeMillis());
        return true;
    }

    public boolean isOpen(Long session) {
        if (session == null) return true;
        Boolean known = open.get(session);
        if (known != null) return known;
        if (open.size() > REMEMBERED) open.clear();
        List<Boolean> row = jdbc.queryForList("SELECT logout_at IS NULL FROM login_activity WHERE id=?", Boolean.class, session);
        boolean yes = !row.isEmpty() && Boolean.TRUE.equals(row.get(0));
        open.put(session, yes);
        return yes;
    }

    /** After a password change the same session goes on, under the account's new version. */
    public void carryOn(Long session, User u) {
        if (session != null) jdbc.update("UPDATE login_activity SET token_version=? WHERE id=? AND user_id=?", u.getTokenVersion(), session, u.getId());
    }

    public void close(Long session) {
        if (session == null) return;
        open.put(session, false);
        used.remove(session);
        jdbc.update("UPDATE login_activity SET logout_at=now(),last_active_at=now() WHERE id=? AND logout_at IS NULL", session);
    }

    /** In batches: one write a minute per session, not one per request. */
    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    public void saveLastActive() {
        for (Long session : List.copyOf(used.keySet())) {
            Long at = used.remove(session);
            if (at == null) continue;
            try {
                jdbc.update("UPDATE login_activity SET last_active_at=? WHERE id=? AND logout_at IS NULL", new Timestamp(at), session);
                jdbc.update("UPDATE users SET last_active_at=? WHERE id=(SELECT user_id FROM login_activity WHERE id=?)", new Timestamp(at), session);
            } catch (Exception e) {
                log.debug("[Login] Last active time not saved: {}", e.getMessage());
            }
        }
    }

    private static String cut(String v, int max) { return v == null ? "" : v.length() > max ? v.substring(0, max) : v; }
}
