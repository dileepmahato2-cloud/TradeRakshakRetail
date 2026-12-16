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
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationCenterService {

    public static final String CHANNEL = "IN_APP";
    private static final int PAGE = 20;

    private final JdbcTemplate jdbc;

    /** One notice to each person; failures are logged and never stop the action that raised them. */
    public void notify(Collection<Long> userIds, String type, String subject, String message, String link) {
        for (Long id : new LinkedHashSet<>(userIds)) {
            if (id == null) continue;
            try {
                jdbc.update("INSERT INTO notification_delivery_log (user_id, channel, notification_type, subject, message, status, link, sent_at, created_at) "
                    + "VALUES (?, ?, ?, ?, ?, 'SENT', ?, ?, ?)", id.intValue(), CHANNEL, type, cut(subject, 200), cut(message, 1000), link, DateUtil.now(), DateUtil.now());
            } catch (Exception e) {
                log.warn("[Notify] Could not store a notice for user {}: {}", id, e.getMessage());
            }
        }
    }

    public void notify(Long userId, String type, String subject, String message, String link) { notify(List.of(userId), type, subject, message, link); }

    public Map<String, Object> mine(long userId, int page, boolean unreadOnly) {
        int p = Math.max(1, page);
        String where = "user_id = ? AND channel = ?" + (unreadOnly ? " AND read_at IS NULL" : "");
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM notification_delivery_log WHERE " + where, Long.class, userId, CHANNEL);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, notification_type AS type, subject, message, link, created_at, read_at "
            + "FROM notification_delivery_log WHERE " + where + " ORDER BY id DESC LIMIT ? OFFSET ?", userId, CHANNEL, PAGE, (long) (p - 1) * PAGE);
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
