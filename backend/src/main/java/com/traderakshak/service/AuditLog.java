package com.traderakshak.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.entity.User;
import com.traderakshak.security.PermissionService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * What administrators and institutes did, and who downloaded what. Rows can only be added: the
 * database refuses to change or delete one (V84).
 *
 * <p>Written in the caller's transaction, so an action and its record are saved together or not at all.
 */
@Service @RequiredArgsConstructor
public class AuditLog {

    /** Never stored, whatever a screen happens to send along. */
    private static final Pattern SECRET = Pattern.compile("(?i).*(password|secret|token|totp|\\bpin\\b|api_?key).*");
    public static final int PAGE = 50;

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    /** An action on one login. */
    public void user(User actor, String action, User target, Map<String, ?> detail) {
        record(actor, action, "USER", target == null ? null : target.getId(), target == null ? null : target.getName(),
            target == null ? null : target.getInstitutionId(), detail);
    }

    /** @param instituteId whose business it is; the actor's own institute when null. */
    public void record(User actor, String action, String targetType, Long targetId, String targetName, Long instituteId, Object detail) {
        try {
            jdbc.update("INSERT INTO audit_log(actor_id,actor_name,actor_role,action,target_type,target_id,target_name,institution_id,detail,ip) "
                    + "VALUES (?,?,?,?,?,?,?,?,CAST(? AS jsonb),?)",
                actor == null ? null : actor.getId(), actor == null ? null : actor.getName(),
                actor == null ? null : PermissionService.roleOf(actor), action, targetType, targetId, targetName,
                instituteId != null ? instituteId : actor == null ? null : actor.getInstitutionId(),
                detail == null ? null : json.writeValueAsString(withoutSecrets(detail)), address());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    static Object withoutSecrets(Object v) {
        if (v instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            m.forEach((k, x) -> { if (!SECRET.matcher(String.valueOf(k)).matches()) out.put(String.valueOf(k), withoutSecrets(x)); });
            return out;
        }
        if (v instanceof List<?> l) return l.stream().map(AuditLog::withoutSecrets).toList();
        return v;
    }

    private static String address() {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes a ? ip(a.getRequest()) : null;
    }

    public static String ip(HttpServletRequest r) { return r == null ? null : r.getRemoteAddr(); }

    // ── The screen ───────────────────────────────────────────────────────────

    public Map<String, Object> page(String from, String to, String action, String search, int page) {
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE TRUE");
        days(where, args, "x.at", from, to);
        if (action != null && !action.isBlank()) { where.append(" AND x.action=?"); args.add(action); }
        if (search != null && !search.isBlank()) {
            where.append(" AND (x.actor_name ILIKE ? OR x.target_name ILIKE ? OR x.action ILIKE ? OR i.name ILIKE ?)");
            for (int i = 0; i < 4; i++) args.add(like(search));
        }
        String tables = " FROM audit_log x LEFT JOIN institutions i ON i.id=x.institution_id LEFT JOIN acl_roles r ON r.code=x.actor_role" + where;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", jdbc.queryForObject("SELECT COUNT(*)" + tables, Long.class, args.toArray()));
        out.put("page_size", PAGE);
        args.add(PAGE);
        args.add((long) Math.max(0, page) * PAGE);
        out.put("rows", jdbc.queryForList("SELECT x.id,to_char(x.at AT TIME ZONE 'Asia/Kolkata','DD-Mon-YYYY HH24:MI:SS') AS at,"
            + "COALESCE(x.actor_name,'-') AS actor,COALESCE(r.label,x.actor_role,'-') AS role,x.action,COALESCE(x.target_type,'') AS target_type,"
            + "COALESCE(x.target_name,'') AS target,COALESCE(i.name,'') AS institute,COALESCE(x.detail::text,'') AS detail,COALESCE(x.ip,'') AS ip"
            + tables + " ORDER BY x.id DESC LIMIT ? OFFSET ?", args.toArray()));
        out.put("actions", jdbc.queryForList("SELECT DISTINCT action FROM audit_log ORDER BY action", String.class));
        return out;
    }

    /** Both days included, in Indian time. */
    static void days(StringBuilder where, List<Object> args, String column, String from, String to) {
        if (from != null && !from.isBlank()) { where.append(" AND ").append(column).append(" >= CAST(? AS date)::timestamp AT TIME ZONE 'Asia/Kolkata'"); args.add(day(from)); }
        if (to != null && !to.isBlank()) { where.append(" AND ").append(column).append(" < (CAST(? AS date)+1)::timestamp AT TIME ZONE 'Asia/Kolkata'"); args.add(day(to)); }
    }

    private static String day(String v) {
        try { return java.time.LocalDate.parse(v.trim()).toString(); }
        catch (Exception e) { throw new com.traderakshak.exception.TradeRakshakException("DATE-001", "Not a date: " + v); }
    }

    static String like(String v) { return "%" + v.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"; }
}
