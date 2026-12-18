package com.traderakshak.service.registration;

import com.traderakshak.exception.TradeRakshakException;
import com.traderakshak.security.LocalKeys;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A simple person check for the register and demo forms, plus a short-window limit per address.
 * The question is a small sum; its answer is not kept on the server: the token carries a keyed hash
 * of it, valid for 10 minutes and accepted once. A hidden "website" field must stay empty.
 */
@Component
@RequiredArgsConstructor
public class BotCheck {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Duration VALID = Duration.ofMinutes(10);
    private final LocalKeys keys;
    private final Map<String, Instant> used = new ConcurrentHashMap<>();
    private final Map<String, Deque<Instant>> hits = new ConcurrentHashMap<>();

    public Map<String, Object> challenge() {
        int a = 2 + RANDOM.nextInt(8), b = 1 + RANDOM.nextInt(9);
        String nonce = HexFormat.of().formatHex(bytes(9));
        long exp = Instant.now().plus(VALID).getEpochSecond();
        String token = nonce + "." + exp + "." + sign(nonce + "|" + exp + "|" + (a + b));
        return Map.of("question", "What is " + a + " + " + b + "?", "token", token);
    }

    /** Refuses a wrong, old or reused answer, and a filled hidden field. */
    public void check(String token, String answer, String honeypot) {
        if (honeypot != null && !honeypot.isBlank()) throw refused();
        String[] p = token == null ? new String[0] : token.split("\\.");
        if (p.length != 3 || answer == null) throw refused();
        long exp;
        try { exp = Long.parseLong(p[1]); } catch (NumberFormatException e) { throw refused(); }
        Instant now = Instant.now();
        if (now.getEpochSecond() > exp) throw new TradeRakshakException("BOT-OLD", "The check question has expired. Please answer the new one.");
        String want = sign(p[0] + "|" + p[1] + "|" + answer.trim());
        if (!MessageDigest.isEqual(want.getBytes(StandardCharsets.UTF_8), p[2].getBytes(StandardCharsets.UTF_8))) throw refused();
        used.entrySet().removeIf(e -> e.getValue().isBefore(now));
        if (used.putIfAbsent(p[0], Instant.ofEpochSecond(exp)) != null) throw new TradeRakshakException("BOT-OLD", "Please answer the new check question.");
    }

    /** At most {@code max} calls of {@code what} from one address in {@code window}. */
    public void limit(String what, String ip, int max, Duration window) {
        String key = what + "|" + (ip == null ? "-" : ip);
        Instant now = Instant.now();
        Deque<Instant> q = hits.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (q) {
            while (!q.isEmpty() && q.peekFirst().isBefore(now.minus(window))) q.pollFirst();
            if (q.size() >= max) throw new TradeRakshakException("RATE-LIMIT", "Too many tries from this device. Please wait a few minutes and try again.");
            q.addLast(now);
        }
        if (hits.size() > 50_000) hits.clear();   // never grows without bound
    }

    private static TradeRakshakException refused() {
        return new TradeRakshakException("BOT-CHECK", "The answer to the check question is not right.");
    }

    private String sign(String s) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(("bot:" + keys.jwtSecret()).getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(s.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] bytes(int n) { byte[] b = new byte[n]; RANDOM.nextBytes(b); return b; }
}
