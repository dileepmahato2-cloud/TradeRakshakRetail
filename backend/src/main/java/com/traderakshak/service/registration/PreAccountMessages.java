package com.traderakshak.service.registration;

import com.traderakshak.service.support.NotificationDeliveryService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Email and SMS to people who have no account yet (verification codes, demo bookings), and to an
 * account owner whose address someone tried to register again.
 *
 * <p>Sent at once, never queued: the outbox queue groups rows by user, and these rows have none.
 * Each send leaves one row in the existing Outbox (notification_delivery_log, user_id empty).
 *
 * <p>Demo mode (OTP_DEMO=true, the default until email and SMS are set up): nothing is sent; the
 * message, code included, is written to the Outbox marked DEMO so it can be read there. Outside demo
 * mode a code is never written anywhere: the row says only that a code was sent.
 */
@Service
@RequiredArgsConstructor
public class PreAccountMessages {

    private final JdbcTemplate jdbc;
    private final NotificationDeliveryService delivery;

    @Value("${traderakshak.otp.demo:${OTP_DEMO:true}}")
    private boolean demo;

    public boolean demo() { return demo; }

    /** True when the message can go out on this channel (always in demo mode). */
    public boolean ready(String channel) { return demo || delivery.channelReady(channel); }

    /** A verification code. Returns false when it could not be sent. */
    public boolean code(String channel, String to, String type, String what, String code) {
        String subject = "TradeRakshak verification code";
        String body = "Your TradeRakshak code " + what + " is " + code + ". It is valid for 10 minutes. Do not share it with anyone. "
            + "If you did not ask for it, ignore this message.";
        if (demo) {
            log(channel, to, type, "DEMO code " + code + " for " + mask(channel, to), body, "DEMO", true);
            return true;
        }
        boolean ok = delivery.sendDirect(channel, to, subject, body);
        log(channel, to, type, subject + " to " + mask(channel, to), "A verification code was sent (the code is not stored).", ok ? "SENT" : "FAILED", false);
        return ok;
    }

    /** Any other message: booking confirmations, reminders, the registered ID, approval news. */
    public boolean message(String channel, String to, String type, String subject, String body) {
        if (to == null || to.isBlank()) return false;
        if (demo) {
            log(channel, to, type, subject + " (to " + mask(channel, to) + ")", body, "DEMO", true);
            return true;
        }
        boolean ok = delivery.sendDirect(channel, to, subject, "SMS".equals(channel) ? "TradeRakshak: " + subject : body);
        log(channel, to, type, subject + " (to " + mask(channel, to) + ")", body, ok ? "SENT" : delivery.channelReady(channel) ? "FAILED" : "NOT_CONFIGURED", false);
        return ok;
    }

    private void log(String channel, String to, String type, String subject, String body, String status, boolean isDemo) {
        jdbc.update("INSERT INTO notification_delivery_log (user_id, channel, notification_type, subject, message, recipient, status, attempts, demo, "
            + "category, created_at, sent_at) VALUES (NULL, ?, ?, ?, ?, ?, ?, 1, ?, 'ACCOUNT', to_char(now() AT TIME ZONE 'Asia/Kolkata', 'YYYY-MM-DD HH24:MI:SS'), "
            + "CASE WHEN ? = 'SENT' THEN to_char(now() AT TIME ZONE 'Asia/Kolkata', 'YYYY-MM-DD HH24:MI:SS') END)",
            channel, type, cut(subject, 240), body, to, status, isDemo, status);
    }

    /** 98xxxxx210 and ra****@example.com. */
    public static String mask(String channel, String v) {
        if (v == null) return "";
        if ("SMS".equals(channel) || !v.contains("@")) {
            String d = v.replaceAll("\\D", "");
            return d.length() < 6 ? "xxxx" : d.substring(0, 2) + "x".repeat(d.length() - 5) + d.substring(d.length() - 3);
        }
        int at = v.indexOf('@');
        String name = v.substring(0, at);
        return (name.length() <= 2 ? name.charAt(0) + "*" : name.substring(0, 2) + "****") + v.substring(at);
    }

    private static String cut(String s, int n) { return s == null || s.length() <= n ? s : s.substring(0, n); }
}
