package com.traderakshak.service;

import com.traderakshak.config.AppProperties;
import com.traderakshak.config.DataInitializer;
import com.traderakshak.dto.request.LoginRequest;
import com.traderakshak.dto.request.RegisterRequest;
import com.traderakshak.dto.response.AuthResponse;
import com.traderakshak.entity.User;
import com.traderakshak.exception.TradeRakshakException;
import com.traderakshak.security.PermissionService;
import com.traderakshak.repository.UserRepository;
import com.traderakshak.security.JwtService;
import com.traderakshak.security.SessionService;
import com.traderakshak.util.DateUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Service @RequiredArgsConstructor @Slf4j
public class AuthService {

    private final UserRepository  userRepo;
    private final PasswordEncoder encoder;
    private final JwtService      jwtService;
    private final AppProperties   props;
    private final AuditService    auditService;
    private final AppConfigService config;
    private final SessionService  sessions;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final TwoFactorService twoFactor;
    /** Security notices (design v5 12.1): in-app always, email always; lazy so it cannot change start-up order. */
    @org.springframework.beans.factory.annotation.Autowired @org.springframework.context.annotation.Lazy
    private com.traderakshak.service.support.NotificationCenterService notices;
    @org.springframework.beans.factory.annotation.Autowired @org.springframework.context.annotation.Lazy
    private com.traderakshak.service.distribution.DistributionService distribution;

    private static final String SEBI =
        "TradeRakshak™ is NOT a SEBI-registered Investment Advisor. For educational purposes only.";

    /** The switch in System Settings. Off until the owner decides to open registration. */
    public static final String SELF_REGISTRATION = "auth.self_registration";

    public boolean registrationOpen() { return config.getBoolean(SELF_REGISTRATION, false); }

    /** Which logins each card of the sign-in page is for. */
    private static final Map<String, Set<String>> LOGIN_TYPES = Map.of(
        "ADMIN", Set.of("SUPER_ADMIN", "ADMIN", "STAFF"),
        "RETAIL", Set.of("RETAIL"),
        "INSTITUTE", Set.of("INSTITUTE", "FACILITATOR", "STUDENT"),
        "DISTRIBUTOR", Set.of("DISTRIBUTOR"));

    /** One text for every reason, so nobody learns which accounts exist or what they are. */
    private static TradeRakshakException refused() {
        return new TradeRakshakException("AUTH-001", "Incorrect sign-in name or password, or the wrong login type was chosen.");
    }

    /** Compared against when the account does not exist, so that answer takes as long as any other. */
    private volatile String nobody;

    private boolean instituteIsOff(User u) {
        return LOGIN_TYPES.get("INSTITUTE").contains(PermissionService.roleOf(u))
            && jdbc.queryForObject("SELECT COUNT(*) FROM institutions WHERE id=? AND COALESCE(lower(status),'active')<>'active'", Integer.class, u.getInstitutionId()) > 0;
    }

    private User find(String typed) {
        if (typed.contains("@")) return userRepo.findByEmail(typed.toLowerCase(Locale.ROOT)).orElse(null);
        String digits = typed.replaceAll("[\\s-]", "");
        if (digits.matches("(\\+?91)?[6-9]\\d{9}")) {
            // Sign-in by mobile: only when exactly one live login has that number.
            List<Long> ids = jdbc.queryForList("SELECT id FROM users WHERE deleted_at IS NULL "
                + "AND right(regexp_replace(COALESCE(mobile,''), '\\D', '', 'g'), 10) = ?", Long.class, digits.substring(digits.length() - 10));
            if (ids.size() == 1) return userRepo.findById(ids.get(0)).orElse(null);
        }
        return userRepo.findByLoginName(typed).orElse(null);
    }

