package com.traderakshak.security;

import com.traderakshak.entity.User;
import org.springframework.security.access.AccessDeniedException;

import java.util.List;
import java.util.Set;

/**
 * Who may act on whom, in one place.
 *
 * <p><b>Operators</b> (super admin, platform admin, admin) run the platform and may see everyone's
 * records. An <b>institute admin</b> manages the people of their own institute and nothing else.
 * Everyone else manages only themselves. Before this, seniority alone decided, so a paid
 * subscriber could suspend a free-trial user, and an institute admin could make themselves super
 * admin.
 *
 * <p>Refusals never say whether the record exists, so numbers cannot be tried one by one.
 */
public final class AccessGuard {

    /** For hasAnyRole(...) in the URL rules. */
    public static final String[] OPERATORS = {"SUPER_ADMIN", "PLATFORM_ADMIN", "ADMIN"};
    public static final String[] ADMINS = {"SUPER_ADMIN", "PLATFORM_ADMIN", "ADMIN", "INSTITUTION_ADMIN"};

    /** What an institute admin may hand out: facilitators and learners, never an admin or staff role. */
    private static final Set<String> INSTITUTE_ROLES =
        Set.of("trainer", "level_1", "level_2", "level_3", "paid_subscriber", "free_trial", "user");
    private static final List<String> RANK = List.of("super_admin", "platform_admin", "admin", "institution_admin");

    private AccessGuard() {}

    public static boolean operator(User u) { return u != null && rank(u.getUserType()) < 3; }

    private static int rank(String type) {
        int i = RANK.indexOf(User.normalizeRole(type));
        return i < 0 ? RANK.size() : i;
    }

    /** May {@code actor} give someone this role? */
    public static boolean mayAssign(User actor, String role) {
        if (actor == null || User.normalizeRole(role).isEmpty()) return false;
        int mine = rank(actor.getUserType());
        if (mine == 0) return true;
        if (mine < 3) return rank(role) > mine;
        return mine == 3 && INSTITUTE_ROLES.contains(User.normalizeRole(role));
    }

    /** May {@code actor} see and change this account? Your own account is a separate question. */
    public static boolean mayAdminister(User actor, User target) {
        if (actor == null || target == null || !mayAssign(actor, target.getUserType())) return false;
        // The two role fields are kept in step, but the older one is still read in places.
        if (target.getRole() != null && rank(target.getRole()) < rank(target.getUserType()) && !mayAssign(actor, target.getRole())) return false;
        return operator(actor) || sameInstitute(actor, target.getInstitutionId());
    }

    public static boolean sameInstitute(User actor, Long institutionId) {
        return actor.getInstitutionId() != null && actor.getInstitutionId().equals(institutionId);
    }

    public static void requireOperator(User actor) { if (!operator(actor)) throw denied(); }

    /** A record belongs to its owner; operators may open it too. A record with no owner is the platform's. */
    public static boolean mayUse(User actor, Object ownerId) {
        if (actor == null) return false;
        if (ownerId instanceof Number n && actor.getId() != null && n.longValue() == actor.getId()) return true;
        return operator(actor);
    }

    public static void requireOwner(User actor, Object ownerId) { if (!mayUse(actor, ownerId)) throw denied(); }

    public static AccessDeniedException denied() { return new AccessDeniedException("Not available to this login."); }
}
