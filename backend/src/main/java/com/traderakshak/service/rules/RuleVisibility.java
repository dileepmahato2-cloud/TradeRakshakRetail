package com.traderakshak.service.rules;

import com.traderakshak.entity.User;
import com.traderakshak.security.PermissionService;
import com.traderakshak.service.chart.ChartService;
import com.traderakshak.service.qsw.QswScope;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * Who sees a saved strategy or a condition marker, decided on the server from the account.
 *
 * <ul>
 *   <li>Everyone sees their own, and what was shared with them (read-only).</li>
 *   <li>Shared "institute": everyone in the owner's institute. Shared "students": the owner's mapped
 *       students, read live from student_facilitator_mapping, of the same institute.</li>
 *   <li>Others' records beyond that follow {@link QswScope} with chart_others.view: a facilitator their
 *       mapped students', an Institute Admin their institute's, an employee the institutes assigned to
 *       them, the Super Admin all. These are read-only except for the owner, the Super Admin and the
 *       Institute Admin of that institute.</li>
 * </ul>
 * A record this login may not see answers "not found", the same as one that does not exist.
 */
@Component
@RequiredArgsConstructor
public class RuleVisibility {

    public static final List<String> SHARES = List.of("none", "students", "institute");

    private final JdbcTemplate jdbc;
    private final QswScope scope;

    /** A SQL condition over alias {@code t} (owner_id, institute_id, shared): shared with this login by someone else. */
    public QswScope.Where sharedWithMe(User u) {
        // the institute of an institute role only: a retail login's institution_id default must not open institute shares
        Long inst = scope.instituteOf(u.getId());
        if (inst == null) return new QswScope.Where("FALSE", List.of(), true);
        return new QswScope.Where("(t.owner_id <> ? AND t.institute_id = ? AND (t.shared = 'institute' OR (t.shared = 'students' AND t.owner_id IN "
            + "(SELECT m.facilitator_id FROM student_facilitator_mapping m WHERE m.student_id = ?))))", List.of(u.getId(), inst, u.getId()), true);
    }

    public boolean sharedWith(User u, long ownerId, Long instituteId, String shared) {
        Long mine = scope.instituteOf(u.getId());
        if (mine == null || instituteId == null || !instituteId.equals(mine) || ownerId == u.getId()) return false;
        if ("institute".equals(shared)) return true;
        if (!"students".equals(shared)) return false;
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM student_facilitator_mapping WHERE facilitator_id = ? AND student_id = ?", Integer.class, ownerId, u.getId());
        return n != null && n > 0;
    }

    /** Own, shared with this login, or in its scope of others' records. */
    public boolean maySee(User u, long ownerId, Long instituteId, String shared) {
        return ownerId == u.getId() || sharedWith(u, ownerId, instituteId, shared) || scope.maySee(u, ownerId, instituteId, ChartService.VIEW_OTHERS);
    }

    public void requireSee(User u, long ownerId, Long instituteId, String shared) {
        if (!maySee(u, ownerId, instituteId, shared)) throw QswScope.notFound();
    }

    /** Only the owner, the Super Admin and the Institute Admin of that institute change a record. */
    public void requireEdit(User u, long ownerId, Long instituteId, String shared) {
        requireSee(u, ownerId, instituteId, shared);
        if (!scope.mayEdit(u, ownerId, instituteId))
            throw new IllegalStateException("You can view this read-only. Only the owner, the Super Admin and the Institute Admin of that institute can change it.");
    }

    /** Others' records this login may list (owner param), checked and audited by the caller. */
    public QswScope.Where others(User u) { return scope.where(u, ChartService.VIEW_OTHERS); }

    public Long instituteOf(long ownerId) { return scope.instituteOf(ownerId); }

    /**
     * Whom a record may be shared with. "students" is for a facilitator (their mapped students);
     * "institute" needs an institute. Retail and Distributor logins have no institute to share with.
     */
    public void checkShare(User u, String shared, Long instituteId) {
        if (!SHARES.contains(shared)) throw new IllegalArgumentException("Share with: none, your students or your institute.");
        if ("none".equals(shared)) return;
        if (instituteId == null) throw new IllegalArgumentException("This login has no institute, so there is nobody to share with.");
        if ("students".equals(shared) && !"FACILITATOR".equals(PermissionService.roleOf(u)))
            throw new IllegalArgumentException("Only a facilitator shares with their mapped students.");
    }

    public String ownerName(long ownerId) {
        return jdbc.queryForList("SELECT COALESCE(NULLIF(name, ''), email) FROM users WHERE id = ?", String.class, ownerId).stream().findFirst().orElse("");
    }
}
