package com.traderakshak.controller;

import com.traderakshak.dto.response.ApiResponse;
import com.traderakshak.entity.User;
import com.traderakshak.util.DateUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The figures on the Home page (UI prototype, role dashboard). The scope comes from the account,
 * never from the browser: a platform administrator sees the platform, an institute administrator
 * their institute, anyone else nothing here (their Home shows their own paper trades instead).
 *
 * A figure that could not be read is sent as null with the reason, never as 0, so the page can say
 * "not available" rather than show a count nobody measured.
 */
@Slf4j
@RestController
@RequiredArgsConstructor
public class HomeController {

    /** Dates in users and institutions are stored as text; only an ISO date at the start is read. */
    private static final String ISO = "'^\\d{4}-\\d{2}-\\d{2}'";

    private final JdbcTemplate jdbc;

    @GetMapping("/home/summary")
    public ResponseEntity<ApiResponse<Map<String, Object>>> summary(@AuthenticationPrincipal User u) {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, String> missing = new LinkedHashMap<>();
        if (u == null) return ResponseEntity.ok(ApiResponse.ok(out));

        Integer inst = null;
        if (u.isAdmin()) {
            out.put("scope", "platform");
        } else if (u.isInstitutionAdmin() && u.getInstitutionId() != null) {
            out.put("scope", "institute");
            inst = u.getInstitutionId().intValue();
        } else {
            out.put("scope", "own");
            out.put("generatedAt", DateUtil.now());
            return ResponseEntity.ok(ApiResponse.ok(out));
        }

        // "AND (? IS NULL OR institution_id = ?)" keeps one parameterised query for both scopes.
        String in = " AND (CAST(? AS INTEGER) IS NULL OR institution_id = CAST(? AS INTEGER))";
        count(out, missing, "users", "SELECT COUNT(*) FROM users WHERE 1=1" + in, inst, inst);
        count(out, missing, "activeUsers", "SELECT COUNT(*) FROM users WHERE lower(status)='active'" + in, inst, inst);
        count(out, missing, "signedIn7d",
            "SELECT COUNT(DISTINCT la.user_id) FROM login_activity la JOIN users x ON x.id = la.user_id "
            + "WHERE la.success AND la.login_at >= now() - interval '7 days'"
            + " AND (CAST(? AS INTEGER) IS NULL OR x.institution_id = CAST(? AS INTEGER))", inst, inst);
        count(out, missing, "plansExpiring30d",
            "SELECT COUNT(*) FROM users WHERE plan_expiry ~ " + ISO
            + " AND CAST(substr(plan_expiry,1,10) AS DATE) BETWEEN CURRENT_DATE AND CURRENT_DATE + 30" + in, inst, inst);
        count(out, missing, "failedSignIns24h",
            "SELECT COUNT(*) FROM login_activity la LEFT JOIN users x ON x.id = la.user_id "
            + "WHERE NOT la.success AND la.login_at >= now() - interval '24 hours'"
            + " AND (CAST(? AS INTEGER) IS NULL OR x.institution_id = CAST(? AS INTEGER))", inst, inst);
        count(out, missing, "lockedAccounts",
            "SELECT COUNT(*) FROM users WHERE lockout_until ~ " + ISO
            + " AND CAST(lockout_until AS TIMESTAMP) > now()" + in, inst, inst);
        if (inst == null) {
            count(out, missing, "institutes", "SELECT COUNT(*) FROM institutions WHERE lower(coalesce(status,'active'))='active'");
            count(out, missing, "institutesExpiring30d",
                "SELECT COUNT(*) FROM institutions WHERE coalesce(subscription_expiry, plan_expiry) ~ " + ISO
                + " AND CAST(substr(coalesce(subscription_expiry, plan_expiry),1,10) AS DATE) BETWEEN CURRENT_DATE AND CURRENT_DATE + 30");
        }
        out.put("missing", missing);
        out.put("generatedAt", DateUtil.now());
        return ResponseEntity.ok(ApiResponse.ok(out));
    }

    private void count(Map<String, Object> out, Map<String, String> missing, String key, String sql, Object... args) {
        try {
            out.put(key, jdbc.queryForObject(sql, Long.class, args));
        } catch (Exception e) {
            log.warn("[Home] {} could not be counted: {}", key, e.getMessage());
            out.put(key, null);
            missing.put(key, "Could not be read");
        }
    }
}