    /** What a self-registered distributor waiting for, or refused, approval is told after a right password. */
    private String applicationMessage(long userId) {
        List<Map<String, Object>> r = jdbc.queryForList("SELECT ref_no, decision, reject_reason FROM reg_attempt WHERE user_id = ? "
            + "AND decision IN ('PENDING','REJECTED') ORDER BY id DESC LIMIT 1", userId);
        if (r.isEmpty()) return null;
        Object ref = r.get(0).get("ref_no");
        return "PENDING".equals(r.get(0).get("decision"))
            ? "Your application is being reviewed. Reference: " + ref + ". You can sign in once it is approved."
            : "Your application " + ref + " was not approved. Reason: " + r.get(0).get("reject_reason");
    }

    // The wrong-password count is saved and then an exception is thrown. Without noRollbackFor that
    // exception undid the count, so the account never locked however many passwords were tried.
    @Transactional(noRollbackFor = TradeRakshakException.class)
    public AuthResponse login(LoginRequest req, String ip, String device) {
        String typed = req.getEmail().trim(), type = req.getLoginType() == null ? "" : req.getLoginType().trim().toUpperCase(Locale.ROOT);
        User user = find(typed);
        if (user == null) {
            if (nobody == null) nobody = encoder.encode(UserAccessService.temporaryPassword());
            encoder.matches(req.getPassword(), nobody);
            sessions.refused(null, typed, type, "No such account", ip, device);
            throw refused();
        }

        // Section 5: admins and employees lock after 5 wrong passwords, everyone else after 10; answers slow down from the 3rd.
        boolean adminRole = TwoFactorService.isAdminRole(user);
        int lockAfter = adminRole ? config.getInt("security.lockout.admin_after", 5) : config.getInt("security.lockout.user_after", 10);
        int lockMinutes = config.getInt("security.lockout.minutes", props.getSecurity().getLockoutMinutes());
        int slowFrom = config.getInt("security.lockout.slow_from", 3);

        if (!user.isAccountNonLocked()) {
            sessions.refused(user.getId(), typed, type, "Locked after too many wrong passwords", ip, device);
            throw new LockedException("Account locked. Try again in " + lockMinutes + " min. (AUTH-003)");
        }

        if (!encoder.matches(req.getPassword(), user.getPassword())) {
            // A lock that has run out starts a new count; otherwise one typo would lock it again.
            if (user.getLockoutUntil() != null) { user.setFailedLoginCount(0); user.setLockoutUntil(null); }
            int cnt = user.getFailedLoginCount() + 1;
            user.setFailedLoginCount(cnt);
            if (cnt >= slowFrom) pause(Math.min(5000L, 500L * (cnt - slowFrom + 1)));
            if (cnt >= lockAfter) {
                user.setLockoutUntil(LocalDateTime.now()
                    .plusMinutes(lockMinutes)
                    .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
                log.warn("Account locked for user {} after {} attempts", user.getId(), cnt);
            }
            userRepo.save(user);
            sessions.refused(user.getId(), typed, type, "Wrong password", ip, device);
            throw refused();
        }

        // Only said to someone who knows the password.
        if (!user.isEnabled()) {
            String st = user.getStatus() == null ? "" : user.getStatus().toLowerCase(Locale.ROOT);
            sessions.refused(user.getId(), typed, type, "Login is " + (st.isEmpty() ? "switched off" : st), ip, device);
            String application = applicationMessage(user.getId());   // self-registered distributors
            if (application != null) throw new TradeRakshakException("AUTH-006", application);
            switch (st) {
                case "deleted" -> throw refused();
                case "pending" -> throw new TradeRakshakException("AUTH-006", "This login is not activated yet. Use the link you were sent, or ask your administrator.");
                case "locked" -> throw new TradeRakshakException("AUTH-003", "This login is locked by an administrator. Contact support.");
                case "suspended" -> throw new TradeRakshakException("AUTH-007", "This login is suspended. Contact support.");
                default -> throw new TradeRakshakException("AUTH-005", "Account inactive. Contact support.");
            }
        }
        if (instituteIsOff(user)) {
            sessions.refused(user.getId(), typed, type, "The institute is switched off", ip, device);
            throw new TradeRakshakException("AUTH-005", "Your institute's access is switched off. Please contact your institute.");
        }
        if (!type.isEmpty() && !LOGIN_TYPES.getOrDefault(type, Set.of()).contains(PermissionService.roleOf(user))) {
            sessions.refused(user.getId(), typed, type, "Wrong login type chosen", ip, device);
            throw refused();
        }
        // The sample passwords are printed in the source code, so anyone may know them.
        if (!props.isSeedDemoUsers() && DataInitializer.isPublished(req.getPassword())) user.setMustChangePassword(true);

        // Two-factor on: the password alone opens nothing; the second step finishes the sign-in.
        if (twoFactor.enabled(user.getId())) {
            user.setFailedLoginCount(0); user.setLockoutUntil(null);
            userRepo.save(user);
            return AuthResponse.builder().mfaRequired(true).mfaTicket(twoFactor.openChallenge(user, typed, type, ip, device))
                .mfaMode(twoFactor.mode()).sebiDisclaimer(props.getSebiDisclaimer()).build();
        }
        return finish(user, typed, type, ip, device);
    }

    /** The second sign-in step: the ticket from the first step and a code from the app (or a backup code). */
    @Transactional(noRollbackFor = TradeRakshakException.class)
    public AuthResponse verifyMfa(String ticket, String code, String ip, String device) {
        TwoFactorService.Challenge c = twoFactor.useChallenge(ticket,
            uid -> userRepo.findById(uid).map(u -> twoFactor.verify(u, code, true)).orElse(false));
        User user = userRepo.findById(c.userId()).orElseThrow(AuthService::refused);
        if (!user.isEnabled() || !user.isAccountNonLocked()) throw refused();
        return finish(user, c.typed(), c.loginType(), ip, device);
    }

    private static void pause(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private AuthResponse finish(User user, String typed, String type, String ip, String device) {
        user.setFailedLoginCount(0); user.setLockoutUntil(null);
        user.setLoginCount(user.getLoginCount() + 1);
        user.setLastLogin(DateUtil.now()); user.setConsentAcceptedAt(DateUtil.now());
        user.setUpdatedAt(DateUtil.now());
        userRepo.save(user);

        auditService.logConsent(user.getId(), "Login", SEBI, ip, true);
        auditService.logActivity(user.getId(), "Auth", "Login", "success",
            "Type:" + user.getUserType() + " Role:" + user.getRole(), ip, "");

        return buildResponse(user, sessions.opened(user, typed, type, ip, device));
    }

    /** Your own password. Every other session of this login ends; the one it is changed in goes on. */
    @Transactional
    public AuthResponse changePassword(User actor, String current, String wanted, Long session) {
        User user = userRepo.findById(actor.getId()).orElseThrow(AuthService::refused);
        if (current == null || !encoder.matches(current, user.getPassword()))
            throw new TradeRakshakException("PWD-002", "The current password is not right.");
        UserAccessService.checkPassword(wanted, twoFactor.enabled(user.getId()), user.getEmail(), user.getLoginName(), user.getName());
        if (encoder.matches(wanted, user.getPassword()))
            throw new TradeRakshakException("PWD-003", "Choose a password that is different from the current one.");
        user.setPassword(encoder.encode(wanted));
        user.setMustChangePassword(false);
        user.setUpdatedAt(DateUtil.now());
        userRepo.saveAndFlush(user);
        sessions.carryOn(session, user);
        auditService.logActivity(user.getId(), "Auth", "ChangePassword", "success", "", "", "");
        notices.notify(user.getId(), "SECURITY_PASSWORD_CHANGED", "Your password was changed",
            "Your TradeRakshak password was changed on " + DateUtil.now() + " IST. If this was not you, contact support at once.", "/settings");
        return buildResponse(user, session);
    }

    @Transactional
    public AuthResponse register(RegisterRequest req, String ip) {
        if (!registrationOpen())
            throw new TradeRakshakException("REG-000",
                "New registrations are closed. Please ask the administrator to create your login.");
        // Since 2026-12-18 registration verifies the email and the mobile first (RegistrationService).
        // This older one-step form would skip that, so it is refused.
        if (req != null) throw new TradeRakshakException("REG-OLD", "Please register with the Register button on the sign-in page.");
        String email = req.getEmail().trim().toLowerCase();
        if (userRepo.existsByEmail(email))
            throw new TradeRakshakException("REG-001","Email already registered.");

        String pan = req.getPan().replaceAll("[^A-Z0-9]","").toUpperCase();
        if (pan.length() != 10)
            throw new TradeRakshakException("REG-002","Invalid 10-character PAN.");

        // A referral code that names no active distributor is refused, not dropped: the person would otherwise
        // believe they were referred. Blank means none.
        String referral = req.getReferralCode() == null ? "" : req.getReferralCode().trim().toUpperCase(java.util.Locale.ROOT);
        if (!referral.isEmpty() && distribution.activeNodeByCode(referral) == null)
            throw new TradeRakshakException("REG-005", "That referral code is not known. Check it with the person who gave it, or leave it empty.");

        auditService.logConsent(null, "Registration", SEBI, ip, true);

        long seq = userRepo.countAll() + 1;
        String trUserId = "TR-" + DateUtil.currentYear() + "-" + String.format("%06d", seq);

        User user = User.builder()
            .trUserId(trUserId).institutionId(1L).name(req.getName())
            .email(email).password(encoder.encode(req.getPassword()))
            .role("free_trial").userType("free_trial")
            .level("level_2").plan("Free Trial").segments("EQ-INT,EQ-SWG")
            .status("active").mobile(req.getMobile()).pan(pan)
            .kycStatus("pending").consentAcceptedAt(DateUtil.now())
            .referredByCode(referral.isEmpty() ? null : referral)
            .createdAt(DateUtil.now()).updatedAt(DateUtil.now()).build();

        userRepo.saveAndFlush(user);
        log.info("New user registered: {}", trUserId);
        return buildResponse(user, null);
    }

    /**
     * Exchanges a valid refresh token for a fresh access token, so an active session is not
     * cut off by the 30-minute access-token expiry. The refresh token is rotated on every
     * call (buildResponse issues a new one), keeping the window for a leaked token short.
     */
    @Transactional(readOnly = true)
    public AuthResponse refresh(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank())
            throw new TradeRakshakException("AUTH-004", "Refresh token is required.");
        if (!jwtService.isRefreshToken(refreshToken))
            throw new TradeRakshakException("AUTH-004", "Not a refresh token. Please log in again.");

        String email;
        try {
            email = jwtService.extractUsername(refreshToken);
        } catch (Exception e) {
            throw new TradeRakshakException("AUTH-004", "Session expired. Please log in again.");
        }

        User user = userRepo.findByEmail(email)
            .orElseThrow(() -> new TradeRakshakException("AUTH-004", "Session expired. Please log in again."));
        Long session = jwtService.sessionOf(refreshToken);
        if (!jwtService.isTokenValid(refreshToken, user) || !sessions.isOpen(session) || instituteIsOff(user))
            throw new TradeRakshakException("AUTH-004", "Session expired. Please log in again.");
        if (!user.isAccountNonLocked())
            throw new LockedException("Account locked. (AUTH-003)");
        if (!user.isEnabled())
            throw new TradeRakshakException("AUTH-005", "Account inactive. Contact support.");

        return buildResponse(user, session);
    }

    private AuthResponse buildResponse(User user, Long session) {
        String token   = jwtService.generateToken(user, session);
        String refresh = jwtService.generateRefreshToken(user, session);
        return AuthResponse.builder()
            .token(token).refreshToken(refresh)
            .trUserId(user.getTrUserId()).name(user.getName())
            .email(user.getEmail()).username(user.getLoginName())
            .mustChangePassword(user.isMustChangePassword()).role(user.getRole())
            .userType(user.getUserType() != null ? user.getUserType() : user.getRole())
            .hierarchyLevel(user.getHierarchyLevel())
            .plan(user.getPlan()).planExpiry(user.getPlanExpiry())
            .planStatus(user.getPlanStatus())
            .sebiDisclaimer(props.getSebiDisclaimer())
            .mfaSetupRequired(twoFactor.setupRequired(user)).mfaMode(twoFactor.mode()).build();
    }
}
