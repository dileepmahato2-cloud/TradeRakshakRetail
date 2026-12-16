package com.traderakshak.service;

import com.traderakshak.entity.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * The global and personal kill switch (design v5 6.8: "neither the global nor the personal kill switch
 * is on" is a pre-trade check). It stops REAL orders only. Paper trading is not money and carries on.
 *
 * <p>Fails closed: if the switch table cannot be read, {@link #blockedFor} says trading is stopped.
 * A switch that wrongly blocks costs a missed trade; one that wrongly allows places an order the
 * Super Admin tried to stop.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KillSwitchService {

    public static final Set<String> SCOPES = Set.of("ALL", "BROKER", "CONNECTION", "USER");

    private final JdbcTemplate jdbc;
    private final AuditLog audit;
    @org.springframework.beans.factory.annotation.Autowired @org.springframework.context.annotation.Lazy
    private com.traderakshak.service.support.NotificationCenterService notices;

    /** Live switches, newest first. */
    public List<Map<String, Object>> live() {
        return jdbc.queryForList("SELECT k.id, k.scope, k.target, k.reason, k.set_by, u.name AS set_by_name, k.set_at "
            + "FROM trading_kill_switch k LEFT JOIN users u ON u.id = k.set_by "
            + "WHERE k.cleared_at IS NULL ORDER BY k.set_at DESC");
    }

    /** Every switch-on and switch-off, newest first. */
    public List<Map<String, Object>> history(int limit) {
        return jdbc.queryForList("SELECT k.id, k.scope, k.target, k.reason, u.name AS set_by_name, k.set_at, "
            + "c.name AS cleared_by_name, k.cleared_at, k.clear_note "
            + "FROM trading_kill_switch k LEFT JOIN users u ON u.id = k.set_by LEFT JOIN users c ON c.id = k.cleared_by "
            + "ORDER BY k.set_at DESC LIMIT ?", Math.max(1, Math.min(limit, 500)));
    }

    /**
     * Why a real order for this user, broker and saved connection may not go out now, or empty when
     * none of the four switches covers it. Any argument may be null when it is not known yet.
     */
    public Optional<String> blockedFor(Long userId, String brokerCode, Long connectionId) {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT scope, target, reason FROM trading_kill_switch WHERE cleared_at IS NULL AND ("
                    + " scope = 'ALL'"
                    + " OR (scope = 'BROKER' AND lower(target) = lower(CAST(? AS TEXT)))"
                    + " OR (scope = 'CONNECTION' AND target = CAST(? AS TEXT))"
                    + " OR (scope = 'USER' AND target = CAST(? AS TEXT)))",
                brokerCode, connectionId == null ? null : connectionId.toString(), userId == null ? null : userId.toString());
            if (rows.isEmpty()) return Optional.empty();
            Map<String, Object> r = rows.get(0);
            return Optional.of(describe((String) r.get("scope")) + " Reason: " + r.get("reason"));
        } catch (Exception e) {
            log.error("[KillSwitch] could not be read, so real orders are stopped: {}", e.getMessage());
            return Optional.of("Real orders are stopped because the kill switch could not be checked.");
        }
    }

    private static String describe(String scope) {
        return switch (scope) {
            case "ALL" -> "All real trading is stopped by the Super Admin.";
            case "BROKER" -> "Real trading through this broker is stopped by the Super Admin.";
            case "CONNECTION" -> "This broker connection is stopped by the Super Admin.";
            default -> "You have switched off your own real trading.";
        };
    }

    /** Switch on. The caller has already decided the actor may; this only records it. */
    @Transactional
    public Map<String, Object> switchOn(User actor, String scope, String target, String reason) {
        scope = scope == null ? "" : scope.trim().toUpperCase(Locale.ROOT);
        if (!SCOPES.contains(scope)) throw new IllegalArgumentException("Choose all trading, one broker, one connection or your own.");
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("Give a reason; it is shown to everyone the switch stops.");
        target = "ALL".equals(scope) ? null : (target == null ? "" : target.trim());
        if (!"ALL".equals(scope) && target.isEmpty()) throw new IllegalArgumentException("Choose what to stop.");
        if (!live(scope, target).isEmpty()) throw new IllegalStateException("That switch is already on.");
        Long id = jdbc.queryForObject("INSERT INTO trading_kill_switch(scope, target, reason, set_by) VALUES (?,?,?,?) RETURNING id",
            Long.class, scope, target, reason.trim(), actor.getId());
        audit.record(actor, "KILL_SWITCH_ON", "kill_switch", id, scope + (target == null ? "" : " " + target), null,
            Map.of("reason", reason.trim()));
        log.warn("[KillSwitch] ON {} {} by user {}: {}", scope, target, actor.getId(), reason.trim());
        tellOwners(scope, target, "BROKER_STOPPED", "Real orders are stopped",
            describe(scope) + " Reason: " + reason.trim() + ". Paper trading carries on.", "kill:" + id + ":on");
        return Map.of("id", id);
    }

    /** Switch off one live switch. */
    @Transactional
    public void switchOff(User actor, long id, String note) {
        Map<String, Object> row = jdbc.queryForList("SELECT scope, target FROM trading_kill_switch WHERE id = ? AND cleared_at IS NULL", id)
            .stream().findFirst().orElseThrow(() -> new IllegalStateException("That switch is not on."));
        jdbc.update("UPDATE trading_kill_switch SET cleared_by = ?, cleared_at = now(), clear_note = ? WHERE id = ? AND cleared_at IS NULL",
            actor.getId(), note == null ? null : note.trim(), id);
        audit.record(actor, "KILL_SWITCH_OFF", "kill_switch", id, row.get("scope") + (row.get("target") == null ? "" : " " + row.get("target")),
            null, note == null ? Map.of() : Map.of("note", note.trim()));
        log.warn("[KillSwitch] OFF #{} {} by user {}", id, row.get("scope"), actor.getId());
        tellOwners((String) row.get("scope"), (String) row.get("target"), "BROKER_RESUMED", "Real orders are allowed again",
            "The stop on real trading has been lifted.", "kill:" + id + ":off");
    }

    /**
     * The owners of the active broker connections a platform switch stops (design 12.1, Broker: connection owner).
     * A personal switch tells nobody else. Never throws: the switch itself has already been recorded.
     */
    private void tellOwners(String scope, String target, String type, String subject, String message, String key) {
        if ("USER".equals(scope)) return;
        try {
            List<Long> owners = switch (scope) {
                case "ALL" -> jdbc.queryForList("SELECT DISTINCT user_id FROM broker_credentials WHERE is_active = 1", Long.class);
                case "BROKER" -> jdbc.queryForList("SELECT DISTINCT user_id FROM broker_credentials WHERE is_active = 1 AND UPPER(broker_name) = UPPER(?)", Long.class, target);
                default -> target != null && target.matches("\\d{1,18}")
                    ? jdbc.queryForList("SELECT user_id FROM broker_credentials WHERE id = ?", Long.class, Long.parseLong(target)) : List.of();
            };
            notices.notify(owners, type, subject, message, "/trading", key);
        } catch (Exception e) {
            log.warn("[KillSwitch] Could not tell the connection owners: {}", e.getMessage());
        }
    }

    /** The live switch row for a scope and target, if any. */
    public Optional<Map<String, Object>> liveRow(long id) {
        return jdbc.queryForList("SELECT id, scope, target FROM trading_kill_switch WHERE id = ? AND cleared_at IS NULL", id).stream().findFirst();
    }

    private List<Map<String, Object>> live(String scope, String target) {
        return jdbc.queryForList("SELECT id FROM trading_kill_switch WHERE cleared_at IS NULL AND scope = ? AND coalesce(target,'') = ?",
            scope, target == null ? "" : target);
    }

    /** The live personal switch of one user, if any. */
    public Optional<Map<String, Object>> personal(long userId) {
        return jdbc.queryForList("SELECT id, reason, set_at FROM trading_kill_switch WHERE cleared_at IS NULL AND scope = 'USER' AND target = ?",
            Long.toString(userId)).stream().findFirst();
    }
}
