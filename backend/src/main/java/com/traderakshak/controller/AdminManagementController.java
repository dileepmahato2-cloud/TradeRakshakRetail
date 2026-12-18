package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.exception.TradeRakshakException;
import com.traderakshak.security.AccessGuard;
import com.traderakshak.service.AuditLog;
import com.traderakshak.service.UserAccessService;
import com.traderakshak.util.DateUtil;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@RestController
@RequestMapping("/admin/management")
public class AdminManagementController {
    @PersistenceContext
    private EntityManager em;
    private final PasswordEncoder passwordEncoder;
    private final AuditLog auditLog;
    private final UserAccessService access;

    public AdminManagementController(PasswordEncoder passwordEncoder, AuditLog auditLog, UserAccessService access) {
        this.access = access;
        this.passwordEncoder = passwordEncoder;
        this.auditLog = auditLog;
    }

    /**
     * Limits a read to what this login may manage: everyone for an operator, one institute
     * otherwise. Only ever a number, so it is safe inside the statement; -1 matches nothing.
     */
    /** The rows this login may see: everything for operators, otherwise one institute. Pair it with scopeArgs(actor). */
    private static String scope(User actor, String column) {
        if (AccessGuard.operator(actor)) return "1=1";
        return column + "=?";
    }

    /** The value for scope()'s ?, as a parameter: never part of the SQL text. */
    private static Object[] scopeArgs(User actor) {
        if (AccessGuard.operator(actor)) return new Object[0];
        return new Object[] { actor == null || actor.getInstitutionId() == null ? -1L : actor.getInstitutionId() };
    }

    @GetMapping("/users/dashboard")
    public ResponseEntity<ApiResponse<Map<String, Object>>> usersDashboard(@AuthenticationPrincipal User actor) {
        Map<String, Object> data = new LinkedHashMap<>();
        String mine = scope(actor, "institution_id");
        data.put("summary", Map.of(
            "totalUsers", count("SELECT COUNT(*) FROM users WHERE " + mine, scopeArgs(actor)),
            "activeUsers", count("SELECT COUNT(*) FROM users WHERE status='active' AND " + mine, scopeArgs(actor)),
            "inactiveUsers", count("SELECT COUNT(*) FROM users WHERE status<>'active' AND " + mine, scopeArgs(actor)),
            "realTradingEnabled", count("SELECT COUNT(*) FROM user_trading_permissions WHERE real_trading_enabled=1 AND " + mine, scopeArgs(actor))
        ));
        data.put("users", users(actor));
        data.put("institutions", listBound("SELECT id,name,status FROM institutions WHERE " + scope(actor, "id") + " ORDER BY name LIMIT 200", scopeArgs(actor), "id", "name", "status"));
        data.put("brokers", listBound("SELECT id,broker_label,broker_name FROM broker_credentials WHERE " + mine + " ORDER BY broker_label LIMIT 200", scopeArgs(actor), "id", "label", "name"));
        data.put("roles", List.of("super_admin", "platform_admin", "admin", "institution_admin", "trainer", "user", "level_1", "level_2", "level_3", "paid_subscriber", "free_trial")
            .stream().filter(r -> AccessGuard.mayAssign(actor, r)).toList());
        data.put("plans", List.of("Free Trial", "Starter", "Pro", "Elite", "Institutional"));
        data.put("segments", List.of("EQ-INT", "EQ-SWG", "EQ-POS", "FUT", "OPT-CE", "OPT-PE", "IDX"));
        data.put("audit", auditRows(actor));
        return ResponseEntity.ok(ApiResponse.ok(data));
    }

    @PostMapping("/users")
    @Transactional
    public ResponseEntity<ApiResponse<Map<String, Object>>> saveUser(@RequestBody Map<String, Object> req,
                                                                     @AuthenticationPrincipal User actor) {
        String message = save(req, actor);
        return ResponseEntity.ok(ApiResponse.ok(message, Map.of("users", users(actor))));
    }

    /** Creates or updates one user and returns what to tell the admin. Every check comes before the first write. */
    private String save(Map<String, Object> req, User actor) {
        Long id = lng(req.get("id"));
        String email = text(req.get("email")).toLowerCase(Locale.ROOT);
        String name = text(req.get("name"));
        if (name.isBlank() || email.isBlank()) throw new TradeRakshakException("USER-REQUIRED", "Name and email are required.");
        String wantedRole = User.normalizeRole(text(req.get("role")));
        return id == null ? create(req, actor, name, email, wantedRole.isBlank() ? "user" : wantedRole)
                          : update(id, req, actor, name, email, wantedRole);
    }

