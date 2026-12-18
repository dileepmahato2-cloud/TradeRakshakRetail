package com.traderakshak.service.support;

import com.traderakshak.service.NotificationChannelService;
import com.traderakshak.util.DateUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Email and SMS beside the in-app bell (design v5 12.2). Every in-app notice may queue an EMAIL and an
 * SMS row in notification_delivery_log; a job sends them with growing waits between tries and writes
 * every attempt back to the same row, which is the delivery log admins read.
 *
 * <ul>
 *   <li>Preferences: category by channel (notification_pref); a missing row is the category default.
 *       Security cannot be switched off and ignores quiet hours.</li>
 *   <li>Quiet hours: the existing user_notification_channels quiet_* fields, IST; a send due inside them
 *       waits until they end.</li>
 *   <li>Flood limit: more than {@value #FLOOD_PER_HOUR} external messages in one category within an hour
 *       are not sent (logged as SKIPPED); several due at once for one person go as one summary email.</li>
 *   <li>Not configured: with no SMTP or SMS provider the row is NOT_CONFIGURED, not retried for ever.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationDeliveryService {

    static final int FLOOD_PER_HOUR = 20;
    static final int SUMMARY_FROM = 4;
    /** Minutes to wait after each failed try; after the last the row is FAILED. */
    static final int[] BACKOFF_MIN = {2, 10, 30, 120};

    private final JdbcTemplate jdbc;
    private final Environment env;
    private final NotificationChannelService channels;

    // ── Enqueue ─────────────────────────────────────────────────────────────────

    /** Called right after the in-app notice is stored. Never throws: a notice must not break the action that raised it. */
    public void enqueue(long noticeId, long userId, NotificationCategory cat, String type, String subject, String message, String link, String dedupeKey) {
        try {
            Map<String, Object> who = jdbc.queryForList(
                "SELECT u.email, u.mobile, c.email_enabled, c.email_address, c.sms_enabled, c.sms_mobile, "
                    + "c.quiet_hours_enabled, c.quiet_start_time, c.quiet_end_time "
                    + "FROM users u LEFT JOIN user_notification_channels c ON c.user_id = u.id WHERE u.id = ?", userId)
                .stream().findFirst().orElse(null);
            if (who == null) return;
            boolean[] pref = pref(userId, cat);
            Instant due = cat.mandatory ? Instant.now() : afterQuietHours(who, Instant.now());

            String email = firstNonBlank(who.get("email_address"), who.get("email"));
            boolean emailOn = cat.mandatory || (pref[0] && !isFlag(who.get("email_enabled"), 0));
            if (emailOn && email != null) queue(noticeId, userId, cat, type, subject, message, link, dedupeKey, "EMAIL", email, due);

            String mobile = firstNonBlank(who.get("sms_mobile"), who.get("mobile"));
            boolean smsOn = cat.smsAllowed && pref[1] && !isFlag(who.get("sms_enabled"), 0);
            if (smsOn && mobile != null) queue(noticeId, userId, cat, type, subject, message, link, dedupeKey, "SMS", mobile, due);
        } catch (Exception e) {
            log.warn("[Notify] Could not queue email/SMS for user {}: {}", userId, e.getMessage());
        }
    }

    private void queue(long noticeId, long userId, NotificationCategory cat, String type, String subject, String message, String link,
                       String dedupeKey, String channel, String to, Instant due) {
        String hourAgo = LocalDateTime.now(DateUtil.IST).minusHours(1).format(TEXT);
        Long recent = jdbc.queryForObject("SELECT COUNT(*) FROM notification_delivery_log WHERE user_id = ? AND channel = ? AND category = ? "
            + "AND created_at >= ? AND status <> 'SKIPPED'", Long.class, (int) userId, channel, cat.name(), hourAgo);
        boolean flood = !cat.mandatory && recent != null && recent >= FLOOD_PER_HOUR;
        jdbc.update("INSERT INTO notification_delivery_log (user_id, channel, notification_type, subject, message, recipient, status, error_message, "
                + "link, category, dedupe_key, attempts, next_attempt_at, notice_id, created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,0,?,?,?)",
            (int) userId, channel, type, subject, message, to, flood ? "SKIPPED" : "QUEUED",
            flood ? "Flood limit: more than " + FLOOD_PER_HOUR + " in an hour; the notice is in the bell." : null,
            link, cat.name(), dedupeKey, flood ? null : java.sql.Timestamp.from(due), noticeId, DateUtil.now());
    }

    /** [email, sms] for one person and category: their saved choice, else the default. */
    boolean[] pref(long userId, NotificationCategory cat) {
        if (cat.mandatory) return new boolean[]{true, false};
        return jdbc.queryForList("SELECT email, sms FROM notification_pref WHERE user_id = ? AND category = ?", userId, cat.name())
            .stream().findFirst()
            .map(r -> new boolean[]{Boolean.TRUE.equals(r.get("email")), cat.smsAllowed && Boolean.TRUE.equals(r.get("sms"))})
            .orElse(new boolean[]{cat.emailByDefault, false});
    }

    /** Now, or the end of the person's quiet hours (IST) when now falls inside them. */
    static Instant afterQuietHours(Map<String, Object> who, Instant now) {
        if (!isFlag(who.get("quiet_hours_enabled"), 1)) return now;
        LocalTime from = time(who.get("quiet_start_time")), to = time(who.get("quiet_end_time"));
        if (from == null || to == null || from.equals(to)) return now;
        ZonedDateTime t = now.atZone(DateUtil.IST);
        LocalTime clock = t.toLocalTime();
        boolean inside = from.isBefore(to) ? !clock.isBefore(from) && clock.isBefore(to) : !clock.isBefore(from) || clock.isBefore(to);
        if (!inside) return now;
        ZonedDateTime end = t.with(to);
        if (!end.isAfter(t)) end = end.plusDays(1);
        return end.toInstant();
    }

    // ── Send ────────────────────────────────────────────────────────────────────

    @Scheduled(initialDelay = 90_000, fixedDelay = 60_000)
    public void runQueue() {
        try {
            // A send interrupted by a restart is tried again.
            jdbc.update("UPDATE notification_delivery_log SET status = 'QUEUED' WHERE status = 'SENDING' AND next_attempt_at < now() - interval '10 minutes'");
            List<Map<String, Object>> due = claim();
            if (due.isEmpty()) return;
            Map<String, List<Map<String, Object>>> emails = new LinkedHashMap<>();
            for (Map<String, Object> r : due) {
                if ("EMAIL".equals(r.get("channel"))) emails.computeIfAbsent(r.get("user_id") + "|" + r.get("recipient"), k -> new ArrayList<>()).add(r);
                else sendSms(r);
            }
            for (List<Map<String, Object>> batch : emails.values()) sendEmails(batch);
        } catch (Exception e) {
            log.warn("[Notify] Delivery run failed: {}", e.getMessage());
        }
    }

    /** One statement, so claiming is atomic without a transaction (and SKIP LOCKED keeps two runs apart). */
    List<Map<String, Object>> claim() {
        return jdbc.queryForList("UPDATE notification_delivery_log SET status = 'SENDING' WHERE id IN ("
            + "SELECT id FROM notification_delivery_log WHERE status = 'QUEUED' AND next_attempt_at <= now() "
            + "ORDER BY next_attempt_at LIMIT 200 FOR UPDATE SKIP LOCKED) "
            + "RETURNING id, user_id, channel, notification_type, subject, message, recipient, link, category, attempts");
    }

    private void sendEmails(List<Map<String, Object>> batch) {
        Mail mail = mailSettings();
        if (mail == null) { finish(batch, "NOT_CONFIGURED", "No SMTP server is set (Settings, or SMTP_HOST/SMTP_USER)."); return; }
        Map<String, Object> first = batch.get(0);
        long userId = num(first.get("user_id"));
        boolean summary = batch.size() >= SUMMARY_FROM && batch.stream().noneMatch(r -> NotificationCategory.SECURITY.name().equals(r.get("category")));
        List<List<Map<String, Object>>> sends = summary ? List.of(batch) : batch.stream().map(List::of).toList();
        for (List<Map<String, Object>> one : sends) {
            String subject, body;
            if (one.size() == 1) {
                Map<String, Object> r = one.get(0);
                subject = str(r.get("subject"));
                body = str(r.get("message")) + linkLine(r.get("link"));
            } else {
                subject = one.size() + " new notices on TradeRakshak";
                StringBuilder b = new StringBuilder("You have " + one.size() + " new notices:\n\n");
                for (Map<String, Object> r : one) b.append("• ").append(str(r.get("subject"))).append('\n');
                body = b.append(linkLine("/notification-center")).toString();
            }
            try {
                send(mail, sender(userId), str(first.get("recipient")), subject, body);
                finish(one, "SENT", one.size() > 1 ? "Sent as one summary of " + one.size() : null);
            } catch (Exception e) {
                retry(one, e.getMessage());
            }
        }
    }

    private void sendSms(Map<String, Object> r) {
        if (setting("msg91_api_key").isEmpty()) { finish(List.of(r), "NOT_CONFIGURED", "No SMS provider is set (msg91_api_key)."); return; }
        // Short, no personal data, no links (India DLT): the subject only.
        if (channels.sendSms(str(r.get("recipient")), "TradeRakshak: " + str(r.get("subject")))) finish(List.of(r), "SENT", null);
        else retry(List.of(r), "The SMS provider did not accept it.");
    }

    private void finish(List<Map<String, Object>> rows, String status, String note) {
        for (Map<String, Object> r : rows)
            jdbc.update("UPDATE notification_delivery_log SET status = ?, error_message = ?, attempts = attempts + 1, sent_at = ? WHERE id = ?",
                status, note, "SENT".equals(status) ? DateUtil.now() : null, num(r.get("id")));
    }

    private void retry(List<Map<String, Object>> rows, String error) {
        for (Map<String, Object> r : rows) {
            int tries = num(r.get("attempts")).intValue() + 1;
            boolean last = tries > BACKOFF_MIN.length;
            jdbc.update("UPDATE notification_delivery_log SET status = ?, error_message = ?, attempts = ?, next_attempt_at = ? WHERE id = ?",
                last ? "FAILED" : "QUEUED", cut(error, 500), tries,
                last ? null : java.sql.Timestamp.from(Instant.now().plus(Duration.ofMinutes(BACKOFF_MIN[tries - 1]))), num(r.get("id")));
        }
    }

    // ── Mail ────────────────────────────────────────────────────────────────────

    public record Mail(String host, int port, String user, String password, String from) {}

    /** The Settings screen's SMTP values first (system_settings), else the server's SMTP_* environment. */
    public Mail mailSettings() {
        String host = firstNonBlank(setting("smtp_host"), env.getProperty("spring.mail.host"));
        String user = firstNonBlank(setting("smtp_user"), env.getProperty("spring.mail.username"));
        String pass = firstNonBlank(setting("smtp_password"), env.getProperty("spring.mail.password"));
        if (host == null || user == null || pass == null) return null;
        int port;
        try { port = Integer.parseInt(firstNonBlank(setting("smtp_port"), env.getProperty("spring.mail.port"), "587")); }
        catch (NumberFormatException e) { port = 587; }
        return new Mail(host, port, user, pass, firstNonBlank(setting("smtp_from_email"), user));
    }

    /**
     * Sends one message at once, without queueing it: for verification codes, which are never stored.
     * False when the channel is not set up or the provider refused it.
     */
    public boolean sendDirect(String channel, String to, String subject, String body) {
        try {
            if ("EMAIL".equals(channel)) {
                Mail m = mailSettings();
                if (m == null) return false;
                send(m, "TradeRakshak", to, subject, body);
                return true;
            }
            if ("SMS".equals(channel)) return !setting("msg91_api_key").isEmpty() && channels.sendSms(to, body);
        } catch (Exception e) {
            log.warn("[Notify] Direct {} send failed: {}", channel, e.getClass().getSimpleName());
        }
        return false;
    }

    public boolean channelReady(String channel) {
        return "EMAIL".equals(channel) ? mailSettings() != null : "SMS".equals(channel) && !setting("msg91_api_key").isEmpty();
    }

    private void send(Mail m, String displayName, String to, String subject, String body) throws Exception {
        JavaMailSenderImpl s = new JavaMailSenderImpl();
        s.setHost(m.host()); s.setPort(m.port()); s.setUsername(m.user()); s.setPassword(m.password());
        Properties p = s.getJavaMailProperties();
        p.put("mail.smtp.auth", "true");
        p.put("mail.smtp.starttls.enable", "true");
        p.put("mail.smtp.connectiontimeout", "10000");
        p.put("mail.smtp.timeout", "15000");
        var msg = s.createMimeMessage();
        MimeMessageHelper h = new MimeMessageHelper(msg, false, StandardCharsets.UTF_8.name());
        h.setFrom(m.from(), displayName);
        h.setTo(to);
        h.setSubject(subject);
        h.setText(body + "\n\n---\nTradeRakshak™ is NOT a SEBI-registered Investment Advisor. For educational use only.\n"
            + "Change which emails you get under Notifications > Preferences.");
        s.send(msg);
    }

    /** The institute's name as the display sender (design 12.2), else the platform's. */
    private String sender(long userId) {
        return jdbc.queryForList("SELECT i.name FROM users u JOIN institutions i ON i.id = u.institution_id WHERE u.id = ?", String.class, userId)
            .stream().filter(n -> n != null && !n.isBlank()).findFirst().orElse("TradeRakshak");
    }

    private String linkLine(Object link) {
        String path = str(link);
        if (path.isEmpty()) return "";
        String base = firstNonBlank(setting("app_base_url"), env.getProperty("APP_BASE_URL"));
        return "\n\nOpen: " + (base == null ? path : base.replaceAll("/+$", "") + path) + " (after signing in)";
    }

    // ── Preferences and log for the screens ────────────────────────────────────

    public Map<String, Object> prefs(long userId) {
        List<Map<String, Object>> cats = new ArrayList<>();
        for (NotificationCategory c : NotificationCategory.values()) {
            boolean[] p = pref(userId, c);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", c.name()); m.put("label", c.label); m.put("mandatory", c.mandatory);
            m.put("email", p[0]); m.put("sms", p[1]); m.put("smsAllowed", c.smsAllowed);
            cats.add(m);
        }
        Map<String, Object> who = jdbc.queryForList("SELECT u.email, u.mobile, c.email_address, c.sms_mobile, c.quiet_hours_enabled, "
            + "c.quiet_start_time, c.quiet_end_time FROM users u LEFT JOIN user_notification_channels c ON c.user_id = u.id WHERE u.id = ?", userId)
            .stream().findFirst().orElse(Map.of());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("categories", cats);
        out.put("quietEnabled", isFlag(who.get("quiet_hours_enabled"), 1));
        out.put("quietFrom", firstNonBlank(who.get("quiet_start_time"), "22:00"));
        out.put("quietTo", firstNonBlank(who.get("quiet_end_time"), "07:00"));
        out.put("email", firstNonBlank(who.get("email_address"), who.get("email")));
        out.put("mobile", firstNonBlank(who.get("sms_mobile"), who.get("mobile")));
        out.put("emailConfigured", mailSettings() != null);
        out.put("smsConfigured", !setting("msg91_api_key").isEmpty());
        return out;
    }

    @Transactional
    public void savePrefs(long userId, Long institutionId, Map<String, Object> req) {
        Object list = req.get("categories");
        if (list instanceof List<?> rows) {
            for (Object o : rows) {
                if (!(o instanceof Map<?, ?> m)) continue;
                NotificationCategory c;
                try { c = NotificationCategory.valueOf(String.valueOf(m.get("code"))); } catch (Exception e) { continue; }
                if (c.mandatory) continue;                     // security cannot be switched off
                jdbc.update("INSERT INTO notification_pref (user_id, category, email, sms, updated_at) VALUES (?,?,?,?,now()) "
                        + "ON CONFLICT (user_id, category) DO UPDATE SET email = EXCLUDED.email, sms = EXCLUDED.sms, updated_at = now()",
                    userId, c.name(), Boolean.TRUE.equals(m.get("email")), c.smsAllowed && Boolean.TRUE.equals(m.get("sms")));
            }
        }
        if (req.containsKey("quietEnabled")) {
            String from = hhmm(req.get("quietFrom"), "22:00"), to = hhmm(req.get("quietTo"), "07:00");
            jdbc.update("INSERT INTO user_notification_channels (user_id, institution_id, quiet_hours_enabled, quiet_start_time, quiet_end_time, updated_at) "
                    + "VALUES (?,?,?,?,?,?) ON CONFLICT (user_id) DO UPDATE SET quiet_hours_enabled = EXCLUDED.quiet_hours_enabled, "
                    + "quiet_start_time = EXCLUDED.quiet_start_time, quiet_end_time = EXCLUDED.quiet_end_time, updated_at = EXCLUDED.updated_at",
                userId, institutionId, Boolean.TRUE.equals(req.get("quietEnabled")) ? 1 : 0, from, to, DateUtil.now());
        }
    }

    /** Email and SMS attempts, newest first, for permitted admins. */
    public Map<String, Object> deliveryLog(int page, String status, String channel) {
        int p = Math.max(1, page), size = 50;
        String st = status == null || status.isBlank() ? null : status.toUpperCase(Locale.ROOT);
        String ch = channel == null || channel.isBlank() ? null : channel.toUpperCase(Locale.ROOT);
        String where = "l.channel IN ('EMAIL','SMS') AND (CAST(? AS TEXT) IS NULL OR l.status = ?) AND (CAST(? AS TEXT) IS NULL OR l.channel = ?)";
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM notification_delivery_log l WHERE " + where, Long.class, st, st, ch, ch);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT l.id, l.created_at, l.channel, l.category, l.notification_type AS type, l.subject, "
            + "u.name AS user_name, l.status, l.attempts, l.error_message, l.sent_at, l.next_attempt_at "
            + "FROM notification_delivery_log l LEFT JOIN users u ON u.id = l.user_id WHERE " + where
            + " ORDER BY l.id DESC LIMIT ? OFFSET ?", st, st, ch, ch, size, (long) (p - 1) * size);
        Map<String, Object> counts = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT status, COUNT(*) AS n FROM notification_delivery_log WHERE channel IN ('EMAIL','SMS') GROUP BY status"))
            counts.put(String.valueOf(r.get("status")), r.get("n"));
        return Map.of("rows", rows, "total", total == null ? 0 : total, "page", p, "pageSize", size, "counts", counts,
            "emailConfigured", mailSettings() != null, "smsConfigured", !setting("msg91_api_key").isEmpty());
    }

    // ── Helpers ─────────────────────────────────────────────────────────────────

    private static final DateTimeFormatter TEXT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private String setting(String key) {
        try {
            return jdbc.queryForList("SELECT value FROM system_settings WHERE key = ?", String.class, key)
                .stream().filter(Objects::nonNull).map(String::trim).findFirst().orElse("");
        } catch (Exception e) { return ""; }
    }

    private static String hhmm(Object v, String fallback) {
        String s = v == null ? "" : v.toString().trim();
        return s.matches("([01]\\d|2[0-3]):[0-5]\\d") ? s : fallback;
    }

    private static LocalTime time(Object v) {
        try { return v == null ? null : LocalTime.parse(v.toString().trim()); } catch (Exception e) { return null; }
    }

    /** An integer flag column equals the value (null is neither). */
    static boolean isFlag(Object o, int value) { return o instanceof Number n && n.intValue() == value; }

    static Long num(Object o) { return o instanceof Number n ? n.longValue() : o == null ? null : Long.valueOf(o.toString()); }

    private static String str(Object o) { return o == null ? "" : o.toString(); }

    private static String cut(String s, int n) { return s == null ? null : s.length() <= n ? s : s.substring(0, n); }

    static String firstNonBlank(Object... v) {
        for (Object o : v) if (o != null && !o.toString().isBlank()) return o.toString().trim();
        return null;
    }
}
