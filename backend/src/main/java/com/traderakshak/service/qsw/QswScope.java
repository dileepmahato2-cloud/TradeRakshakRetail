package com.traderakshak.service.qsw;

import com.traderakshak.entity.User;
import com.traderakshak.security.AccessGuard;
import com.traderakshak.security.PermissionService;
import com.traderakshak.service.AuditLog;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Whose Qualified Stocks records a login may see and change. Every list, search, page, export,
 * upload history and post history of the module filters through {@link #where}; every single record
 * through {@link #requireSee} / {@link #requireEdit}.
 *
 * <ul>
 *   <li>Student, Retail, Distributor: their own only, whatever permission they are given.</li>
 *   <li>Facilitator (with qs_others.view): their own, and the students mapped to them
 *       today in student_facilitator_mapping, of their own institute. Read live, so a student taken
 *       out of the group is out of sight on the next request.</li>
 *   <li>Institute Admin (with view_others): everyone of their own institute.</li>
 *   <li>Super Admin: everyone.</li>
 *   <li>Employee (STAFF, ADMIN) with view_others: the institutes in their list (acl_user_institutes);
 *       a STAFF login with no list sees only its own, an ADMIN with no list is not limited (V107).</li>
 * </ul>
 * Only the owner, the Super Admin and the Institute Admin of the record's institute may change or
 * delete a record; anyone else who may see it sees it read-only. A refusal never says whether the
 * record exists.
 */
@Component
@RequiredArgsConstructor
public class QswScope {

    public static final String VIEW_OTHERS = "qs_others.view";
    static final Set<String> OWN_ONLY = Set.of("STUDENT", "RETAIL", "DISTRIBUTOR");
    static final Set<String> INSTITUTE_ROLES = Set.of("INSTITUTE", "FACILITATOR", "STUDENT");

    private final JdbcTemplate jdbc;
    private final PermissionService permissions;
    private final AuditLog audit;

    /** A SQL condition over a table aliased {@code t} with owner_id and institute_id, and its arguments. */
    public record Where(String sql, List<Object> args, boolean onlyOwn) {}

    public Where where(User actor) { return where(actor, VIEW_OTHERS); }

    /** The same rule for another module, whose "view others" permission is {@code viewOthers} (the Chart uses chart_others.view). */
    public Where where(User actor, String viewOthers) {
        long me = actor.getId();
        String role = PermissionService.roleOf(actor);
        if ("SUPER_ADMIN".equals(role)) return new Where("TRUE", List.of(), false);
        if (OWN_ONLY.contains(role) || !permissions.can(actor, viewOthers)) return own(me);
        Long inst = actor.getInstitutionId();
        switch (role) {
            case "INSTITUTE" -> {
                if (inst == null) return own(me);
                return new Where("(t.owner_id = ? OR t.institute_id = ?)", List.of(me, inst), false);
            }
            case "FACILITATOR" -> {
                if (inst == null) return own(me);
                return new Where("(t.owner_id = ? OR (t.institute_id = ? AND t.owner_id IN (SELECT m.student_id FROM student_facilitator_mapping m "
                    + "JOIN users s ON s.id = m.student_id WHERE m.facilitator_id = ? AND s.institution_id = ?)))", List.of(me, inst, me, inst), false);
            }
            case "ADMIN", "STAFF" -> {
                List<Long> list = jdbc.queryForList("SELECT institution_id FROM acl_user_institutes WHERE user_id = ?", Long.class, me);
                if (list.isEmpty()) return "ADMIN".equals(role) ? new Where("TRUE", List.of(), false) : own(me);
                List<Object> args = new ArrayList<>(List.of(me));
                args.addAll(list);
                return new Where("(t.owner_id = ? OR t.institute_id IN (" + String.join(",", Collections.nCopies(list.size(), "?")) + "))", args, false);
            }
            default -> { return own(me); }
        }
    }

    private static Where own(long me) { return new Where("t.owner_id = ?", List.of(me), true); }

    public boolean maySee(User actor, long ownerId, Long instituteId) { return maySee(actor, ownerId, instituteId, VIEW_OTHERS); }

    public boolean maySee(User actor, long ownerId, Long instituteId, String viewOthers) {
        Where w = where(actor, viewOthers);
        List<Object> args = new ArrayList<>();
        args.add(ownerId);
        args.add(instituteId);
        args.addAll(w.args());
        Boolean ok = jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM (SELECT CAST(? AS BIGINT) AS owner_id, CAST(? AS BIGINT) AS institute_id) t WHERE "
            + w.sql() + ")", Boolean.class, args.toArray());
        return Boolean.TRUE.equals(ok);
    }

    public boolean mayEdit(User actor, long ownerId, Long instituteId) {
        if (actor.getId() != null && actor.getId() == ownerId) return true;
        String role = PermissionService.roleOf(actor);
        if ("SUPER_ADMIN".equals(role)) return true;
        return "INSTITUTE".equals(role) && instituteId != null && instituteId.equals(actor.getInstitutionId()) && maySee(actor, ownerId, instituteId);
    }

    public void requireSee(User actor, long ownerId, Long instituteId) { if (!maySee(actor, ownerId, instituteId)) throw notFound(); }

    public void requireEdit(User actor, long ownerId, Long instituteId) {
        if (!maySee(actor, ownerId, instituteId)) throw notFound();
        if (!mayEdit(actor, ownerId, instituteId))
            throw new IllegalStateException("You can view this read-only. Only the owner, the Super Admin and the Institute Admin of that institute can change it.");
    }

    public static RuntimeException notFound() { return AccessGuard.denied(); }

    /** The institute a new record of this owner belongs to: their institute for institute roles, none otherwise. */
    public Long instituteOf(long ownerId) {
        return jdbc.queryForList("SELECT CASE WHEN role_code IN ('INSTITUTE','FACILITATOR','STUDENT') THEN institution_id END "
            + "FROM users WHERE id = ?", Long.class, ownerId).stream().filter(Objects::nonNull).findFirst().orElse(null);
    }

    /** Suspended, locked or deleted logins cannot upload, run or send; checked against the table, not the session. */
    public void requireActive(long userId, String who) {
        Map<String, Object> u = jdbc.queryForList("SELECT status, deleted_at FROM users WHERE id = ?", userId).stream().findFirst().orElse(null);
        if (u == null || u.get("deleted_at") != null || !"active".equalsIgnoreCase(String.valueOf(u.get("status"))))
            throw new IllegalStateException(who + " account is suspended, locked or deleted, so this cannot be done.");
    }

    // ── Audit: opening someone else's data ───────────────────────────────────────

    private final Map<String, Long> lastLogged = new ConcurrentHashMap<>();

    /** Written once per viewer, owner and kind of record every 10 minutes, so paging does not flood the log. */
    public void logView(User actor, long ownerId, Long instituteId, String what, Long recordId) {
        if (actor.getId() != null && actor.getId() == ownerId) return;
        String key = actor.getId() + ":" + ownerId + ":" + what + ":" + recordId;
        long now = System.currentTimeMillis();
        Long before = lastLogged.put(key, now);
        if (before != null && now - before < 600_000) return;
        audit.record(actor, "QS_VIEW_OTHERS_DATA", "qualified_stocks", recordId, what, instituteId,
            Map.of("owner_id", ownerId, "what", what));
    }
}
