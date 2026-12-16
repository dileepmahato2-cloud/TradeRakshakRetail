package com.traderakshak.service.support;

import com.traderakshak.util.DateUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Phase 6 notification centre. In-app notices are rows of the existing notification_delivery_log with channel
 * IN_APP (no second table). A notice never carries a secret or a price; it names the record and links to it.
 * Since V105 each notice also carries its category and dedupe key, and queues email/SMS rows in the same table.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationCenterService {

    public static final String CHANNEL = "IN_APP";
    private static final int PAGE = 20;

    /** The same notice (person and dedupe key) within this many minutes is stored once (design 12.2). */
    static final int DEDUPE_MINUTES = 10;

    private final JdbcTemplate jdbc;
    private final NotificationDeliveryService delivery;

    /** One notice to each person; failures are logged and never stop the action that raised them. */
    public void notify(Collection<Long> userIds, String type, String subject, String message, String link) {
        notify(userIds, type, subject, message, link, null);
    }

    /**
     * As above, with the event's own dedupe key (for example "PLAN_EXPIRING:2026-12-31"). Without one the key is
     * the type, subject and link, so a job that raises the same notice every minute sends it once per window.
     * Each stored notice also queues email and SMS by the person's preferences (NotificationDeliveryService).
     */
    public void notify(Collection<Long> userIds, String type, String subject, String message, String link, String dedupeKey) {
        NotificationCategory cat = NotificationCategory.of(type);
        String key = cut(dedupeKey != null ? dedupeKey : type + "|" + subject + "|" + (link == null ? "" : link), 200);
        String since = java.time.LocalDateTime.now(DateUtil.IST).minusMinutes(dedupeKey != null ? 60L * 24 * 30 : DEDUPE_MINUTES)
            .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        for (Long id : new LinkedHashSet<>(userIds)) {
            if (id == null) continue;
            try {
                Long seen = jdbc.queryForObject("SELECT COUNT(*) FROM notification_delivery_log WHERE user_id = ? AND channel = ? AND dedupe_key = ? AND created_at >= ?",
                    Long.class, id.intValue(), CHANNEL, key, since);
                if (seen != null && seen > 0) continue;
                Long notice = jdbc.queryForObject("INSERT INTO notification_delivery_log (user_id, channel, notification_type, subject, message, status, link, "
                    + "category, dedupe_key, sent_at, created_at) VALUES (?, ?, ?, ?, ?, 'SENT', ?, ?, ?, ?, ?) RETURNING id", Long.class,
                    id.intValue(), CHANNEL, type, cut(subject, 200), cut(message, 1000), link, cat.name(), key, DateUtil.now(), DateUtil.now());
                if (notice != null) delivery.enqueue(notice, id, cat, type, cut(subject, 200), cut(message, 1000), link, key);
            } catch (Exception e) {
                log.warn("[Notify] Could not store a notice for user {}: {}", id, e.getMessage());
            }
        }
    }

    public void notify(Long userId, String type, String subject, String message, String link) { notify(List.of(userId), type, subject, message, link); }

    public void notify(Long userId, String type, String subject, String message, String link, String dedupeKey) {
        notify(List.of(userId), type, subject, message, link, dedupeKey);
    }

    public Map<String, Object> mine(long userId, int page, boolean unreadOnly) { return mine(userId, page, unreadOnly, null); }

    /** The person's own notices; category (design 12.1 code) narrows them when given. */
    public Map<String, Object> mine(long userId, int page, boolean unreadOnly, String category) {
        int p = Math.max(1, page);
        String cat = category == null || category.isBlank() ? null : category.trim().toUpperCase(java.util.Locale.ROOT);
        String where = "user_id = ? AND channel = ?" + (unreadOnly ? " AND read_at IS NULL" : "")
            + " AND (CAST(? AS TEXT) IS NULL OR category = ?)";
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM notification_delivery_log WHERE " + where, Long.class, userId, CHANNEL, cat, cat);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, notification_type AS type, category, subject, message, link, created_at, read_at "
            + "FROM notification_delivery_log WHERE " + where + " ORDER BY id DESC LIMIT ? OFFSET ?", userId, CHANNEL, cat, cat, PAGE, (long) (p - 1) * PAGE);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rows", rows);
        out.put("total", total == null ? 0 : total);
        out.put("unread", unread(userId));
        out.put("page", p);
        out.put("page_size", PAGE);
        return out;
    }

    public long unread(long userId) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM notification_delivery_log WHERE user_id = ? AND channel = ? AND read_at IS NULL", Long.class, userId, CHANNEL);
        return n == null ? 0 : n;
    }

    /** Marks one of the person's own notices read; someone else's id changes nothing. */
    public boolean read(long userId, long id) {
        return jdbc.update("UPDATE notification_delivery_log SET read_at = ? WHERE id = ? AND user_id = ? AND channel = ? AND read_at IS NULL",
            DateUtil.now(), id, userId, CHANNEL) > 0;
    }

    public int readAll(long userId) {
        return jdbc.update("UPDATE notification_delivery_log SET read_at = ? WHERE user_id = ? AND channel = ? AND read_at IS NULL", DateUtil.now(), userId, CHANNEL);
    }

    private static String cut(String s, int n) { return s == null ? null : s.length() <= n ? s : s.substring(0, n - 1) + "…"; }
}
