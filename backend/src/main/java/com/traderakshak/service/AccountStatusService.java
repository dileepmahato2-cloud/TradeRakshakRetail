package com.traderakshak.service;

import com.traderakshak.entity.User;
import com.traderakshak.exception.TradeRakshakException;
import com.traderakshak.repository.UserRepository;
import com.traderakshak.security.AccessGuard;
import com.traderakshak.security.PermissionService;
import com.traderakshak.util.DateUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;

/**
 * Account status (design v5, section 4): Pending, Active, Locked, Inactive, Suspended, Deleted. Every change needs a
 * reason and is recorded in {@code account_status_history} and the audit log. Delete is soft and can be undone for
 * 30 days; the user ID is never reused. Leaving Active ends the login's sessions (the token check reads the status).
 * Suspending also pauses the login's broker connections.
 *
 * <p>Kept: nobody changes their own status, and the last active Super Admin cannot be switched off. Added: the last
 * active Institute Admin of an institute cannot be switched off either.
 */
@Service
@RequiredArgsConstructor
public class AccountStatusService {

    public static final List<String> STATUSES = List.of("pending", "active", "locked", "inactive", "suspended", "deleted");
    public static final int RESTORE_DAYS = 30;
    private static final int MIN_REASON = 5;

    private final UserRepository users;
    private final UserAccessService access;
    private final PermissionService permissions;
    private final JdbcTemplate jdbc;
    private final AuditLog audit;

    /** Logins this admin may manage, with status details; {@code status} and {@code q} filter. */
    public List<Map<String, Object>> list(User actor, String status, String q) {
        String want = status == null || status.isBlank() ? null : status.trim().toLowerCase(Locale.ROOT);
        String needle = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
        Map<Long, Map<String, Object>> extra = new HashMap<>();
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT id, status_reason, status_changed_at, deleted_at, status_before_delete FROM users"))
            extra.put(((Number) r.get("id")).longValue(), r);
        Map<Long, String> institutes = new HashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT id, name FROM institutions"))
            institutes.put(((Number) r.get("id")).longValue(), String.valueOf(r.get("name")));
        List<Map<String, Object>> out = new ArrayList<>();
        for (User u : access.visibleTo(actor)) {
            String st = norm(u.getStatus());
            if (want != null && !want.equals(st)) continue;
            if (!needle.isEmpty() && !(contains(u.getName(), needle) || contains(u.getEmail(), needle) || contains(u.getLoginName(), needle)
                    || contains(u.getTrUserId(), needle))) continue;
            Map<String, Object> e = extra.getOrDefault(u.getId(), Map.of());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", u.getId());
            m.put("tr_user_id", u.getTrUserId());
            m.put("name", u.getName());
            m.put("email", u.getEmail());
            m.put("login_name", u.getLoginName());
            m.put("role", PermissionService.roleOf(u));
            m.put("institution_id", u.getInstitutionId());
            m.put("institute", institutes.get(u.getInstitutionId()));
            m.put("status", st);
            m.put("locked_until", u.isAccountNonLocked() ? null : u.getLockoutUntil());
            m.put("failed_logins", u.getFailedLoginCount());
            m.put("reason", e.get("status_reason"));
            m.put("changed_at", e.get("status_changed_at"));
            m.put("last_login", u.getLastLogin());
            Object del = e.get("deleted_at");
            if ("deleted".equals(st) && del instanceof java.sql.Timestamp ts) {
                long left = RESTORE_DAYS - java.time.Duration.between(ts.toLocalDateTime(), LocalDateTime.now()).toDays();
                m.put("restore_days_left", Math.max(0, left));
            }
            m.put("self", Objects.equals(u.getId(), actor.getId()));
            out.add(m);
        }
        out.sort(Comparator.comparing((Map<String, Object> m) -> String.valueOf(m.get("name")), String.CASE_INSENSITIVE_ORDER));
        return out;
    }

    public List<Map<String, Object>> history(User actor, Long id) {
        access.require(actor, id);
        return jdbc.queryForList("SELECT h.old_status, h.new_status, h.reason, h.changed_at, u.name AS changed_by "
            + "FROM account_status_history h LEFT JOIN users u ON u.id = h.changed_by WHERE h.user_id = ? ORDER BY h.changed_at DESC, h.id DESC", id);
    }

    /** Pending, Active, Locked, Inactive or Suspended, with a reason. Delete and restore have their own calls. */
    @Transactional
    public Map<String, Object> change(User actor, Long id, String newStatus, String reason) {
        String to = norm(newStatus);
        if (!STATUSES.contains(to) || "deleted".equals(to))
            throw new TradeRakshakException("ACC-001", "Choose Pending, Active, Locked, Inactive or Suspended.");
        User target = access.require(actor, id);
        String from = norm(target.getStatus());
        if ("deleted".equals(from)) throw new TradeRakshakException("ACC-002", "This login is deleted. Restore it first.");
        if (to.equals(from)) throw new TradeRakshakException("ACC-003", "The login is already " + to + ".");
        String why = requireReason(reason);
        guard(actor, target, to);
        apply(actor, target, from, to, why);
        if ("active".equals(to)) { target.setFailedLoginCount(0); target.setLockoutUntil(null); users.save(target); }
        if ("suspended".equals(to)) pauseBroker(target);
        return Map.of("id", target.getId(), "status", to);
    }

