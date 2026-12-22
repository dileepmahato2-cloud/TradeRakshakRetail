package com.traderakshak.security;

import com.traderakshak.entity.User;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

import java.util.List;

/**
 * Asks {@link PermissionService} before any of our controllers runs. Runs after the sign-in check
 * and the URL rules in SecurityConfig, which keep refusing on their own in either mode.
 *
 * <p>Compares the address the controller declares, not the one typed, so no spelling of a URL can
 * reach a controller under another rule.
 *
 * <p>A login whose password is due for a change gets no further than changing it, in either mode.
 */
@Component @RequiredArgsConstructor
public class PermissionInterceptor implements HandlerInterceptor {

    private final EndpointRules rules;
    private final PermissionService permissions;
    /** Optional so that test slices without the database still build the interceptor. */
    private final org.springframework.beans.factory.ObjectProvider<com.traderakshak.service.TwoFactorService> twoFactor;

    /** While two-factor is ENFORCEd and an admin has not set it up, only these answer. */
    static final List<String> MFA_SETUP_OPEN = List.of("/api/auth/", "/api/security/two-factor", "/api/access/me", "/api/users/me",
        "/api/tracker/data-lag", "/api/sync/status", "/api/broker/list", "/api/user-hierarchy/my-permissions");

    /**
     * Refused also while the check is only watching. Watching is there so that nobody suddenly loses what
     * they already use; these came with the roles, so nobody uses them yet, and they hold other people's accounts.
     */
    private static final List<String> NEW_WITH_ROLES = List.of("/api/institute/", "/api/institutes", "/api/facilitator/",
        "/api/qualified-stocks", "/api/login-activity", "/api/audit-log", "/api/access/", "/api/sb/",
        "/api/v1/", "/api/stock-picks", "/api/admin/market-data/", "/api/admin/uploads/", "/api/admin/sectors/", "/api/admin/levels/");

    static boolean ours(HandlerMethod h) { return h.getBeanType().getName().startsWith("com.traderakshak."); }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        // A live stream comes back here when it ends; it was checked when it started.
        if (request.getDispatcherType() != DispatcherType.REQUEST) return true;
        if (!(handler instanceof HandlerMethod h) || !ours(h)) return true;
        String method = request.getMethod().equals("HEAD") ? "GET" : request.getMethod();
        String address = String.valueOf(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE));
        EndpointRules.Rule rule = rules.find(method, address).orElse(null);
        if (rule != null && rule.open()) return true;
        Authentication who = SecurityContextHolder.getContext().getAuthentication();
        if (who == null || !(who.getPrincipal() instanceof User user)) throw AccessGuard.denied();
        com.traderakshak.service.TwoFactorService tf = twoFactor == null ? null : twoFactor.getIfAvailable();
        if (tf != null && MFA_SETUP_OPEN.stream().noneMatch(address::startsWith) && tf.blocking(user))
            throw new org.springframework.security.access.AccessDeniedException("Set up two-factor sign-in first (MFA-SETUP).");
        boolean ok = rule == null ? AccessGuard.operator(user) : permissions.allows(user, rule);
        if (!ok) permissions.refuse(user, method, address, rule == null ? "(no rule)" : rule.text(), NEW_WITH_ROLES.stream().anyMatch(address::startsWith));
        return true;
    }
}
