package com.traderakshak.service.registration;

import com.traderakshak.entity.User;
import com.traderakshak.exception.TradeRakshakException;
import com.traderakshak.security.AccessGuard;
import com.traderakshak.security.PermissionService;
import com.traderakshak.service.AuditLog;
import com.traderakshak.service.AuditService;
import com.traderakshak.service.AuthService;
import com.traderakshak.service.support.NotificationCenterService;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Registration from the sign-in page, for Retail and Distributor only (institutes join by enquiry or
 * by Super Admin onboarding). Name, email, mobile and two ticked boxes; a code to the email and a
 * code to the mobile; the account is created only after both are verified and a password is set.
 *
 * <p>An email or mobile that already has an account gets the same answer as a new one, so nobody can
 * learn who is registered; the owner is told by email that someone tried.
 */
@Service
@RequiredArgsConstructor
public class RegistrationService {

    public static final String PURPOSE = "REGISTER";
    public static final String ADULT_TEXT = "I declare that I am 18 years of age or older.";
    public static final Duration ATTEMPT_LIFE = Duration.ofMinutes(60);
    public static final int PER_DAY_EMAIL = 5, PER_DAY_MOBILE = 5, PER_DAY_DEVICE = 5, PER_DAY_IP = 20;
    static final Pattern EMAIL = Pattern.compile("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");
    static final Pattern MOBILE = Pattern.compile("^[6-9]\\d{9}$");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final OtpService otp;
    private final BotCheck bot;
    private final PreAccountMessages messages;
    private final PasswordEncoder encoder;
    private final AuditLog audit;
    private final AuditService consent;
    private final NotificationCenterService notices;
    private final PermissionService permissions;
    private final AuthService auth;
    private final com.traderakshak.service.distribution.DistributionService distribution;

    // ── Checks shared with the form ───────────────────────────────────────────────

    /** Field → message for every field that is wrong; empty when all are right. */
    public static Map<String, String> fieldErrors(Map<String, Object> b) {
        Map<String, String> e = new LinkedHashMap<>();
        String kind = str(b.get("kind")).toUpperCase(Locale.ROOT);
        if (!List.of("RETAIL", "DISTRIBUTOR").contains(kind)) e.put("kind", "Choose Retail or Distributor.");
        if (str(b.get("name")).isBlank()) e.put("name", "Enter your full name.");
        else if (str(b.get("name")).trim().length() > 100) e.put("name", "The name is too long.");
        if (!EMAIL.matcher(str(b.get("email")).trim()).matches()) e.put("email", "Enter a valid email address.");
        if (!MOBILE.matcher(mobile(b.get("mobile"))).matches()) e.put("mobile", "Enter a valid 10-digit Indian mobile number.");
        if (!Boolean.TRUE.equals(b.get("adult"))) e.put("adult", "You must be 18 or older to register.");
        if (!Boolean.TRUE.equals(b.get("terms"))) e.put("terms", "Please accept the terms and the privacy notice.");
        return e;
    }

    /** Field → message for a password that is too weak. */
    public static String passwordProblem(String p) {
        if (p == null || p.length() < 8) return "Use at least 8 characters.";
        if (p.length() > 128) return "Use at most 128 characters.";
        if (!p.matches(".*[A-Z].*")) return "Add an upper-case letter.";
        if (!p.matches(".*[a-z].*")) return "Add a lower-case letter.";
        if (!p.matches(".*\\d.*")) return "Add a number.";
        return null;
    }

    static String mobile(Object v) {
        String d = str(v).replaceAll("[\\s-]", "");
        if (d.startsWith("+91")) d = d.substring(3);
        else if (d.length() == 12 && d.startsWith("91")) d = d.substring(2);
        return d;
    }

    // ── Steps ────────────────────────────────────────────────────────────────────

    public boolean open() { return auth.registrationOpen(); }

