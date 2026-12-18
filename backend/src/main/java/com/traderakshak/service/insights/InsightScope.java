package com.traderakshak.service.insights;

import com.traderakshak.entity.User;
import com.traderakshak.security.AccessGuard;
import com.traderakshak.security.PermissionService;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * Whose numbers an Application Insights viewer may see, decided on the server for every count, list,
 * export and detail. Every query filters users through {@link #users} (a condition over {@code u}) and
 * institutes through {@link #institutes} (a condition over an institute id column).
 *
 * <ul>
 *   <li>Super Admin, and an Admin with no institute list: everyone, every institute.</li>
 *   <li>Admin or Employee with an institute list (acl_user_institutes): the platform's own logins
 *       (Retail, Distributor, Employees, Admins) and the listed institutes. An Employee with no list
 *       sees only the platform's own logins.</li>
 *   <li>Institute Admin: their own institute's Institute Admins, Facilitators and Students.</li>
 *   <li>Facilitator: the students mapped to them today, in their own institute.</li>
 *   <li>Student, Retail, Distributor: nothing, whatever permission they are given.</li>
 * </ul>
 */
public record InsightScope(String role, String userSql, List<Object> userArgs, boolean allInstitutes,
                           List<Long> instituteIds, boolean platform, long viewerId) {

    public static final Set<String> INSTITUTE_ROLES = Set.of("INSTITUTE", "FACILITATOR", "STUDENT");
    public static final Set<String> NO_INSIGHTS = Set.of("STUDENT", "RETAIL", "DISTRIBUTOR");
    private static final String NOT_INSTITUTE = "u.role_code NOT IN ('INSTITUTE','FACILITATOR','STUDENT')";

    public static InsightScope of(User v, JdbcTemplate jdbc) {
        String role = PermissionService.roleOf(v);
        long me = v.getId();
        Long inst = v.getInstitutionId();
        switch (role) {
            case "SUPER_ADMIN" -> { return everyone(role, me); }
            case "ADMIN", "STAFF" -> {
                List<Long> list = jdbc.queryForList("SELECT institution_id FROM acl_user_institutes WHERE user_id = ?", Long.class, me);
                if (list.isEmpty() && "ADMIN".equals(role)) return everyone(role, me);
                if (list.isEmpty()) return new InsightScope(role, NOT_INSTITUTE, List.of(), false, List.of(), true, me);
                List<Object> args = new ArrayList<>(list);
                return new InsightScope(role, "(" + NOT_INSTITUTE + " OR u.institution_id IN (" + marks(list.size()) + "))", args, false, List.copyOf(list), true, me);
            }
            case "INSTITUTE" -> {
                if (inst == null) throw AccessGuard.denied();
                return new InsightScope(role, "(u.institution_id = ? AND u.role_code IN ('INSTITUTE','FACILITATOR','STUDENT'))", List.of(inst), false, List.of(inst), false, me);
            }
            case "FACILITATOR" -> {
                if (inst == null) throw AccessGuard.denied();
                return new InsightScope(role, "u.id IN (SELECT m.student_id FROM student_facilitator_mapping m JOIN users s ON s.id = m.student_id "
                    + "WHERE m.facilitator_id = ? AND s.institution_id = ?)", List.of(me, inst), false, List.of(), false, me);
            }
            default -> throw AccessGuard.denied();
        }
    }

    private static InsightScope everyone(String role, long me) { return new InsightScope(role, "TRUE", List.of(), true, List.of(), true, me); }

    static String marks(int n) { return String.join(",", Collections.nCopies(n, "?")); }

    /** A condition over an institute id column, e.g. {@code i.id} or {@code t.institute_id}; null ids are platform rows. */
    public String institutes(String column, List<Object> args) {
        if (allInstitutes) return "TRUE";
        if (instituteIds.isEmpty()) return platform ? column + " IS NULL" : "FALSE";
        args.addAll(instituteIds);
        return platform ? "(" + column + " IS NULL OR " + column + " IN (" + marks(instituteIds.size()) + "))"
                        : column + " IN (" + marks(instituteIds.size()) + ")";
    }

    /** Institute records proper (no platform rows): the Institutes risk segment. */
    public String instituteRows(String column, List<Object> args) {
        if (allInstitutes) return "TRUE";
        if (instituteIds.isEmpty()) return "FALSE";
        args.addAll(instituteIds);
        return column + " IN (" + marks(instituteIds.size()) + ")";
    }

    public String users(List<Object> args) { args.addAll(userArgs); return userSql; }
}