    private String create(Map<String, Object> req, User actor, String name, String email, String role) {
        access.requireAssignable(actor, role);
        if (count("SELECT COUNT(*) FROM users WHERE LOWER(email)=LOWER(?)", email) > 0)
            throw new TradeRakshakException("USR-002", "Email already registered: " + email);
        Long institutionId = access.instituteFor(actor, lng(req.get("institutionId")), 1L);
        String typed = text(req.get("password"));
        String password = typed.isBlank() ? UserAccessService.temporaryPassword() : UserAccessService.checkPassword(typed);
        String segments = joinList(req.get("segments"));
        String trUserId = "TR-" + DateUtil.today().replace("-", "") + "-" + (count("SELECT COALESCE(MAX(id),0) FROM users") + 1);
        em.createNativeQuery("INSERT INTO users(tr_user_id,institution_id,name,email,password,role,user_type,level,plan,segments,status,mobile,otp_enabled,plan_expiry,created_by,created_at,updated_at,must_change_password) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,TRUE)")
            .setParameter(1, trUserId)
            .setParameter(2, institutionId)
            .setParameter(3, name)
            .setParameter(4, email)
            .setParameter(5, passwordEncoder.encode(password))
            .setParameter(6, role)
            .setParameter(7, role)
            .setParameter(8, textOr(req.get("level"), "level_1"))
            .setParameter(9, textOr(req.get("plan"), "Free Trial"))
            .setParameter(10, segments.isBlank() ? "EQ-INT,EQ-SWG" : segments)
            .setParameter(11, textOr(req.get("status"), "active"))
            .setParameter(12, text(req.get("mobile")))
            .setParameter(13, bool(req.get("otpEnabled")) ? 1 : 0)
            .setParameter(14, text(req.get("planExpiry")))
            .setParameter(15, actor.getId())
            .setParameter(16, DateUtil.now())
            .setParameter(17, DateUtil.now())
            .executeUpdate();
        Long createdId = lng(single("SELECT id FROM users WHERE email=?", email));
        saveTradingPermission(createdId, institutionId, req, actor);
        audit(actor, createdId, "USER_CREATED", req);
        return typed.isBlank() ? "User created. Temporary password (shown once): " + password : "User created.";
    }

    private static final List<String> TRADING_FIELDS =
        List.of("paperTrading", "realTrading", "maxOrderValue", "maxDailyOrderValue", "brokerIds");

    /** A field the screen did not send keeps its value; it used to be reset to a default. */
    private String update(Long id, Map<String, Object> req, User actor, String name, String email, String wantedRole) {
        User target = access.require(actor, id);
        String role = wantedRole.isBlank() ? User.normalizeRole(target.getUserType()) : wantedRole;
        access.requireAssignable(actor, role);
        String status = textOr(req.get("status"), target.getStatus());
        access.requireSafeChange(actor, target, role, status);
        if (count("SELECT COUNT(*) FROM users WHERE id<>? AND LOWER(email)=LOWER(?)", id, email) > 0)
            throw new TradeRakshakException("USR-002", "Email already registered: " + email);
        Long institutionId = access.instituteFor(actor, lng(req.get("institutionId")), target.getInstitutionId());
        em.createNativeQuery("UPDATE users SET institution_id=?,name=?,email=?,role=?,user_type=?,level=?,plan=?,segments=?,status=?,mobile=?,otp_enabled=?,plan_expiry=?,updated_at=? WHERE id=?")
            .setParameter(1, institutionId)
            .setParameter(2, name)
            .setParameter(3, email)
            .setParameter(4, role)
            .setParameter(5, role)
            .setParameter(6, textOr(req.get("level"), textOr(target.getLevel(), "level_1")))
            .setParameter(7, textOr(req.get("plan"), textOr(target.getPlan(), "Free Trial")))
            .setParameter(8, textOr(joinList(req.get("segments")), textOr(target.getSegments(), "EQ-INT,EQ-SWG")))
            .setParameter(9, status)
            .setParameter(10, text(req.containsKey("mobile") ? req.get("mobile") : target.getMobile()))
            .setParameter(11, req.containsKey("otpEnabled") ? (bool(req.get("otpEnabled")) ? 1 : 0) : target.getOtpEnabled())
            .setParameter(12, text(req.containsKey("planExpiry") ? req.get("planExpiry") : target.getPlanExpiry()))
            .setParameter(13, DateUtil.now())
            .setParameter(14, id)
            .executeUpdate();
        // Only when the form carried them: an ordinary edit used to switch real trading off.
        if (TRADING_FIELDS.stream().anyMatch(req::containsKey)) saveTradingPermission(id, institutionId, req, actor);
        audit(actor, id, "USER_UPDATED", req);
        return "User updated.";
    }

