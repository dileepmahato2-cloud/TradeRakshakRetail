package com.traderakshak.security;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

/**
 * Encrypts broker tokens, PINs and TOTP secrets before they are stored (AES-256-GCM).
 *
 * <p>They used to be Base64 text, which anyone can read back. {@link #decrypt} still accepts that
 * older form, so a login saved before this keeps working; BrokerSecretUpgrade rewrites it.
 */
@Component @RequiredArgsConstructor @Slf4j
public class SecretCipher {

    static final String PREFIX = "enc1:";
    private static final int IV = 12;
    private final LocalKeys keys;

    public String encrypt(String plain) {
        if (plain == null || plain.isBlank()) return "";
        try {
            byte[] iv = new byte[IV];
            new SecureRandom().nextBytes(iv);
            byte[] body = cipher(Cipher.ENCRYPT_MODE, iv).doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] out = Arrays.copyOf(iv, IV + body.length);
            System.arraycopy(body, 0, out, IV, body.length);
            return PREFIX + Base64.getEncoder().encodeToString(out);
        } catch (Exception e) {
            // Never fall back to storing it readable.
            throw new IllegalStateException("The broker login could not be encrypted, so it was not saved.", e);
        }
    }

    /** The plain value, or "" when there is none or it was encrypted with another installation's key. */
    public String decrypt(String stored) {
        if (stored == null || stored.isBlank()) return "";
        if (!encrypted(stored)) {
            try { return new String(Base64.getDecoder().decode(stored), StandardCharsets.UTF_8); }
            catch (IllegalArgumentException plain) { return stored; }
        }
        try {
            byte[] in = Base64.getDecoder().decode(stored.substring(PREFIX.length()));
            return new String(cipher(Cipher.DECRYPT_MODE, Arrays.copyOf(in, IV)).doFinal(in, IV, in.length - IV), StandardCharsets.UTF_8);
        } catch (Exception e) {
            log.warn("[Security] A stored broker secret was saved with a different key (data/keys). Save the broker login again.");
            return "";
        }
    }

    public static boolean encrypted(String stored) { return stored != null && stored.startsWith(PREFIX); }

    private Cipher cipher(int mode, byte[] iv) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode, new SecretKeySpec(keys.credentialKey(), "AES"), new GCMParameterSpec(128, iv));
        return c;
    }
}
