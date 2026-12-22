package com.traderakshak.service;

import com.traderakshak.entity.User;
import com.traderakshak.exception.TradeRakshakException;
import com.traderakshak.security.PermissionService;
import com.traderakshak.security.SecretCipher;
import com.traderakshak.security.Totp;
import com.traderakshak.util.DateUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Two-factor sign-in with an authenticator app (design v5, sections 3 and 5). Stored in {@code mfa_settings}:
 * the TOTP secret encrypted with the installation's key, and ten print-once backup codes as BCrypt hashes.
 * The secret is shown once, during set-up, to its own owner; no API returns it afterwards.
 *
 * <p>{@code security.mfa.admin_mode}: OFF, PROMPT (admins and employees are asked to set it up at each sign-in) or
 * ENFORCE (until they do, nothing but the set-up screen answers). OFF is the master switch (owner, 18 Dec 2026):
 * nobody is asked for a code, required or blocked, and set-ups are kept for when it is switched on again. Only the
 * Super Admin changes it ({@link #setMode}). While it is on, a login with two-factor on is always asked.
 */
@Slf4j
@Service
public class TwoFactorService {

    public static final String MODE_KEY = "security.mfa.admin_mode";
    static final Set<String> ADMIN_ROLES = Set.of(PermissionService.SUPER, PermissionService.ADMIN, "STAFF");
    private static final int BACKUP_CODES = 10;
    private static final int CHALLENGE_MINUTES = 5;
    private static final int CHALLENGE_ATTEMPTS = 5;
    private static final String ISSUER = "TradeRakshak";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final SecretCipher cipher;
    private final PasswordEncoder encoder;
    private final AppConfigService config;
    private final AuditLog audit;
    /** Looked up when needed: who holds Real orders or Broker connection (audit B6). */
    private final org.springframework.beans.factory.ObjectProvider<PermissionService> permissions;

    private volatile Set<Long> enabledCache;
    private volatile long enabledAt;

    public TwoFactorService(JdbcTemplate jdbc, SecretCipher cipher, PasswordEncoder encoder, AppConfigService config, AuditLog audit,
                            org.springframework.beans.factory.ObjectProvider<PermissionService> permissions) {
        this.permissions = permissions;
        this.jdbc = jdbc;
        this.cipher = cipher;
        this.encoder = encoder;
        this.config = config;
        this.audit = audit;
    }

    // ── Questions ────────────────────────────────────────────────────────────

    public String mode() {
        String m = config.getString(MODE_KEY, "OFF");
        m = m == null ? "OFF" : m.trim().toUpperCase(Locale.ROOT);
        return MODES.contains(m) ? m : "OFF";
    }

    public static final List<String> MODES = List.of("OFF", "PROMPT", "ENFORCE");

    /** Two-factor is switched on for the company (PROMPT or ENFORCE). */
    public boolean on() { return !"OFF".equals(mode()); }

    /** The Super Admin switches two-factor for the company. Audited. */
    public String setMode(User actor, String wanted) {
        if (actor == null || !actor.isSuperAdmin()) throw new org.springframework.security.access.AccessDeniedException("Super Admin only.");
        String m = wanted == null ? "" : wanted.trim().toUpperCase(Locale.ROOT);
        if (!MODES.contains(m)) throw new TradeRakshakException("MFA-005", "Choose OFF, PROMPT or ENFORCE.");
        String before = mode();
        config.setValue(MODE_KEY, m, "SECURITY", "STRING", actor.getId());
        audit.user(actor, "MFA_MODE_CHANGED", actor, Map.of("from", before, "to", m));
        return m;
    }

    /** Sign-in asks this login for a code: two-factor is switched on and this login has set it up. */
    public boolean asks(Long userId) { return on() && enabled(userId); }

    public static boolean isAdminRole(User u) { return u != null && ADMIN_ROLES.contains(PermissionService.roleOf(u)); }

    /**
     * A company login that can move real money: Real orders or Broker connection (SEBI-SECURITY-AUDIT.md B6).
     * While two-factor is switched on, such a login must use it even in PROMPT mode. The Super Admin's OFF switch turns it off too.
     */
    public boolean moneyLogin(User u) {
        if (!isAdminRole(u)) return false;
        PermissionService p = permissions == null ? null : permissions.getIfAvailable();
        return p != null && (p.can(u, "real_trading.create") || p.can(u, "broker.edit"));
    }

    /** Two-factor is required for this login: an admin or employee while two-factor is switched on. */
    public boolean required(User u) { return isAdminRole(u) && on(); }

    public boolean enabled(Long userId) {
        if (userId == null) return false;
        Set<Long> c = enabledCache;
        if (c == null || System.currentTimeMillis() - enabledAt > 60_000) {
            c = new HashSet<>(jdbc.queryForList("SELECT user_id FROM mfa_settings WHERE is_enabled = 1", Long.class));
            enabledCache = c;
            enabledAt = System.currentTimeMillis();
        }
        return c.contains(userId);
    }

    /** True when this login must still set two-factor up (an admin or employee, mode not OFF, not on yet). */
    public boolean setupRequired(User u) {
        return required(u) && !enabled(u.getId());
    }

    /** True when the ENFORCE mode blocks this login until set-up is done. */
    public boolean blocking(User u) { return setupRequired(u) && ("ENFORCE".equals(mode()) || moneyLogin(u)); }

    public Map<String, Object> status(User u) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> row = jdbc.queryForList(
            "SELECT is_enabled, setup_at, last_used, backup_codes FROM mfa_settings WHERE user_id = ?", u.getId());
        boolean on = !row.isEmpty() && Integer.valueOf(1).equals(((Number) row.get(0).get("is_enabled")).intValue());
        out.put("enabled", on);
        out.put("pending_setup", !row.isEmpty() && !on);
        out.put("setup_at", on ? row.get(0).get("setup_at") : null);
        out.put("last_used", on ? row.get(0).get("last_used") : null);
        out.put("backup_codes_left", on ? backupHashes(row.get(0).get("backup_codes")).size() : 0);
        out.put("required", required(u));
        out.put("money", moneyLogin(u));
        out.put("blocking", !on && blocking(u));
        out.put("mode", mode());
        out.put("can_disable", !required(u));
        return out;
    }

    // ── Set-up ───────────────────────────────────────────────────────────────

    /** Starts (or restarts) set-up: a new secret, kept switched off until a code from the app confirms it. */
    @Transactional
    public Map<String, Object> begin(User u) {
        if (enabled(u.getId()) || isOn(u.getId()))
            throw new TradeRakshakException("MFA-001", "Two-factor is already on. Turn it off first to move it to a new phone.");
        String secret = Totp.newSecret();
        String enc = cipher.encrypt(secret);
        int n = jdbc.update("UPDATE mfa_settings SET mfa_type='TOTP', mfa_secret=?, is_enabled=0, backup_codes=NULL, last_used_step=NULL WHERE user_id=?",
            enc, u.getId());
        if (n == 0)
            jdbc.update("INSERT INTO mfa_settings (id, user_id, mfa_type, mfa_secret, is_enabled) VALUES ((SELECT COALESCE(MAX(id),0)+1 FROM mfa_settings), ?, 'TOTP', ?, 0)",
                u.getId(), enc);
        String account = u.getEmail() != null ? u.getEmail() : (u.getLoginName() != null ? u.getLoginName() : "user-" + u.getId());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("secret", secret);                 // shown once, to its owner, for typing into the app
        out.put("otpauth_uri", Totp.otpauthUri(ISSUER, account, secret));
        out.put("digits", Totp.DIGITS);
        out.put("period", Totp.STEP_SECONDS);
        return out;
    }

    /** Confirms set-up with a code from the app. Returns the ten backup codes, which are never shown again. */
    @Transactional
    public List<String> confirm(User u, String code) {
        Map<String, Object> row = pendingRow(u.getId());
        long step = Totp.verify(cipher.decrypt((String) row.get("mfa_secret")), code, System.currentTimeMillis() / 1000, null);
        if (step < 0) throw new TradeRakshakException("MFA-002", "That code is not right. Check the phone's time and enter the current code.");
        List<String> codes = newBackupCodes();
        jdbc.update("UPDATE mfa_settings SET is_enabled=1, setup_at=?, last_used_step=?, backup_codes=? WHERE user_id=?",
            DateUtil.now(), step, hashes(codes), u.getId());
        enabledCache = null;
        audit.user(u, "MFA_ENABLED", u, Map.of());
        return codes;
    }

    /** New backup codes; needs a current code. */
    @Transactional
    public List<String> regenerate(User u, String code) {
        if (!verify(u, code, false)) throw new TradeRakshakException("MFA-002", "That code is not right.");
        List<String> codes = newBackupCodes();
        jdbc.update("UPDATE mfa_settings SET backup_codes=? WHERE user_id=?", hashes(codes), u.getId());
        audit.user(u, "MFA_BACKUP_CODES_RENEWED", u, Map.of());
        return codes;
    }

    /** Turns it off with the password and a current code; admins and employees cannot while it is required. */
    @Transactional
    public void disable(User u, String password, String code, String storedPasswordHash) {
        if (required(u))
            throw new TradeRakshakException("MFA-004", moneyLogin(u)
                ? "Two-factor is required for logins that can place real orders or connect a broker, and cannot be turned off."
                : "Two-factor is required for admin and employee logins and cannot be turned off.");
        if (password == null || !encoder.matches(password, storedPasswordHash))
            throw new TradeRakshakException("MFA-005", "The password is not right.");
        if (!verify(u, code, true)) throw new TradeRakshakException("MFA-002", "That code is not right.");
        jdbc.update("DELETE FROM mfa_settings WHERE user_id=?", u.getId());
        enabledCache = null;
        audit.user(u, "MFA_DISABLED", u, Map.of());
    }

    /** An admin clears another login's two-factor (lost phone). The person sets it up again at next sign-in. */
    @Transactional
    public void reset(User actor, User target, String reason) {
        jdbc.update("DELETE FROM mfa_settings WHERE user_id=?", target.getId());
        enabledCache = null;
        audit.user(actor, "MFA_RESET", target, Map.of("reason", String.valueOf(reason)));
    }

    // ── Sign-in ──────────────────────────────────────────────────────────────

    /** A current app code (not used before) or one unused backup code, which is then spent. */
    @Transactional
    public boolean verify(User u, String code, boolean allowBackup) {
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT mfa_secret, last_used_step, backup_codes FROM mfa_settings WHERE user_id=? AND is_enabled=1", u.getId());
        if (rows.isEmpty() || code == null) return false;
        Map<String, Object> r = rows.get(0);
        Long last = r.get("last_used_step") == null ? null : ((Number) r.get("last_used_step")).longValue();
        String c = code.replaceAll("[\\s-]", "");
        if (c.matches("\\d{6}")) {
            long step = Totp.verify(cipher.decrypt((String) r.get("mfa_secret")), c, System.currentTimeMillis() / 1000, last);
            if (step >= 0) {
                jdbc.update("UPDATE mfa_settings SET last_used_step=?, last_used=? WHERE user_id=?", step, DateUtil.now(), u.getId());
                return true;
            }
            return false;
        }
        if (!allowBackup) return false;
        List<String> hashes = new ArrayList<>(backupHashes(r.get("backup_codes")));
        for (Iterator<String> it = hashes.iterator(); it.hasNext(); ) {
            if (encoder.matches(c.toUpperCase(Locale.ROOT), it.next())) {
                it.remove();
                jdbc.update("UPDATE mfa_settings SET backup_codes=?, last_used=? WHERE user_id=?", String.join("\n", hashes), DateUtil.now(), u.getId());
                audit.user(u, "MFA_BACKUP_CODE_USED", u, Map.of("left", hashes.size()));
                return true;
            }
        }
        return false;
    }

    public record Challenge(Long userId, String typed, String loginType, String ip, String device) {}

    /** A one-time ticket for the second step of sign-in. Only its SHA-256 is stored. */
    @Transactional
    public String openChallenge(User u, String typed, String loginType, String ip, String device) {
        jdbc.update("DELETE FROM mfa_challenge WHERE expires_at < ?", LocalDateTime.now());
        byte[] b = new byte[32];
        RANDOM.nextBytes(b);
        String ticket = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        jdbc.update("INSERT INTO mfa_challenge (token_hash, user_id, typed, login_type, ip, device, expires_at) VALUES (?,?,?,?,?,?,?)",
            sha256(ticket), u.getId(), typed, loginType, ip, device, LocalDateTime.now().plusMinutes(CHALLENGE_MINUTES));
        return ticket;
    }

    /** The ticket's challenge if it is valid; counts a wrong code and drops the ticket after five. */
    @Transactional(noRollbackFor = TradeRakshakException.class)
    public Challenge useChallenge(String ticket, java.util.function.Predicate<Long> codeIsRight) {
        if (ticket == null || ticket.isBlank()) throw expired();
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT id, user_id, typed, login_type, ip, device, attempts, expires_at FROM mfa_challenge WHERE token_hash=?", sha256(ticket));
        if (rows.isEmpty()) throw expired();
        Map<String, Object> r = rows.get(0);
        long id = ((Number) r.get("id")).longValue();
        LocalDateTime exp = ((java.sql.Timestamp) r.get("expires_at")).toLocalDateTime();
        if (exp.isBefore(LocalDateTime.now()) || ((Number) r.get("attempts")).intValue() >= CHALLENGE_ATTEMPTS) {
            jdbc.update("DELETE FROM mfa_challenge WHERE id=?", id);
            throw expired();
        }
        Long userId = ((Number) r.get("user_id")).longValue();
        if (!codeIsRight.test(userId)) {
            jdbc.update("UPDATE mfa_challenge SET attempts = attempts + 1 WHERE id=?", id);
            throw new TradeRakshakException("MFA-002", "That code is not right.");
        }
        jdbc.update("DELETE FROM mfa_challenge WHERE id=?", id);
        return new Challenge(userId, (String) r.get("typed"), (String) r.get("login_type"), (String) r.get("ip"), (String) r.get("device"));
    }

    private static TradeRakshakException expired() {
        return new TradeRakshakException("MFA-003", "The sign-in step has expired. Sign in again.");
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private boolean isOn(Long userId) {
        return !jdbc.queryForList("SELECT 1 FROM mfa_settings WHERE user_id=? AND is_enabled=1", userId).isEmpty();
    }

    private Map<String, Object> pendingRow(Long userId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT mfa_secret FROM mfa_settings WHERE user_id=? AND is_enabled=0", userId);
        if (rows.isEmpty() || rows.get(0).get("mfa_secret") == null)
            throw new TradeRakshakException("MFA-006", "Start the set-up first.");
        return rows.get(0);
    }

    static List<String> newBackupCodes() {
        String letters = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
        List<String> out = new ArrayList<>();
        for (int i = 0; i < BACKUP_CODES; i++) {
            StringBuilder s = new StringBuilder();
            for (int k = 0; k < 10; k++) s.append(letters.charAt(RANDOM.nextInt(letters.length())));
            out.add(s.substring(0, 5) + "-" + s.substring(5));
        }
        return out;
    }

    private String hashes(List<String> codes) {
        List<String> h = new ArrayList<>();
        for (String c : codes) h.add(encoder.encode(c.replace("-", "")));
        return String.join("\n", h);
    }

    private static List<String> backupHashes(Object stored) {
        if (stored == null || String.valueOf(stored).isBlank()) return List.of();
        return Arrays.stream(String.valueOf(stored).split("\n")).filter(s -> !s.isBlank()).toList();
    }

    static String sha256(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder();
            for (byte x : d) out.append(String.format("%02x", x));
            return out.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