    @Transactional
    public Map<String, Object> start(Map<String, Object> b, String ip) {
        if (!open()) throw new TradeRakshakException("REG-000", "New registrations are closed. Please book a demo or contact us.");
        bot.limit("register", ip, 10, Duration.ofHours(1));
        bot.check(str(b.get("challengeToken")), str(b.get("challengeAnswer")), str(b.get("website")));
        Map<String, String> errors = fieldErrors(b);
        if (!errors.isEmpty()) throw new FieldErrors(errors);
        if (!messages.ready("EMAIL") || !messages.ready("SMS"))
            throw new TradeRakshakException("REG-CHANNEL", "Codes cannot be sent right now. Please try again later or book a demo.");

        String kind = str(b.get("kind")).toUpperCase(Locale.ROOT);
        String name = str(b.get("name")).trim().replaceAll("\\s+", " ");
        String email = str(b.get("email")).trim().toLowerCase(Locale.ROOT);
        String mobile = mobile(b.get("mobile"));
        String device = cut(str(b.get("deviceId")), 64);
        Timestamp dayAgo = Timestamp.from(Instant.now().minus(Duration.ofDays(1)));
        if (count("lower(email) = ?", email, dayAgo) >= PER_DAY_EMAIL || count("mobile = ?", mobile, dayAgo) >= PER_DAY_MOBILE
            || !device.isEmpty() && count("device_id = ?", device, dayAgo) >= PER_DAY_DEVICE || count("ip = ?", ip, dayAgo) >= PER_DAY_IP)
            throw new TradeRakshakException("REG-LIMIT", "Too many registration attempts with these details today. Please try again tomorrow.");

        boolean emailTaken = jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE lower(email) = ?", Long.class, email) > 0;
        boolean mobileTaken = jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE deleted_at IS NULL AND "
            + "right(regexp_replace(COALESCE(mobile,''), '\\D', '', 'g'), 10) = ?", Long.class, mobile) > 0;
        // A distributor's sign-up link carries a code; one that names no active distributor is dropped.
        String referral = str(b.get("ref")).trim().toUpperCase(Locale.ROOT);
        if (!referral.matches("[A-Z0-9]{4,20}") || distribution.activeNodeByCode(referral) == null) referral = null;
        String token = OtpService.token();
        Long id = jdbc.queryForObject("INSERT INTO reg_attempt (token_hash, kind, full_name, email, mobile, device_id, ip, email_taken, mobile_taken, referral_code) "
            + "VALUES (?,?,?,?,?,?,?,?,?,?) RETURNING id", Long.class, OtpService.tokenHash(token), kind, name, email, mobile,
            device.isEmpty() ? null : device, ip, emailTaken, mobileTaken, referral);
        consent.logConsent(null, "Registration REG-" + id, ADULT_TEXT + " Terms and privacy notice accepted.", ip, true);
        audit.record(null, "REGISTRATION_STARTED", "reg_attempt", id, kind, null, Map.of("kind", kind));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("token", token);
        out.put("demo", messages.demo());
        Map<String, Object> demoCodes = new LinkedHashMap<>();
        sendCode(id, "EMAIL", email, emailTaken, name, demoCodes);
        sendCode(id, "SMS", mobile, mobileTaken, name, demoCodes);
        if (messages.demo()) out.put("demoCodes", demoCodes);
        out.put("message", "If this email or mobile can be used, we have sent a code to each.");
        out.put("resendAfter", OtpService.RESEND_GAP.getSeconds());
        out.put("email", PreAccountMessages.mask("EMAIL", email));
        out.put("mobile", PreAccountMessages.mask("SMS", mobile));
        return out;
    }

    /** A taken address gets no code: its owner is told instead. The answer to the browser is the same. */
    private void sendCode(long id, String channel, String to, boolean taken, String name, Map<String, Object> demoCodes) {
        String key = "EMAIL".equals(channel) ? "email" : "mobile";
        if (taken) {
            if ("EMAIL".equals(channel))
                messages.message("EMAIL", to, "REGISTER_TRIED", "Someone tried to register with your email",
                    "Someone tried to create a new TradeRakshak account with this email address on " + now() + " IST. "
                    + "No new account was made. If it was you, sign in with your existing account or use Forgot password. "
                    + "If it was not you, you need not do anything.");
            else
                messages.message("SMS", to, "REGISTER_TRIED", "someone tried to register with your mobile. No account was made.", "");
            demoCodes.put(key, "No code: already registered (demo note only)");
            return;
        }
        String code = otp.issue(PURPOSE, id, channel, Instant.now());
        if (!messages.code(channel, to, "REGISTER_OTP", "EMAIL".equals(channel) ? "for your email" : "for your mobile", code))
            throw new TradeRakshakException("REG-SEND", "We could not send the code just now. Please try again in a few minutes.");
        demoCodes.put(key, code);
    }

    @Transactional
    public Map<String, Object> resend(String token, String channel, String ip) {
        bot.limit("register-resend", ip, 20, Duration.ofHours(1));
        Map<String, Object> a = attempt(token);
        String ch = channel(channel);
        if (verifiedAt(a, ch) != null) throw new TradeRakshakException("REG-DONE", "This one is already verified.");
        Map<String, Object> demoCodes = new LinkedHashMap<>();
        String to = str("EMAIL".equals(ch) ? a.get("email") : a.get("mobile"));
        boolean taken = Boolean.TRUE.equals("EMAIL".equals(ch) ? a.get("email_taken") : a.get("mobile_taken"));
        if (taken) {
            // Same limits and answer as a real resend, without telling the owner a second time.
            otp.issue(PURPOSE, id(a), ch, Instant.now());
            demoCodes.put("EMAIL".equals(ch) ? "email" : "mobile", "No code: already registered (demo note only)");
        } else {
            sendCode(id(a), ch, to, false, str(a.get("full_name")), demoCodes);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("message", "If this email or mobile can be used, we have sent a new code.");
        out.put("resendAfter", OtpService.RESEND_GAP.getSeconds());
        if (messages.demo()) out.put("demoCodes", demoCodes);
        return out;
    }

    // A refusal must not undo the BLOCKED mark written just before it.
    @Transactional(noRollbackFor = TradeRakshakException.class)
    public Map<String, Object> verify(String token, String channel, String code, String ip) {
        bot.limit("register-verify", ip, 40, Duration.ofHours(1));
        Map<String, Object> a = attempt(token);
        String ch = channel(channel);
        long id = id(a);
        if (verifiedAt(a, ch) == null) {
            OtpService.Result r = otp.verify(PURPOSE, id, ch, code, Instant.now());
            boolean taken = Boolean.TRUE.equals("EMAIL".equals(ch) ? a.get("email_taken") : a.get("mobile_taken"));
            if (taken && r == OtpService.Result.NONE) r = OtpService.Result.WRONG;   // neutral: never "no code was sent"
            if (r == OtpService.Result.TOO_MANY) {
                jdbc.update("UPDATE reg_attempt SET status = 'BLOCKED', updated_at = now() WHERE id = ?", id);
                audit.record(null, "REGISTRATION_BLOCKED", "reg_attempt", id, str(a.get("kind")), null, Map.of("channel", ch));
            }
            if (r != OtpService.Result.OK) throw new TradeRakshakException("OTP-" + r.name(), OtpService.message(r));
            jdbc.update("UPDATE reg_attempt SET " + ("EMAIL".equals(ch) ? "email_verified_at" : "mobile_verified_at") + " = now(), updated_at = now() WHERE id = ?", id);
            audit.record(null, "REGISTRATION_VERIFIED", "reg_attempt", id, str(a.get("kind")), null, Map.of("channel", ch));
        }
        a = attempt(token);
        boolean both = a.get("email_verified_at") != null && a.get("mobile_verified_at") != null;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("emailVerified", a.get("email_verified_at") != null);
        out.put("mobileVerified", a.get("mobile_verified_at") != null);
        if (both) {
            String userCode = str(a.get("user_code"));
            if (userCode.isEmpty()) {
                userCode = newUserCode("DISTRIBUTOR".equals(a.get("kind")) ? "DS" : "RT");
                jdbc.update("UPDATE reg_attempt SET user_code = ?, status = 'VERIFIED', updated_at = now() WHERE id = ?", userCode, id);
            }
            out.put("userCode", userCode);
        }
        return out;
    }

    @Transactional
    public Map<String, Object> complete(String token, String password, String ip) {
        bot.limit("register-complete", ip, 20, Duration.ofHours(1));
        Map<String, Object> a = attempt(token);
        if (!"VERIFIED".equals(a.get("status"))) throw new TradeRakshakException("REG-NOT-VERIFIED", "Please verify both codes first.");
        String problem = passwordProblem(password);
        if (problem != null) throw new FieldErrors(Map.of("password", problem));
        long id = id(a);
        String kind = str(a.get("kind")), code = str(a.get("user_code")), email = str(a.get("email")), mobile = str(a.get("mobile"));
        // Checked again here: the address may have been registered while this attempt was open.
        if (jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE lower(email) = ? OR (deleted_at IS NULL AND "
            + "right(regexp_replace(COALESCE(mobile,''), '\\D', '', 'g'), 10) = ?)", Long.class, email, mobile) > 0)
            throw new TradeRakshakException("REG-TAKEN", "This email or mobile cannot be used for a new account. Please sign in instead.");
        boolean distributor = "DISTRIBUTOR".equals(kind);
        String now = now();
        Long userId = jdbc.queryForObject("INSERT INTO users (tr_user_id, username, institution_id, name, email, mobile, password, role, user_type, level, plan, "
            + "segments, status, kyc_status, consent_accepted_at, created_at, updated_at, referred_by_code) VALUES (?,?,1,?,?,?,?,?,?,?,?,?,?,'pending',?,?,?,?) RETURNING id", Long.class,
            code, code, str(a.get("full_name")), email, mobile, encoder.encode(password),
            distributor ? "distributor" : "free_trial", distributor ? "distributor" : "free_trial",
            distributor ? null : "level_2", distributor ? null : "Free Trial", distributor ? null : "EQ-INT,EQ-SWG",
            distributor ? "pending" : "active", now, now, now, a.get("referral_code"));
        String ref = distributor ? newRef() : null;
        jdbc.update("UPDATE reg_attempt SET status = 'COMPLETED', user_id = ?, ref_no = ?, decision = ?, updated_at = now() WHERE id = ?",
            userId, ref, distributor ? "PENDING" : null, id);
        audit.record(null, distributor ? "DISTRIBUTOR_APPLIED" : "REGISTERED", "USER", userId, code, 1L, Map.of("kind", kind, "attempt", id));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("userCode", code);
        out.put("kind", kind);
        if (distributor) {
            out.put("status", "PENDING");
            out.put("reference", ref);
            out.put("message", "Your application is received. Reference: " + ref + ". We will tell you by email and SMS once it is reviewed.");
            messages.message("EMAIL", email, "REGISTER_APPLIED", "Your TradeRakshak distributor application " + ref,
                "Thank you. Your distributor application is received. Reference: " + ref + ". Your user ID will be " + code
                + ". You can sign in once it is approved. TradeRakshak is for education only. It does not give advice on trades.");
            messages.message("SMS", mobile, "REGISTER_APPLIED", "application " + ref + " received. We will tell you once it is reviewed.", "");
            List<Long> supers = jdbc.queryForList("SELECT id FROM users WHERE role_code = 'SUPER_ADMIN' AND deleted_at IS NULL", Long.class);
            notices.notify(supers, "REGISTRATION_NEW", "New distributor application " + ref,
                str(a.get("full_name")) + " applied to be a distributor. Open Registrations to approve or reject.", "/admin/registrations");
        } else {
            out.put("status", "ACTIVE");
            out.put("message", "Your account is ready. Your user ID is " + code + ".");
            messages.message("EMAIL", email, "REGISTER_DONE", "Your TradeRakshak user ID: " + code,
                "Welcome to TradeRakshak. Your user ID is " + code + ". Sign in with this ID, your email or your mobile, and the password you set. "
                + "TradeRakshak is for education only. It does not give advice on trades.");
            messages.message("SMS", mobile, "REGISTER_DONE", "your user ID is " + code + ". Sign in with it and your password.", "");
        }
        return out;
    }

    // ── Super Admin: distributor applications ─────────────────────────────────────

    public Map<String, Object> list(User actor, String decision, int page) {
        need(actor, "registrations.view");
        String d = decision == null || decision.isBlank() ? null : decision.toUpperCase(Locale.ROOT);
        int p = Math.max(1, page), size = 20;
        String where = "r.status = 'COMPLETED' AND r.kind = 'DISTRIBUTOR' AND (CAST(? AS TEXT) IS NULL OR r.decision = ?)";
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM reg_attempt r WHERE " + where, Long.class, d, d);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT r.id, r.ref_no, r.user_code, r.full_name, r.email, r.mobile, r.decision, r.reject_reason, "
            + "r.created_at, r.decided_at, a.name AS decided_by FROM reg_attempt r LEFT JOIN users a ON a.id = r.decided_by WHERE " + where
            + " ORDER BY (r.decision = 'PENDING') DESC, r.id DESC LIMIT ? OFFSET ?", d, d, size, (long) (p - 1) * size);
        Map<String, Object> counts = new java.util.LinkedHashMap<>(Map.of("PENDING", 0L, "APPROVED", 0L, "REJECTED", 0L));
        jdbc.queryForList("SELECT decision, COUNT(*) AS n FROM reg_attempt WHERE status = 'COMPLETED' AND kind = 'DISTRIBUTOR' GROUP BY decision")
            .forEach(m -> { if (m.get("decision") != null) counts.put((String) m.get("decision"), ((Number) m.get("n")).longValue()); });
        return Map.of("rows", rows, "total", total == null ? 0 : total, "page", p, "pageSize", size, "pending", pendingCount(), "counts", counts);
    }

    public long pendingCount() {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM reg_attempt WHERE decision = 'PENDING'", Long.class);
        return n == null ? 0 : n;
    }

    public long pendingCount(User actor) {
        return permissions.can(actor, "registrations.view") ? pendingCount() : 0;
    }

    @Transactional
    public Map<String, Object> decide(User actor, long id, boolean approve, String reason) {
        need(actor, "registrations.approve");
        List<Map<String, Object>> rs = jdbc.queryForList("SELECT * FROM reg_attempt WHERE id = ? FOR UPDATE", id);
        if (rs.isEmpty()) throw AccessGuard.denied();
        Map<String, Object> r = rs.get(0);
        if (!"PENDING".equals(r.get("decision"))) throw new TradeRakshakException("REG-DECIDED", "This application has already been decided.");
        String why = reason == null ? "" : reason.trim();
        if (!approve && why.isEmpty()) throw new FieldErrors(Map.of("reason", "Give the reason, so the applicant knows why."));
        if (why.length() > 500) throw new FieldErrors(Map.of("reason", "Keep the reason under 500 characters."));
        long userId = ((Number) r.get("user_id")).longValue();
        jdbc.update("UPDATE reg_attempt SET decision = ?, decided_by = ?, decided_at = now(), reject_reason = ?, updated_at = now() WHERE id = ?",
            approve ? "APPROVED" : "REJECTED", actor.getId(), approve ? null : why, id);
        jdbc.update("UPDATE users SET status = ?, status_changed_at = now(), updated_at = ? WHERE id = ?", approve ? "active" : "inactive", now(), userId);
        String ref = str(r.get("ref_no")), code = str(r.get("user_code"));
        audit.record(actor, approve ? "REGISTRATION_APPROVED" : "REGISTRATION_REJECTED", "USER", userId, code, 1L,
            approve ? Map.of("reference", ref) : Map.of("reference", ref, "reason", why));
        if (approve) {
            notices.notify(userId, "REGISTRATION_APPROVED", "Your distributor application is approved",
                "Welcome. Your user ID is " + code + ". You can now sign in.", "/");
            messages.message("EMAIL", str(r.get("email")), "REGISTER_APPROVED", "Your TradeRakshak application " + ref + " is approved",
                "Your distributor application is approved. Your user ID is " + code + ". Sign in with this ID, your email or your mobile, and your password.");
            messages.message("SMS", str(r.get("mobile")), "REGISTER_APPROVED", "application " + ref + " approved. Your user ID is " + code + ".", "");
        } else {
            messages.message("EMAIL", str(r.get("email")), "REGISTER_REJECTED", "Your TradeRakshak application " + ref,
                "We are sorry: your distributor application " + ref + " was not approved. Reason: " + why);
            messages.message("SMS", str(r.get("mobile")), "REGISTER_REJECTED", "application " + ref + " was not approved. Details are in your email.", "");
        }
        return Map.of("id", id, "decision", approve ? "APPROVED" : "REJECTED");
    }

    // ── Helpers ───────────────────────────────────────────────────────────────────

    private void need(User actor, String permission) {
        if (actor == null || !permissions.can(actor, permission)) throw AccessGuard.denied();
    }

    private Map<String, Object> attempt(String token) {
        List<Map<String, Object>> rs = jdbc.queryForList("SELECT * FROM reg_attempt WHERE token_hash = ?", OtpService.tokenHash(token));
        if (rs.isEmpty()) throw new TradeRakshakException("REG-RESTART", "This registration was not found. Please start again.");
        Map<String, Object> a = rs.get(0);
        String status = str(a.get("status"));
        if ("BLOCKED".equals(status)) throw new TradeRakshakException("OTP-TOO_MANY", OtpService.message(OtpService.Result.TOO_MANY));
        if ("COMPLETED".equals(status)) throw new TradeRakshakException("REG-RESTART", "This registration is finished. Please sign in.");
        if (((Timestamp) a.get("created_at")).toInstant().plus(ATTEMPT_LIFE).isBefore(Instant.now())) {
            jdbc.update("UPDATE reg_attempt SET status = 'EXPIRED' WHERE id = ?", id(a));
            throw new TradeRakshakException("REG-RESTART", "This registration took too long. Please start again.");
        }
        return a;
    }

    private long count(String cond, String value, Timestamp since) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM reg_attempt WHERE " + cond + " AND created_at >= ?", Long.class, value, since);
        return n == null ? 0 : n;
    }

    private String newUserCode(String prefix) {
        for (int i = 0; i < 50; i++) {
            String c = prefix + "-" + String.format("%06d", 100000 + RANDOM.nextInt(900000));
            Long n = jdbc.queryForObject("SELECT (SELECT COUNT(*) FROM users WHERE tr_user_id = ? OR lower(username) = lower(?)) "
                + "+ (SELECT COUNT(*) FROM reg_attempt WHERE user_code = ?)", Long.class, c, c, c);
            if (n != null && n == 0) return c;
        }
        throw new IllegalStateException("No free user ID");
    }

    private String newRef() {
        for (int i = 0; i < 50; i++) {
            String c = "REG-" + String.format("%06d", 100000 + RANDOM.nextInt(900000));
            if (jdbc.queryForObject("SELECT COUNT(*) FROM reg_attempt WHERE ref_no = ?", Long.class, c) == 0) return c;
        }
        throw new IllegalStateException("No free reference");
    }

    private static Object verifiedAt(Map<String, Object> a, String ch) { return a.get("EMAIL".equals(ch) ? "email_verified_at" : "mobile_verified_at"); }
    private static long id(Map<String, Object> a) { return ((Number) a.get("id")).longValue(); }
    static String channel(String c) {
        String ch = str(c).toUpperCase(Locale.ROOT);
        if (ch.equals("MOBILE")) ch = "SMS";
        if (!List.of("EMAIL", "SMS").contains(ch)) throw new TradeRakshakException("REG-CHANNEL", "Choose email or mobile.");
        return ch;
    }
    static String now() { return com.traderakshak.util.DateUtil.now(); }
    static String str(Object o) { return o == null ? "" : String.valueOf(o); }
    static String cut(String s, int n) { return s.length() <= n ? s : s.substring(0, n); }

    /** Several field messages at once; the controller answers 400 with them. */
    public static class FieldErrors extends RuntimeException {
        private final Map<String, String> fields;
        public FieldErrors(Map<String, String> fields) { super("Please correct the marked fields."); this.fields = fields; }
        public Map<String, String> fields() { return fields; }
    }
}
