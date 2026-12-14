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
import java.util.Set;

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

    private static final Set<String> WHILE_PASSWORD_IS_DUE = Set.of("/api/auth/change-password", "/api/access/me");

    /**
     * Refused also while the check is only watching. Watching is there so that nobody suddenly loses what
     * they already use; these came with the roles, so nobody uses them yet, and they hold other people's accounts.
     */
    private static final List<String> NEW_WITH_ROLES = List.of("/api/institute/", "/api/institutes", "/api/facilitator/",
        "/api/qualified-stocks", "/api/login-activity", "/api/audit-log", "/api/access/");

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
        if (user.isMustChangePassword() && !WHILE_PASSWORD_IS_DUE.contains(address)) throw new PasswordChangeDueException();
        boolean ok = rule == null ? AccessGuard.operator(user) : permissions.allows(user, rule);
        if (!ok) permissions.refuse(user, method, address, rule == null ? "(no rule)" : rule.text(), NEW_WITH_ROLES.stream().anyMatch(address::startsWith));
        return true;
    }
}
