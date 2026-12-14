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

    private static final String SEBI =
        "TradeRakshak™ is NOT a SEBI-registered Investment Advisor. For educational purposes only.";

    /** The switch in System Settings. Off until the owner decides to open registration. */
    public static final String SELF_REGISTRATION = "auth.self_registration";

    public boolean registrationOpen() { return config.getBoolean(SELF_REGISTRATION, false); }

    /** Which logins each card of the sign-in page is for. */
    private static final Map<String, Set<String>> LOGIN_TYPES = Map.of(
        "ADMIN", Set.of("SUPER_ADMIN", "ADMIN", "STAFF"),
        "RETAIL", Set.of("RETAIL"),
        "INSTITUTE", Set.of("INSTITUTE", "FACILITATOR", "STUDENT"));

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
        return (typed.contains("@") ? userRepo.findByEmail(typed.toLowerCase(Locale.ROOT)) : userRepo.findByLoginName(typed)).orElse(null);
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

        if (!user.isAccountNonLocked()) {
            sessions.refused(user.getId(), typed, type, "Locked after too many wrong passwords", ip, device);
            throw new LockedException("Account locked. Try again in " +
                props.getSecurity().getLockoutMinutes() + " min. (AUTH-003)");
        }

        if (!encoder.matches(req.getPassword(), user.getPassword())) {
            // A lock that has run out starts a new count; otherwise one typo would lock it again.
            if (user.getLockoutUntil() != null) { user.setFailedLoginCount(0); user.setLockoutUntil(null); }
            int cnt = user.getFailedLoginCount() + 1;
            user.setFailedLoginCount(cnt);
            if (cnt >= props.getSecurity().getMaxFailedLogins()) {
                user.setLockoutUntil(LocalDateTime.now()
                    .plusMinutes(props.getSecurity().getLockoutMinutes())
                    .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
                log.warn("Account locked for user {} after {} attempts", user.getId(), cnt);
            }
            userRepo.save(user);
            sessions.refused(user.getId(), typed, type, "Wrong password", ip, device);
            throw refused();
        }

        // Only said to someone who knows the password.
        if (!user.isEnabled()) {
            sessions.refused(user.getId(), typed, type, "Login is switched off", ip, device);
            throw new TradeRakshakException("AUTH-005","Account inactive. Contact support.");
        }
        if (instituteIsOff(user)) {
            sessions.refused(user.getId(), typed, type, "The institute is switched off", ip, device);
            throw new TradeRakshakException("AUTH-005", "Your institute's access is switched off. Please contact your institute.");
        }
        if (PermissionService.DISTRIBUTOR.equals(user.getRoleCode())) {
            sessions.refused(user.getId(), typed, type, "Distributor logins are not open yet", ip, device);
            throw new TradeRakshakException("AUTH-010", "Distributor login is coming soon.");
        }
        if (!type.isEmpty() && !LOGIN_TYPES.getOrDefault(type, Set.of()).contains(PermissionService.roleOf(user))) {
            sessions.refused(user.getId(), typed, type, "Wrong login type chosen", ip, device);
            throw refused();
        }
        // The sample passwords are printed in the source code, so anyone may know them.
        if (!props.isSeedDemoUsers() && DataInitializer.isPublished(req.getPassword())) user.setMustChangePassword(true);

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
        UserAccessService.checkPassword(wanted);
        if (encoder.matches(wanted, user.getPassword()))
            throw new TradeRakshakException("PWD-003", "Choose a password that is different from the current one.");
        user.setPassword(encoder.encode(wanted));
        user.setMustChangePassword(false);
        user.setUpdatedAt(DateUtil.now());
        userRepo.saveAndFlush(user);
        sessions.carryOn(session, user);
        auditService.logActivity(user.getId(), "Auth", "ChangePassword", "success", "", "", "");
        return buildResponse(user, session);
    }

    @Transactional
    public AuthResponse register(RegisterRequest req, String ip) {
        if (!registrationOpen())
            throw new TradeRakshakException("REG-000",
                "New registrations are closed. Please ask the administrator to create your login.");
        String email = req.getEmail().trim().toLowerCase();
        if (userRepo.existsByEmail(email))
            throw new TradeRakshakException("REG-001","Email already registered.");

        String pan = req.getPan().replaceAll("[^A-Z0-9]","").toUpperCase();
        if (pan.length() != 10)
            throw new TradeRakshakException("REG-002","Invalid 10-character PAN.");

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
            .sebiDisclaimer(props.getSebiDisclaimer()).build();
    }
}