    @PutMapping("/users/{id}/status")
    @Transactional
    public ResponseEntity<ApiResponse<Map<String, Object>>> updateUserStatus(@PathVariable Long id,
                                                                             @RequestBody Map<String, Object> req,
                                                                             @AuthenticationPrincipal User actor) {
        String status = textOr(req.get("status"), "inactive").toLowerCase(Locale.ROOT);
        access.requireSafeChange(actor, access.require(actor, id), null, status);
        em.createNativeQuery("UPDATE users SET status=?,updated_at=? WHERE id=?")
            .setParameter(1, status).setParameter(2, DateUtil.now()).setParameter(3, id).executeUpdate();
        audit(actor, id, "USER_STATUS_" + status.toUpperCase(Locale.ROOT), req);
        return ResponseEntity.ok(ApiResponse.ok("User status updated.", Map.of("users", users(actor))));
    }

    @PostMapping("/users/{id}/reset-password")
    @Transactional
    public ResponseEntity<ApiResponse<Map<String, Object>>> resetPassword(@PathVariable Long id,
                                                                          @RequestBody Map<String, Object> req,
                                                                          @AuthenticationPrincipal User actor) {
        access.require(actor, id);
        String typed = text(req.get("password"));
        String password = typed.isBlank() ? UserAccessService.temporaryPassword() : UserAccessService.checkPassword(typed);
        em.createNativeQuery("UPDATE users SET password=?,must_change_password=(id<>?),failed_login_count=0,lockout_until=NULL,updated_at=? WHERE id=?")
            .setParameter(1, passwordEncoder.encode(password)).setParameter(2, actor.getId()).setParameter(3, DateUtil.now()).setParameter(4, id).executeUpdate();
        audit(actor, id, "PASSWORD_RESET", Map.of("temporaryPasswordSet", true));
        return ResponseEntity.ok(ApiResponse.ok("Password reset completed."
            + (typed.isBlank() ? " Temporary password (shown once): " + password : ""), Map.of("users", users(actor))));
    }

