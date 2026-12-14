package com.traderakshak.service;

import com.traderakshak.entity.User;
import com.traderakshak.security.AccessGuard;
import com.traderakshak.security.PermissionService;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The Login Activity screen. Each login sees only the people it answers for. */
@Service @RequiredArgsConstructor
public class LoginActivityService {

    private final JdbcTemplate jdbc;

    /** A session counts as open when it was used within this many minutes, the life of one token. */
    private static final int ACTIVE_MINUTES = 30;

    private static final String STATE = "CASE WHEN NOT x.success THEN 'REFUSED' WHEN x.logout_at IS NOT NULL THEN 'SIGNED_OUT' "
        + "WHEN x.token_version IS DISTINCT FROM u.token_version THEN 'ENDED' "
        + "WHEN x.last_active_at > now() - interval '" + ACTIVE_MINUTES + " minutes' THEN 'ACTIVE' ELSE 'EXPIRED' END";

    public Map<String, Object> page(User actor, String from, String to, String result, String search, int page) {
        boolean all = AccessGuard.operator(actor);
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE ").append(scope(actor, args));
        AuditLog.days(where, args, "x.login_at", from, to);
        if ("success".equals(result)) where.append(" AND x.success");
        else if ("refused".equals(result)) where.append(" AND NOT x.success");
        else if ("active".equals(result)) where.append(" AND ").append(STATE).append("='ACTIVE'");
        if (search != null && !search.isBlank()) {
            where.append(" AND (x.login_name ILIKE ? OR u.name ILIKE ? OR u.email ILIKE ? OR u.username ILIKE ? OR x.ip ILIKE ?)");
            for (int i = 0; i < 5; i++) args.add(AuditLog.like(search));
        }
        String tables = " FROM login_activity x LEFT JOIN users u ON u.id=x.user_id LEFT JOIN institutions i ON i.id=u.institution_id "
            + "LEFT JOIN acl_roles r ON r.code=u.role_code" + where;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", jdbc.queryForObject("SELECT COUNT(*)" + tables, Long.class, args.toArray()));
        out.put("page_size", AuditLog.PAGE);
        args.add(AuditLog.PAGE);
        args.add((long) Math.max(0, page) * AuditLog.PAGE);
        String time = "to_char(%s AT TIME ZONE 'Asia/Kolkata','DD-Mon-YYYY HH24:MI:SS') AS %s,";
        out.put("rows", jdbc.queryForList("SELECT x.id," + time.formatted("x.login_at", "login_at") + time.formatted("x.last_active_at", "last_active_at")
            + time.formatted("x.logout_at", "logout_at") + "COALESCE(u.name,'') AS name,COALESCE(u.username,'') AS username,COALESCE(u.email,'') AS email,"
            + "COALESCE(r.label,'') AS role," + (all ? "COALESCE(i.name,'') AS institute," : "")
            + "x.login_name," + STATE + " AS state,COALESCE(x.reason,'') AS reason,COALESCE(x.ip,'') AS ip,COALESCE(x.device,'') AS device"
            + tables + " ORDER BY x.id DESC LIMIT ? OFFSET ?", args.toArray()));
        out.put("all", all);
        return out;
    }

    /** Administrators: everyone, also names that belong to nobody. An institute: its own people. A facilitator: the students assigned to them. Others: themselves. */
    static String scope(User actor, List<Object> args) {
        if (AccessGuard.operator(actor)) return "TRUE";
        if (actor.isInstitutionAdmin()) {
            args.add(actor.getInstitutionId() == null ? -1L : actor.getInstitutionId());
            args.add(actor.getId());
            return "u.institution_id=? AND (u.role_code IN ('FACILITATOR','STUDENT') OR u.id=?)";
        }
        args.add(actor.getId());
        if (PermissionService.FACILITATOR.equals(PermissionService.roleOf(actor))) {
            args.add(actor.getId());
            return "(u.id=? OR u.id IN (SELECT student_id FROM student_facilitator_mapping WHERE facilitator_id=?))";
        }
        return "u.id=?";
    }
}
