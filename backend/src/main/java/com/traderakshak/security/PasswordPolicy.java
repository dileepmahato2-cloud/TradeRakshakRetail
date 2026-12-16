package com.traderakshak.security;

import com.traderakshak.exception.TradeRakshakException;
import lombok.extern.slf4j.Slf4j;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;

/**
 * Password rules (design v5, section 5; NIST SP 800-63B-4): length, not composition. At least 8 characters when the
 * login has two-factor on, 15 when the password is the only factor; up to 128 accepted; no required symbols; paste
 * allowed; no forced periodic change; refused when it is a known breached or very common password.
 *
 * <p>Applies when a password is SET. Nobody is forced to change an existing one (owner, 2026-12-14).
 */
@Slf4j
public final class PasswordPolicy {

    public static final int MIN_WITH_MFA = 8;
    public static final int MIN_PASSWORD_ONLY = 15;
    public static final int MAX = 128;

    /** Switched on by {@link PasswordPolicyConfig} from security.password.breach_check_online; off in plain unit tests. */
    static volatile boolean onlineCheck = false;
    /** Made on first use: building it opens a socket, which a password-length check should never need. */
    private static volatile HttpClient http;

    private static HttpClient http() {
        HttpClient h = http;
        if (h == null) http = h = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        return h;
    }

    /** The most common passwords and their obvious variants; checked offline, always. */
    private static final Set<String> COMMON = Set.of(
        "password", "password1", "password12", "password123", "password1234", "passw0rd", "p@ssw0rd", "p@ssword",
        "123456", "1234567", "12345678", "123456789", "1234567890", "12345678910", "123123", "111111", "000000",
        "qwerty", "qwerty123", "qwertyuiop", "1q2w3e4r", "1qaz2wsx", "zaq12wsx", "asdfghjkl", "abc123", "abcd1234",
        "iloveyou", "welcome", "welcome1", "welcome123", "admin", "admin123", "admin@123", "administrator", "root",
        "letmein", "monkey", "dragon", "football", "cricket", "sunshine", "princess", "master", "superman", "batman",
        "trustno1", "changeme", "default", "secret", "india", "india123", "india@123", "bharat", "mumbai", "delhi",
        "traderakshak", "traderakshak123", "trader", "trading", "stockmarket", "sensex", "nifty", "nifty50",
        "user@123", "test", "test123", "test@123", "guest", "login", "pass@123", "pass1234", "temp1234");

    private PasswordPolicy() {}

    public static int minimum(boolean mfaOn) { return mfaOn ? MIN_WITH_MFA : MIN_PASSWORD_ONLY; }

    /**
     * @param hints words the password must not simply be (the email, its name part, the sign-in name, the person's name)
     */
    public static String check(String password, boolean mfaOn, String... hints) {
        if (password == null) throw new TradeRakshakException("USR-010", "Enter a password.");
        int min = minimum(mfaOn);
        if (password.codePointCount(0, password.length()) < min)
            throw new TradeRakshakException("USR-010", "The password must have at least " + min + " characters"
                + (mfaOn ? "." : " (8 once two-factor is on). A few ordinary words in a row work well."));
        if (password.length() > MAX)
            throw new TradeRakshakException("USR-011", "The password can have at most " + MAX + " characters.");
        String low = password.toLowerCase(Locale.ROOT);
        if (low.chars().distinct().count() <= 2)
            throw new TradeRakshakException("USR-012", "The password repeats the same one or two characters. Choose another.");
        String stripped = low.replaceAll("[^a-z0-9@]", "");
        if (COMMON.contains(low) || COMMON.contains(stripped) || COMMON.contains(stripped.replaceAll("\\d+$", "")))
            throw new TradeRakshakException("USR-013", "This is one of the most common passwords. Choose another.");
        for (String h : hints) {
            if (h == null || h.isBlank()) continue;
            String hl = h.toLowerCase(Locale.ROOT).trim();
            String name = hl.contains("@") ? hl.substring(0, hl.indexOf('@')) : hl;
            if (low.equals(hl) || (name.length() >= 4 && low.replaceAll("[^a-z0-9]", "").equals(name.replaceAll("[^a-z0-9]", ""))))
                throw new TradeRakshakException("USR-014", "The password must not be your email, sign-in name or name.");
        }
        if (onlineCheck && breached(password))
            throw new TradeRakshakException("USR-015", "This password has appeared in a known data breach. Choose another.");
        return password;
    }

    /**
     * Have I Been Pwned range query: only the first 5 hex characters of the SHA-1 go out (k-anonymity), and the
     * answer lists suffixes. Any failure (offline, slow) lets the password through; the offline list still applied.
     */
    static boolean breached(String password) {
        try {
            String sha = hex(MessageDigest.getInstance("SHA-1").digest(password.getBytes(StandardCharsets.UTF_8)));
            String prefix = sha.substring(0, 5), suffix = sha.substring(5);
            HttpRequest req = HttpRequest.newBuilder(URI.create("https://api.pwnedpasswords.com/range/" + prefix))
                .timeout(Duration.ofSeconds(3)).header("Add-Padding", "true").header("User-Agent", "TradeRakshak-password-check").GET().build();
            HttpResponse<String> res = http().send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() != 200) return false;
            for (String line : res.body().split("\r?\n")) {
                int c = line.indexOf(':');
                if (c > 0 && line.substring(0, c).equalsIgnoreCase(suffix)) {
                    String n = line.substring(c + 1).trim();
                    return !n.equals("0");   // padding rows carry a count of 0
                }
            }
            return false;
        } catch (Exception e) {
            log.debug("Breached-password check unavailable: {}", e.getMessage());
            return false;
        }
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02X", x));
        return s.toString();
    }
}
