package com.traderakshak.security;

import com.traderakshak.config.AppProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The two secrets this installation needs: the one that signs sign-in tokens, and the one that
 * encrypts stored broker logins.
 *
 * <p>Each comes from the environment when a strong value is set there. Otherwise one is created
 * once, kept in {@code data/keys} beside the application, and reused. The sign-in secret used to
 * fall back to a value printed in the source code, with which anyone could forge a login;
 * refusing to start instead would have taken a working server down, so it gets its own.
 *
 * <p>The files are not in the database, on purpose: a stolen database backup then holds no usable
 * broker login. The other side of that is that a database restored on another machine needs this
 * folder too, or the broker login entered again.
 */
@Component @Slf4j
public class LocalKeys {

    /** Values shipped in the code or written by the old Windows installer (a guessable number). */
    private static final Pattern GUESSABLE = Pattern.compile("TR2026-\\d+-SecureKey.*");

    private final AppProperties props;
    private volatile String jwtSecret;
    private volatile byte[] credentialKey;

    public LocalKeys(AppProperties props) { this.props = props; }

    public String jwtSecret() {
        String s = jwtSecret;
        if (s == null) synchronized (this) {
            s = jwtSecret;
            if (s == null) {
                String set = props.getJwt().getSecret();
                if (weak(set)) {
                    log.warn("[Security] JWT_SECRET is missing or a known default. Using this installation's own "
                        + "secret from {} instead; everyone signs in again once.", dir());
                    s = fromFile("jwt.key");
                } else s = set;
                jwtSecret = s;
            }
        }
        return s;
    }

    /** 32 bytes for AES-256. */
    public byte[] credentialKey() {
        byte[] k = credentialKey;
        if (k == null) synchronized (this) {
            k = credentialKey;
            if (k == null) {
                String set = props.getSecurity().getCredentialKey();
                String s = set == null || set.isBlank() ? fromFile("credential.key") : set;
                credentialKey = k = sha256(s);
            }
        }
        return k;
    }

    static boolean weak(String s) {
        if (s == null || s.trim().length() < 24) return true;
        String u = s.toUpperCase(Locale.ROOT);
        return u.contains("CHANGE-THIS") || u.contains("CHANGEME") || u.contains("DEFAULTKEY") || GUESSABLE.matcher(s.trim()).matches();
    }

    private Path dir() {
        String d = props.getSecurity().getKeyDir();
        return Paths.get(d == null || d.isBlank() ? "./data/keys" : d).toAbsolutePath().normalize();
    }

    private String fromFile(String name) {
        Path f = dir().resolve(name);
        try {
            if (Files.exists(f)) {
                String s = Files.readString(f, StandardCharsets.UTF_8).trim();
                if (!s.isEmpty()) return s;
            }
            Files.createDirectories(f.getParent());
            byte[] raw = new byte[48];
            new SecureRandom().nextBytes(raw);
            String s = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
            Files.writeString(f, s, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            try { Files.setPosixFilePermissions(f, PosixFilePermissions.fromString("rw-------")); }
            catch (UnsupportedOperationException windows) { /* the folder's own permissions apply */ }
            log.info("[Security] Created {}. Keep a copy with your backups.", f);
            return s;
        } catch (IOException e) {
            // Starting on a published or throw-away secret would be worse than not starting.
            throw new IllegalStateException("Cannot read or create the key file " + f + ". Make that folder writable, "
                + "or set JWT_SECRET and CREDENTIAL_KEY.", e);
        }
    }

    private static byte[] sha256(String s) {
        try { return java.security.MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
