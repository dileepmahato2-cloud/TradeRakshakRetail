package com.traderakshak.security;

import com.traderakshak.entity.User;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * The script files of administrator screens, which describe the platform's own rules, for administrators only.
 * All script files used to be public: whoever knew where to look could read the rules without a login.
 *
 * <p>A browser cannot send the login token when it loads a script, so /access/me, which the app asks before
 * any screen opens, also hands an administrator a cookie that is good for these files and for nothing else.
 *
 * <p>Which files: those holding a component named in access/admin-screens.txt. The names change with every
 * build, so they are found in the files themselves when the server starts.
 */
@Component @Slf4j
public class AdminScreenFiles extends OncePerRequestFilter {

    static final String COOKIE = "tr_screens";
    private final JwtService jwt;
    private final Set<String> files = new HashSet<>();

    public AdminScreenFiles(JwtService jwt, @Value("${app.screen-files:classpath:/static/*.js}") String where) throws IOException {
        this.jwt = jwt;
        List<String> markers = components().stream().map(c -> "\"" + c + "\"]").toList();
        Resource[] scripts;
        try { scripts = new PathMatchingResourcePatternResolver().getResources(where); }
        catch (IOException e) { scripts = new Resource[0]; }                    // no screens built in: nothing to guard
        for (Resource f : scripts) {
            String name = String.valueOf(f.getFilename()).toLowerCase(Locale.ROOT);
            if (name.startsWith("main") || name.startsWith("polyfills")) continue;          // the app cannot start without them
            String text = f.getContentAsString(StandardCharsets.UTF_8);
            if (markers.stream().anyMatch(text::contains)) files.add(name);
        }
        log.info("[Screens] {} of {} script files are for administrators only.", files.size(), scripts.length);
    }

    static List<String> components() throws IOException {
        return new ClassPathResource("access/admin-screens.txt").getContentAsString(StandardCharsets.UTF_8).lines()
            .map(String::trim).filter(l -> !l.isEmpty() && !l.startsWith("#")).toList();
    }

    Set<String> files() { return files; }

    /** Called when the app asks who is signed in. */
    public void pass(User user, HttpServletRequest request, HttpServletResponse response) { pass(user, false, request, response); }

    /**
     * @param granted the login was given at least one administrator function (Permissions screen), so the screens
     *                that function opens must load for them too. The data behind each screen stays guarded by
     *                its own address rule.
     */
    public void pass(User user, boolean granted, HttpServletRequest request, HttpServletResponse response) {
        boolean admin = granted || AccessGuard.operator(user);
        if (!admin && cookie(request) == null) return;
        response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(COOKIE, admin ? jwt.screensPass() : "").path("/").httpOnly(true).sameSite("Strict")
            .secure(request.isSecure()).maxAge(admin ? 24 * 3600 : 0).build().toString());
    }

    private static String cookie(HttpServletRequest request) {
        if (request.getCookies() != null) for (Cookie c : request.getCookies()) if (COOKIE.equals(c.getName())) return c.getValue();
        return null;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
        String path = request.getServletPath() + (request.getPathInfo() == null ? "" : request.getPathInfo());
        String name = path.substring(path.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT).replaceAll("\\.(br|gz)$", "");
        if (!files.contains(name)) { chain.doFilter(request, response); return; }
        String pass = cookie(request);
        if (pass == null || !jwt.isScreensPass(pass)) {
            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        // Other script files may be kept by any cache on the way; these only by the administrator's own browser.
        response.setHeader(HttpHeaders.CACHE_CONTROL, "private, max-age=86400");
        chain.doFilter(request, new HttpServletResponseWrapper(response) {
            @Override public void setHeader(String n, String v) { if (!HttpHeaders.CACHE_CONTROL.equalsIgnoreCase(n)) super.setHeader(n, v); }
            @Override public void addHeader(String n, String v) { if (!HttpHeaders.CACHE_CONTROL.equalsIgnoreCase(n)) super.addHeader(n, v); }
        });
    }
}
