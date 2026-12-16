package com.traderakshak.security;

import com.traderakshak.entity.User;
import com.traderakshak.service.DataLagService;
import com.traderakshak.service.DataView;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.AsyncHandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

/**
 * Puts every institute-scope request on the 30-day data view (design 15.4, 21.6).
 *
 * <p>Runs after {@link PermissionInterceptor}. The scope comes from the signed-in account only:
 * no parameter, header or body can change it. For an institute login:
 * <ul>
 *   <li>an address not in {@code access/institute-data.txt} is refused, in either acl mode;</li>
 *   <li>otherwise {@link DataView} is opened, so the shared price reads answer with the close on or
 *       before the cut-off, and an address marked {@code lagged} writes one data_use_log row.</li>
 * </ul>
 * Platform logins and requests with no login pass untouched and read live.
 */
@Component @RequiredArgsConstructor
public class DataViewInterceptor implements AsyncHandlerInterceptor {

    private final InstituteDataRules rules;
    private final DataLagService dataLag;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        DataView.close();   // never inherit a view a pooled thread was left with
        if (request.getDispatcherType() != DispatcherType.REQUEST) return true;
        if (!(handler instanceof HandlerMethod h) || !PermissionInterceptor.ours(h)) return true;
        Authentication who = SecurityContextHolder.getContext().getAuthentication();
        if (who == null || !(who.getPrincipal() instanceof User user)) return true;   // public address, no data
        DataView.Lagged view = dataLag.laggedView(user);
        if (view == null) return true;                                                  // platform: live

        String method = request.getMethod().equals("HEAD") ? "GET" : request.getMethod();
        String address = String.valueOf(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE));
        InstituteDataRules.Entry entry = rules.find(method, address).orElse(null);
        if (entry == null)
            throw new AccessDeniedException("This screen is not available on the 30-day delayed data that institute logins use.");
        DataView.open(view);
        if (entry.lagged()) dataLag.recordRead(user, entry.screen(), view.cutoff());
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        DataView.close();
    }

    @Override
    public void afterConcurrentHandlingStarted(HttpServletRequest request, HttpServletResponse response, Object handler) {
        DataView.close();
    }
}
