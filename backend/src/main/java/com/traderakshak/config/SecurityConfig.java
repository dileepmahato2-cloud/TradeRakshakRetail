package com.traderakshak.config;

// =============================================================================
// SecurityConfig — TradeRakshak™ v11.5 (No-Docker Edition)
//
// Key change from Docker edition:
//   • Spring Boot now serves Angular SPA from /static/ (embedded in JAR)
//   • Static resources (/, /index.html, *.js, *.css, assets/) are permit-all
//   • All /api/** routes require JWT authentication
//   • SPA fallback: any unknown URL → index.html (Angular router handles it)
// =============================================================================

import com.traderakshak.security.AccessGuard;
import com.traderakshak.security.JwtAuthenticationFilter;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

@Configuration @EnableWebSecurity
@EnableMethodSecurity(prePostEnabled = true)
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtFilter;
    private final UserDetailsService      userDetailsService;
    private final AppProperties           props;
    private final SitePagePolicy          sitePolicy = SitePagePolicy.fromClasspath();

    /** The configured policy; a blank setting falls back to the default rather than sending an empty header. */
    String csp() {
        String v = props.getSecurity().getContentSecurityPolicy();
        return v == null || v.isBlank() ? AppProperties.Security.DEFAULT_CSP : v.trim();
    }

    @Bean public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(props.getSecurity().getBcryptStrength());
    }

    @Bean public AuthenticationProvider authenticationProvider() {
        var p = new DaoAuthenticationProvider();
        p.setUserDetailsService(userDetailsService);
        p.setPasswordEncoder(passwordEncoder());
        return p;
    }

    @Bean public AuthenticationManager authenticationManager(AuthenticationConfiguration c) throws Exception {
        return c.getAuthenticationManager();
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http.csrf(AbstractHttpConfigurer::disable)
            .headers(h -> h
                // Framing is refused everywhere except the F&O Short Selling Strategy Backtesting page, which the
                // app shows inside its own frame (same site only). See FramedPages.
                .frameOptions(f -> f.disable())
                .addHeaderWriter((req, res) -> res.setHeader("X-Frame-Options", FramedPages.isFramed(req.getRequestURI()) ? "SAMEORIGIN" : "DENY"))
                .contentTypeOptions(c -> {})
                .referrerPolicy(r -> r.policy(
                    ReferrerPolicyHeaderWriter.ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN))
                // Audit B5: limits what an injected script could load or send. app.security.content-security-policy changes it.
                // Kept before permissionsPolicy, which returns its own config object, not the headers builder.
                // The public website (/site) runs one inline script; only that path allows it, by its hash.
                .addHeaderWriter((req, res) -> res.setHeader("Content-Security-Policy", FramedPages.policy(req.getRequestURI(),
                    SitePagePolicy.isSitePath(req.getRequestURI()) ? sitePolicy.policyFor(csp()) : csp())))
                .permissionsPolicy(p -> p.policy("geolocation=(), camera=(), microphone=()")))
            .cors(c -> c.configurationSource(corsSource()))
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .exceptionHandling(e -> e
                .authenticationEntryPoint((request, response, authException) ->
                    writeApiAuthError(response, HttpServletResponse.SC_UNAUTHORIZED,
                        "Login session expired. Please log in again, then connect Dhan."))
                .accessDeniedHandler((request, response, accessDeniedException) ->
                    writeApiAuthError(response, HttpServletResponse.SC_FORBIDDEN,
                        "Your login does not have permission for this action. Please log in again with the correct account.")))
            .authorizeHttpRequests(a -> a
                // ── Angular SPA & static assets — always public ────────────────
                .requestMatchers(HttpMethod.GET,
                    "/", "/index.html", "/favicon.ico",
                    "/*.js", "/*.css", "/*.map",
                    "/assets/**", "/fonts/**", "/icons/**",
                    "/*.js.br", "/*.css.br",
                    "/manifest.webmanifest", "/ngsw.json", "/ngsw-worker.js")
                    .permitAll()
                // Public Angular deep-links — serve index.html for SPA routing
                .requestMatchers(HttpMethod.GET,
                    "/dashboard", "/login", "/register",
                    "/stock-ranking", "/screener", "/strategy",
                    "/backtesting", "/paper", "/trading", "/journal", "/watchlist",
                    "/options", "/checklist", "/stocks", "/data", "/events",
                    "/broker", "/competitions", "/reports",
                    "/sector-intelligence", "/subscription", "/billing",
                    "/pricing", "/profile", "/issues", "/feedback",
                    "/user-hierarchy", "/agents", "/teaching/**",
                    "/strategy-builder/**", "/portfolio",
                    "/institution-mgmt",
                    "/project-health",
                    "/notifications", "/admin/**",
                    "/users", "/institutions", "/ml-engine",
                    "/communication",
                    "/system-settings")
                    .permitAll()
                // ── API public endpoints ────────────────────────────────────────
                .requestMatchers("/api/auth/**",
                    "/api/actuator/health",
                    "/api/swagger-ui/**",
                    "/api/v3/api-docs/**",
                    "/api/swagger-ui.html").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/broker/list").permitAll()
                // Phase 7: the login page draws the institute brand before anyone signs in (looks only, no data).
                .requestMatchers(HttpMethod.GET, "/api/brand/public", "/api/brand/asset/*", "/api/learning/certificates/verify/*").permitAll()
                // Live-price SSE stream authenticates via its own ?token= query param
                // (LivePriceController.validateToken). Leaving it under /api/** →
                // authenticated() caused AccessDeniedException on the async re-dispatch
                // when the stream ends ("response already committed"). Permit it here; the
                // controller still rejects invalid/expired tokens.
                .requestMatchers(HttpMethod.GET, "/api/live-prices/stream", "/live-prices/stream").permitAll()
                // ── API protected endpoints ─────────────────────────────────────
                .requestMatchers("/api/super/**").hasAnyRole("SUPER_ADMIN","PLATFORM_ADMIN")
                // An institute admin manages people (the controller limits that to their own
                // institute); everything else under /admin runs the whole platform.
                .requestMatchers("/api/admin/management/**").hasAnyRole(AccessGuard.ADMINS)
                .requestMatchers("/api/admin/**").hasAnyRole(AccessGuard.OPERATORS)
                // Which role may open which screen is in access/endpoints.txt. These rules stay as a
                // second lock: they hold while the permission check is only watching.
                .requestMatchers("/api/access/me").authenticated()
                .requestMatchers("/api/access/**").hasAnyRole(AccessGuard.OPERATORS)
                // Controllers mapped with their own "/api" are served under /api/api, outside the
                // rule above, so any login could change platform settings there.
                .requestMatchers(HttpMethod.GET, "/api/api/admin/config/public",
                    "/api/api/admin/config/my-features").authenticated()
                .requestMatchers("/api/api/admin/**").hasAnyRole(AccessGuard.OPERATORS)
                .requestMatchers(HttpMethod.POST, "/api/api/indicators/settings", "/api/indicators/settings").hasAnyRole(AccessGuard.OPERATORS)
                .requestMatchers(HttpMethod.DELETE, "/api/api/indicators/**", "/api/indicators/**").hasAnyRole(AccessGuard.OPERATORS)
                // The data warehouse reads, fills and empties shared tables.
                .requestMatchers("/api/data/database/**").hasRole("SUPER_ADMIN")
                .requestMatchers("/api/data", "/api/data/**").hasAnyRole(AccessGuard.OPERATORS)
                // Switches that change what every user sees, or what the platform trades with.
                .requestMatchers(HttpMethod.POST,
                    "/api/sync/run", "/api/live-prices/restart",
                    "/api/trading/volbreakout/settings", "/api/trading/volbreakout/mode",
                    "/api/trading/auto/strategies/settings",
                    "/api/tracker/volbreakout/finalize", "/api/tracker/volbreakout/attach-prices",
                    "/api/tracker/dead-symbols/*", "/api/tracker/market-cap/refresh",
                    "/api/tracker/history/backfill-base-prices").hasAnyRole(AccessGuard.OPERATORS)
                .requestMatchers(HttpMethod.PUT, "/api/tracker/automation/config", "/api/tracker/config")
                    .hasAnyRole(AccessGuard.OPERATORS)
                .requestMatchers(HttpMethod.GET, "/api/events", "/api/events/**").authenticated()
                .requestMatchers("/api/events", "/api/events/**").hasAnyRole(AccessGuard.OPERATORS)
                .requestMatchers("/api/actuator/**").hasAnyRole(AccessGuard.OPERATORS)
                .requestMatchers("/api/**").authenticated()
                // All other requests — permit (covers Angular hash/history routing)
                .anyRequest().permitAll())
            .authenticationProvider(authenticationProvider())
            .addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    private void writeApiAuthError(HttpServletResponse response, int status, String message) throws java.io.IOException {
        if (response.isCommitted()) return;
        response.setStatus(status);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType("application/json");
        response.getWriter().write("{\"success\":false,\"message\":\"" + message + "\",\"errorCode\":\"AUTH-" + status + "\"}");
    }

    @Bean public CorsConfigurationSource corsSource() {
        var cfg = new CorsConfiguration();
        // Dev: allow localhost:4200 and same-origin (port 8080)
        String origins = props.getCors().getAllowedOrigins();
        cfg.setAllowedOrigins(Arrays.asList(
            (origins + ",http://localhost:8080,http://127.0.0.1:8080").split(",")));
        cfg.setAllowedMethods(List.of("GET","POST","PUT","DELETE","PATCH","OPTIONS"));
        cfg.setAllowedHeaders(List.of("Authorization","Content-Type","X-Requested-With","Accept","Origin"));
        cfg.setExposedHeaders(List.of("Authorization"));
        cfg.setAllowCredentials(true);
        cfg.setMaxAge(3600L);
        var src = new UrlBasedCorsConfigurationSource();
        src.registerCorsConfiguration("/**", cfg);
        return src;
    }
}
