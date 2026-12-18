package com.traderakshak.service.registration;

import com.traderakshak.exception.TradeRakshakException;
import com.traderakshak.security.LocalKeys;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * One-time codes for registration and demo booking: 6 digits, valid for 10 minutes, used once,
 * at most 5 wrong tries, stored only as a keyed hash (the code itself is never written anywhere).
 * A new code may be asked for 30 seconds after the last one, at most 3 times an hour.
 */
@Service
@RequiredArgsConstructor
public class OtpService {

    public static final Duration VALID = Duration.ofMinutes(10);
    public static final Duration RESEND_GAP = Duration.ofSeconds(30);
    public static final int MAX_TRIES = 5, MAX_RESENDS_PER_HOUR = 3;

    public enum Result { OK, WRONG, EXPIRED, TOO_MANY, NONE }

    private static final SecureRandom RANDOM = new SecureRandom();
    private final JdbcTemplate jdbc;
    private final LocalKeys keys;

    /** A fresh code for this purpose, owner and channel; earlier codes stop working. */
    @Transactional
    public String issue(String purpose, long ownerId, String channel, Instant now) {
        List<Map<String, Object>> recent = jdbc.queryForList("SELECT created_at FROM otp_code WHERE purpose = ? AND owner_id = ? AND channel = ? "
            + "AND created_at >= ? ORDER BY created_at DESC", purpose, ownerId, channel, Timestamp.from(now.minus(Duration.ofHours(1))));
        if (!recent.isEmpty()) {
            Instant last = ((Timestamp) recent.get(0).get("created_at")).toInstant();
            long wait = RESEND_GAP.getSeconds() - Duration.between(last, now).getSeconds();
            if (wait > 0) throw new TradeRakshakException("OTP-WAIT", "Please wait " + wait + " seconds before asking for a new code.");
            if (recent.size() > MAX_RESENDS_PER_HOUR)
                throw new TradeRakshakException("OTP-RESENDS", "Too many codes asked for in the last hour. Please try again later.");
        }
        String code = String.format("%06d", RANDOM.nextInt(1_000_000));
        jdbc.update("UPDATE otp_code SET replaced_at = ? WHERE purpose = ? AND owner_id = ? AND channel = ? AND used_at IS NULL AND replaced_at IS NULL",
            Timestamp.from(now), purpose, ownerId, channel);
        jdbc.update("INSERT INTO otp_code (purpose, owner_id, channel, code_hash, expires_at, created_at) VALUES (?,?,?,?,?,?)",
            purpose, ownerId, channel, hash(purpose, ownerId, channel, code), Timestamp.from(now.plus(VALID)), Timestamp.from(now));
        return code;
    }

    /**
     * Checks the typed code against the latest one; a right code is used up at once. Its own transaction,
     * so a wrong try is counted even though the caller then refuses the request (and rolls back).
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public Result verify(String purpose, long ownerId, String channel, String typed, Instant now) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, code_hash, expires_at, attempts, used_at FROM otp_code WHERE purpose = ? AND owner_id = ? "
            + "AND channel = ? AND replaced_at IS NULL ORDER BY id DESC LIMIT 1 FOR UPDATE", purpose, ownerId, channel);
        if (rows.isEmpty() || rows.get(0).get("used_at") != null) return Result.NONE;
        Map<String, Object> r = rows.get(0);
        long id = ((Number) r.get("id")).longValue();
        int attempts = ((Number) r.get("attempts")).intValue();
        if (attempts >= MAX_TRIES) return Result.TOO_MANY;
        if (((Timestamp) r.get("expires_at")).toInstant().isBefore(now)) return Result.EXPIRED;
        String clean = typed == null ? "" : typed.replaceAll("\\s", "");
        boolean ok = clean.matches("\\d{6}") && MessageDigest.isEqual(
            hash(purpose, ownerId, channel, clean).getBytes(StandardCharsets.UTF_8), String.valueOf(r.get("code_hash")).getBytes(StandardCharsets.UTF_8));
        if (ok) {
            jdbc.update("UPDATE otp_code SET used_at = ? WHERE id = ?", Timestamp.from(now), id);
            return Result.OK;
        }
        jdbc.update("UPDATE otp_code SET attempts = attempts + 1 WHERE id = ?", id);
        return attempts + 1 >= MAX_TRIES ? Result.TOO_MANY : Result.WRONG;
    }

    /** Plain words for each result, never saying more than needed. */
    public static String message(Result r) {
        return switch (r) {
            case OK -> "Verified.";
            case WRONG -> "That code is not right. Please check it and try again.";
            case EXPIRED -> "That code has expired. Ask for a new code.";
            case TOO_MANY -> "Too many wrong tries. Please start again.";
            case NONE -> "No code is waiting. Ask for a new code.";
        };
    }

    String hash(String purpose, long ownerId, String channel, String code) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(("otp:" + keys.jwtSecret()).getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal((purpose + "|" + ownerId + "|" + channel + "|" + code).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("Could not protect the code", e);
        }
    }

    /** A random token for the browser, and the hash the server keeps of it. */
    public static String token() {
        byte[] b = new byte[24];
        RANDOM.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }

    public static String tokenHash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(String.valueOf(token).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