    @PostMapping(value = "/users/bulk", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Transactional
    public ResponseEntity<ApiResponse<Map<String, Object>>> bulkUpload(@RequestParam("file") MultipartFile file,
                                                                       @AuthenticationPrincipal User actor) throws Exception {
        String csv = new String(file.getBytes(), StandardCharsets.UTF_8).replace("﻿", "");
        int imported = 0, row = 0;
        List<String> skipped = new ArrayList<>();
        for (String line : csv.split("\\R")) {
            row++;
            if (line.toLowerCase(Locale.ROOT).startsWith("name,email") || line.isBlank()) continue;
            String[] p = line.split(",", -1);
            Map<String, Object> req = new LinkedHashMap<>();
            req.put("name", p[0].trim());
            req.put("email", p.length > 1 ? p[1].trim() : "");
            req.put("mobile", p.length > 2 ? p[2].trim() : "");
            req.put("role", p.length > 3 ? p[3].trim() : "user");
            req.put("level", p.length > 4 ? p[4].trim() : "level_1");
            req.put("plan", p.length > 5 ? p[5].trim() : "Free Trial");
            req.put("status", p.length > 6 ? p[6].trim() : "active");
            req.put("segments", p.length > 7 ? p[7].trim() : "EQ-INT,EQ-SWG");
            req.put("password", p.length > 8 ? p[8].trim() : "");
            try {
                // A blank password used to become one shared default, the same for everybody.
                if (text(req.get("password")).isBlank()) throw new TradeRakshakException("USR-010", "password is missing");
                save(req, actor);
                imported++;
            } catch (TradeRakshakException e) {
                skipped.add("row " + row + ": " + e.getMessage());
            }
        }
        audit(actor, null, "USER_BULK_UPLOAD", Map.of("imported", imported, "skipped", skipped.size(), "file", textOr(file.getOriginalFilename(), "")));
        String message = imported + " users created." + (skipped.isEmpty() ? ""
            : " " + skipped.size() + " skipped:\n" + String.join("\n", skipped.stream().limit(20).toList()));
        return ResponseEntity.ok(ApiResponse.ok(message, Map.of("users", users(actor), "imported", imported, "skipped", skipped)));
    }

    @GetMapping("/users/template")
    public ResponseEntity<byte[]> userTemplate() {
        return csv("user_bulk_template.csv", "name,email,mobile,role,level,plan,status,segments,password\n");
    }

    @GetMapping("/users/download")
    public ResponseEntity<byte[]> usersDownload(@AuthenticationPrincipal User actor) {
        StringBuilder sb = new StringBuilder("tr_user_id,name,email,mobile,role,level,plan,status,plan_expiry,segments,institution_id,last_login,login_count\n");
        for (Map<String, Object> u : users(actor)) {
            sb.append(csv(u.get("trUserId"))).append(',').append(csv(u.get("name"))).append(',').append(csv(u.get("email"))).append(',')
                .append(csv(u.get("mobile"))).append(',').append(csv(u.get("role"))).append(',').append(csv(u.get("level"))).append(',')
                .append(csv(u.get("plan"))).append(',').append(csv(u.get("status"))).append(',').append(csv(u.get("planExpiry"))).append(',')
                .append(csv(u.get("segments"))).append(',').append(csv(u.get("institutionId"))).append(',').append(csv(u.get("lastLogin"))).append(',')
                .append(csv(u.get("loginCount"))).append('\n');
        }
        return csv("users_download.csv", sb.toString());
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> users(User actor) {
        List<Object[]> rows = bound(
            "SELECT u.id,u.tr_user_id,u.name,u.email,u.mobile,u.role,u.user_type,u.level,u.plan,u.status,u.plan_expiry,u.segments,u.institution_id,COALESCE(i.name,''),u.last_login,u.login_count,COALESCE(tp.paper_trading_enabled,1),COALESCE(tp.real_trading_enabled,0),COALESCE(tp.max_order_value,0) " +
            "FROM users u LEFT JOIN institutions i ON i.id=u.institution_id LEFT JOIN user_trading_permissions tp ON tp.user_id=u.id WHERE " + scope(actor, "u.institution_id") + " ORDER BY u.id DESC LIMIT 500", scopeArgs(actor))
            .getResultList();
        List<Map<String, Object>> list = new ArrayList<>();
        for (Object[] r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            String[] keys = {"id", "trUserId", "name", "email", "mobile", "role", "userType", "level", "plan", "status", "planExpiry", "segments", "institutionId", "institutionName", "lastLogin", "loginCount", "paperTrading", "realTrading", "maxOrderValue"};
            for (int i = 0; i < keys.length; i++) m.put(keys[i], r[i]);
            list.add(m);
        }
        return list;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> list(String sql, String... keys) { return listBound(sql, new Object[0], keys); }

    private List<Map<String, Object>> listBound(String sql, Object[] params, String... keys) {
        List<Object[]> rows = bound(sql, params).getResultList();
        List<Map<String, Object>> list = new ArrayList<>();
        for (Object[] r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (int i = 0; i < keys.length && i < r.length; i++) m.put(keys[i], r[i]);
            list.add(m);
        }
        return list;
    }

    private List<Map<String, Object>> simpleList(String sql, String... keys) { return list(sql, keys); }

    private List<Map<String, Object>> auditRows(User actor) {
        return listBound("SELECT action,COALESCE(CAST(detail AS text),''),to_char(at AT TIME ZONE 'Asia/Kolkata','YYYY-MM-DD HH24:MI:SS') FROM audit_log "
            + "WHERE target_type='USER' AND " + scope(actor, "institution_id") + " ORDER BY id DESC LIMIT 50", scopeArgs(actor), "activityType", "details", "createdAt");
    }

    private void saveTradingPermission(Long userId, Long institutionId, Map<String, Object> req, User actor) {
        if (userId == null) return;
        // Real trading is for company logins only (Super Admin, Admin, Employee); other logins paper trade.
        if (bool(req.get("realTrading"))) {
            Object role = em.createNativeQuery("SELECT role_code FROM users WHERE id = ?1").setParameter(1, userId).getResultList().stream().findFirst().orElse(null);
            if (role == null || !com.traderakshak.security.PermissionService.realTradingRole(String.valueOf(role)))
                throw new TradeRakshakException("TRADE-COMPANY-ONLY", "Real trading is for company logins only (Super Admin, Admin, Employee). This login keeps paper trading.");
        }
        int updated = em.createNativeQuery("UPDATE user_trading_permissions SET institution_id=?,paper_trading_enabled=?,real_trading_enabled=?,max_order_value=?,max_daily_order_value=?,allowed_segments=?,broker_ids=?,updated_by=?,updated_at=? WHERE user_id=?")
            .setParameter(1, institutionId).setParameter(2, bool(req.get("paperTrading")) ? 1 : 0).setParameter(3, bool(req.get("realTrading")) ? 1 : 0)
            .setParameter(4, dbl(req.get("maxOrderValue"), 0)).setParameter(5, dbl(req.get("maxDailyOrderValue"), 0))
            .setParameter(6, joinList(req.get("segments"))).setParameter(7, joinList(req.get("brokerIds")))
            .setParameter(8, actor == null ? null : actor.getId()).setParameter(9, DateUtil.now()).setParameter(10, userId).executeUpdate();
        if (updated == 0) {
            em.createNativeQuery("INSERT INTO user_trading_permissions(user_id,institution_id,paper_trading_enabled,real_trading_enabled,max_order_value,max_daily_order_value,allowed_segments,broker_ids,updated_by,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?)")
                .setParameter(1, userId).setParameter(2, institutionId).setParameter(3, bool(req.get("paperTrading")) ? 1 : 0).setParameter(4, bool(req.get("realTrading")) ? 1 : 0)
                .setParameter(5, dbl(req.get("maxOrderValue"), 0)).setParameter(6, dbl(req.get("maxDailyOrderValue"), 0)).setParameter(7, joinList(req.get("segments")))
                .setParameter(8, joinList(req.get("brokerIds"))).setParameter(9, actor == null ? null : actor.getId()).setParameter(10, DateUtil.now()).executeUpdate();
        }
    }

    private void audit(User actor, Long targetUserId, String type, Object details) {
        Object[] t = targetUserId == null ? null : (Object[]) single("SELECT name,institution_id FROM users WHERE id=?", targetUserId);
        auditLog.record(actor, type, "USER", targetUserId, t == null ? null : String.valueOf(t[0]), t == null ? null : lng(t[1]), details);
    }

    private ResponseEntity<byte[]> csv(String fileName, String content) {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType("text/csv"));
        headers.setContentDisposition(ContentDisposition.attachment().filename(fileName).build());
        return ResponseEntity.ok().headers(headers).body(bytes);
    }

    private String csv(Object value) {
        String s = value == null ? "" : String.valueOf(value);
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }

    /** Binds each value to the next ? in order; values never become part of the SQL text. */
    private jakarta.persistence.Query bound(String sql, Object... params) {
        jakarta.persistence.Query q = em.createNativeQuery(sql);
        for (int i = 0; i < params.length; i++) q.setParameter(i + 1, params[i]);
        return q;
    }
    private long count(String sql, Object... params) {
        try { Object r = bound(sql, params).getSingleResult(); return r == null ? 0 : ((Number) r).longValue(); } catch (Exception e) { return 0; }
    }
    private Object single(String sql, Object... params) { try { return bound(sql, params).getSingleResult(); } catch (Exception e) { return null; } }
    private String text(Object v) { return v == null ? "" : String.valueOf(v).trim(); }
    private String textOr(Object v, String fallback) { String s = text(v); return s.isBlank() ? fallback : s; }
    private boolean bool(Object v) { return Boolean.TRUE.equals(v) || "true".equalsIgnoreCase(String.valueOf(v)) || "1".equals(String.valueOf(v)); }
    private int integer(Object v, int fallback) { try { return v == null || text(v).isBlank() ? fallback : ((Number) (v instanceof Number ? v : Double.parseDouble(String.valueOf(v)))).intValue(); } catch (Exception e) { return fallback; } }
    private double dbl(Object v, double fallback) { try { return v == null || text(v).isBlank() ? fallback : Double.parseDouble(String.valueOf(v)); } catch (Exception e) { return fallback; } }
    private Long lng(Object v) { try { return v == null || text(v).isBlank() ? null : Long.parseLong(text(v)); } catch (Exception e) { return null; } }
    private String escSql(String s) { return s == null ? "" : s.replace("'", "''"); }
    private String joinList(Object value) {
        if (value instanceof List<?> l) {
            List<String> parts = new ArrayList<>();
            for (Object o : l) if (!text(o).isBlank()) parts.add(text(o));
            return String.join(",", parts);
        }
        return text(value);
    }
}