    /** Clears a lock from wrong passwords (and a Locked status) with a reason. */
    @Transactional
    public Map<String, Object> unlock(User actor, Long id, String reason) {
        User target = access.require(actor, id);
        String why = requireReason(reason);
        String from = norm(target.getStatus());
        target.setFailedLoginCount(0);
        target.setLockoutUntil(null);
        users.save(target);
        if ("locked".equals(from)) apply(actor, target, from, "active", why);
        else history(target.getId(), from, from, "Unlocked: " + why, actor.getId());
        audit.user(actor, "ACCOUNT_UNLOCKED", target, Map.of("reason", why));
        return Map.of("id", target.getId(), "status", "locked".equals(from) ? "active" : from);
    }

    /** Soft delete: restorable for 30 days. The user ID is never reused. */
    @Transactional
    public Map<String, Object> delete(User actor, Long id, String reason) {
        User target = access.require(actor, id);
        String from = norm(target.getStatus());
        if ("deleted".equals(from)) throw new TradeRakshakException("ACC-003", "The login is already deleted.");
        String why = requireReason(reason);
        guard(actor, target, "deleted");
        jdbc.update("UPDATE users SET deleted_at = now(), status_before_delete = ? WHERE id = ?", from, target.getId());
        apply(actor, target, from, "deleted", why);
        pauseBroker(target);
        return Map.of("id", target.getId(), "status", "deleted", "restore_days", RESTORE_DAYS);
    }

    /** Undoes a delete within 30 days, back to the status the login had before. */
    @Transactional
    public Map<String, Object> restore(User actor, Long id, String reason) {
        User target = access.require(actor, id);
        if (!"deleted".equals(norm(target.getStatus()))) throw new TradeRakshakException("ACC-004", "Only a deleted login can be restored.");
        String why = requireReason(reason);
        Map<String, Object> row = jdbc.queryForMap("SELECT deleted_at, status_before_delete FROM users WHERE id = ?", target.getId());
        Object del = row.get("deleted_at");
        if (del instanceof java.sql.Timestamp ts && ts.toLocalDateTime().plusDays(RESTORE_DAYS).isBefore(LocalDateTime.now()))
            throw new TradeRakshakException("ACC-005", "The 30 days to restore this login have passed.");
        String back = row.get("status_before_delete") == null ? "inactive" : norm(String.valueOf(row.get("status_before_delete")));
        if ("deleted".equals(back) || !STATUSES.contains(back)) back = "inactive";
        jdbc.update("UPDATE users SET deleted_at = NULL, status_before_delete = NULL WHERE id = ?", target.getId());
        apply(actor, target, "deleted", back, why);
        return Map.of("id", target.getId(), "status", back);
    }

    // ── Rules ────────────────────────────────────────────────────────────────

    private void guard(User actor, User target, String to) {
        boolean off = !"active".equals(to);
        if (!off) return;
        if (Objects.equals(actor.getId(), target.getId()))
            throw new TradeRakshakException("USR-008", "You cannot switch off the login you are using.");
        if (target.isSuperAdmin() && target.isEnabled() && !access.otherActiveSuperAdmin(target.getId()))
            throw new TradeRakshakException("USR-009", "This is the only active super admin. Make another one first.");
        if ("INSTITUTE".equals(PermissionService.roleOf(target)) && target.isEnabled() && target.getInstitutionId() != null) {
            Integer others = jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE role_code = ? AND institution_id = ? AND id <> ? "
                + "AND lower(COALESCE(status,'')) = 'active'", Integer.class, "INSTITUTE", target.getInstitutionId(), target.getId());
            if (others == null || others == 0)
                throw new TradeRakshakException("USR-016", "This is the institute's only active Institute Admin. Make another one first.");
        }
    }

    private void apply(User actor, User target, String from, String to, String why) {
        target.setStatus(to);
        if ("suspended".equals(to)) target.setSuspendedReason(why);
        else if ("active".equals(to)) target.setSuspendedReason(null);
        target.setUpdatedAt(DateUtil.now());
        users.save(target);
        jdbc.update("UPDATE users SET status_reason = ?, status_changed_at = now(), status_changed_by = ? WHERE id = ?", why, actor.getId(), target.getId());
        history(target.getId(), from, to, why, actor.getId());
        audit.user(actor, "ACCOUNT_STATUS", target, Map.of("from", from, "to", to, "reason", why));
    }

    private void history(Long userId, String from, String to, String why, Long by) {
        jdbc.update("INSERT INTO account_status_history (user_id, old_status, new_status, reason, changed_by) VALUES (?,?,?,?,?)",
            userId, from, to, why, by);
    }

    /** Design 4: suspending pauses the login's broker connections (trade intents and live checks arrive in later phases). */
    private void pauseBroker(User target) {
        try {
            jdbc.update("UPDATE broker_connections SET connection_status = ? WHERE user_id = ?", "PAUSED", target.getId());
        } catch (Exception ignored) { /* no broker table on this installation */ }
    }

    public static String requireReason(String reason) {
        if (reason == null || reason.trim().length() < MIN_REASON)
            throw new TradeRakshakException("ACC-006", "Give a reason of at least " + MIN_REASON + " characters; it is recorded.");
        return reason.trim().length() > 500 ? reason.trim().substring(0, 500) : reason.trim();
    }

    static String norm(String s) {
        String v = s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
        return "blocked".equals(v) ? "suspended" : v;
    }

    private static boolean contains(String s, String needle) { return s != null && s.toLowerCase(Locale.ROOT).contains(needle); }

    /** Exposed for screens that check whether an admin may delete (accounts.delete). */
    public boolean canDelete(User actor) { return permissions.can(actor, "accounts.delete"); }

    /** For callers that only have an id and want the guard to run; e.g. tests. */
    void requireAdministers(User actor, User target) { if (!AccessGuard.mayAdminister(actor, target)) throw AccessGuard.denied(); }
}
