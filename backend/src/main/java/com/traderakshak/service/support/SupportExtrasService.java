package com.traderakshak.service.support;

import com.traderakshak.entity.User;
import com.traderakshak.service.AuditLog;
import com.traderakshak.util.DateUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * Support desk extras from the Feedback and System Issue design:
 * FR-10 known incidents (a banner users follow instead of raising duplicates), FR-09 merging a duplicate issue
 * into another, and FR-14 reports (volume, SLA compliance, ageing, reopen rate, top modules, rating trend).
 * Sample requests (FR-04) are left out of every report.
 */
@Service
@RequiredArgsConstructor
public class SupportExtrasService {

    private final JdbcTemplate jdbc;
    private final SupportDeskService desk;
    private final NotificationCenterService notices;
    private final AuditLog audit;

    private void requireIssueDesk(User u) {
        if (!desk.has(u, SupportDeskService.ISSUE_DESK)) throw new SupportException(403, "SUP-403", "The System Issue desk is not open to this login.");
    }

    // ── Known incidents ──────────────────────────────────────────────────────

    /** Active incidents for the banner, each with whether this person follows it. Anyone signed in. */
    public List<Map<String, Object>> active(User u) {
        return jdbc.queryForList("SELECT i.id, i.title, i.message, i.module, i.created_at, t.ref_no AS ticket_ref, "
            + "(SELECT COUNT(*) FROM support_incident_follow f WHERE f.incident_id = i.id) AS followers, "
            + "EXISTS (SELECT 1 FROM support_incident_follow f WHERE f.incident_id = i.id AND f.user_id = ?) AS following "
            + "FROM support_incident i LEFT JOIN support_tickets t ON t.id = i.ticket_id WHERE i.status = 'ACTIVE' ORDER BY i.created_at DESC", u.getId());
    }

    /** Every incident, newest first, for the desk. */
    public List<Map<String, Object>> all(User u) {
        requireIssueDesk(u);
        return jdbc.queryForList("SELECT i.*, t.ref_no AS ticket_ref, cu.name AS created_by_name, "
            + "(SELECT COUNT(*) FROM support_incident_follow f WHERE f.incident_id = i.id) AS followers "
            + "FROM support_incident i LEFT JOIN support_tickets t ON t.id = i.ticket_id LEFT JOIN users cu ON cu.id = i.created_by ORDER BY i.id DESC LIMIT 100");
    }

    @Transactional
    public Map<String, Object> open(User u, Map<String, Object> b) {
        requireIssueDesk(u);
        String title = text(b.get("title"), 160, "A title");
        String message = text(b.get("message"), 1000, "What users see");
        String module = b.get("module") == null ? null : String.valueOf(b.get("module")).trim();
        Long ticket = null;
        String ref = b.get("ticketRef") == null ? "" : String.valueOf(b.get("ticketRef")).trim().toUpperCase(Locale.ROOT);
        if (!ref.isEmpty()) {
            ticket = jdbc.queryForList("SELECT id FROM support_tickets WHERE ref_no = ?", Long.class, ref).stream().findFirst()
                .orElseThrow(() -> new SupportException(400, "SUP-050", "No system issue has the number " + ref + "."));
        }
        Long id = jdbc.queryForObject("INSERT INTO support_incident (title, message, module, ticket_id, created_by) VALUES (?,?,?,?,?) RETURNING id",
            Long.class, title, message, module == null || module.isEmpty() ? null : cut(module, 40), ticket, u.getId());
        audit.record(u, "SUPPORT_INCIDENT_OPENED", "support_incident", id, title, null, Map.of("ticket", ref));
        return Map.of("id", Objects.requireNonNull(id));
    }

    /** Resolving tells every follower. */
    @Transactional
    public Map<String, Object> resolve(User u, long id, String resolution) {
        requireIssueDesk(u);
        String note = text(resolution, 1000, "What was fixed");
        Map<String, Object> i = jdbc.queryForList("SELECT id, title, status FROM support_incident WHERE id = ? FOR UPDATE", id).stream().findFirst()
            .orElseThrow(() -> new SupportException(404, "SUP-404", "No such incident."));
        if (!"ACTIVE".equals(i.get("status"))) throw new SupportException(409, "SUP-051", "That incident is already resolved.");
        jdbc.update("UPDATE support_incident SET status = 'RESOLVED', resolved_by = ?, resolved_at = now(), resolution = ? WHERE id = ?", u.getId(), note, id);
        List<Long> followers = jdbc.queryForList("SELECT user_id FROM support_incident_follow WHERE incident_id = ?", Long.class, id);
        notices.notify(followers, "SUPPORT_INCIDENT_RESOLVED", "Fixed: " + i.get("title"), note, "/support/requests", "incident:" + id + ":resolved");
        audit.record(u, "SUPPORT_INCIDENT_RESOLVED", "support_incident", id, String.valueOf(i.get("title")), null, Map.of("followers", followers.size()));
        return Map.of("id", id, "told", followers.size());
    }

    /** "This affects me too", or undo it. */
    public Map<String, Object> follow(User u, long id, boolean on) {
        Integer live = jdbc.queryForObject("SELECT COUNT(*) FROM support_incident WHERE id = ? AND status = 'ACTIVE'", Integer.class, id);
        if (live == null || live == 0) throw new SupportException(404, "SUP-404", "That incident is not active.");
        if (on) jdbc.update("INSERT INTO support_incident_follow (incident_id, user_id) VALUES (?, ?) ON CONFLICT DO NOTHING", id, u.getId());
        else jdbc.update("DELETE FROM support_incident_follow WHERE incident_id = ? AND user_id = ?", id, u.getId());
        return Map.of("id", id, "following", on);
    }

    // ── Merge a duplicate issue ──────────────────────────────────────────────

    /**
     * Closes the duplicate as merged into the other issue: its raiser is told which number to follow, and the other
     * issue gets a staff note naming the duplicate. A merged or closed issue cannot be merged again, and the target
     * must be an open issue that is not itself merged.
     */
    @Transactional
    public Map<String, Object> merge(User u, long id, String targetRef, int version) {
        requireIssueDesk(u);
        Map<String, Object> dup = jdbc.queryForList("SELECT id, ref_no, user_id, status, merged_into, version FROM support_tickets WHERE id = ? FOR UPDATE", id)
            .stream().findFirst().orElseThrow(() -> new SupportException(404, "SUP-404", "That request was not found."));
        if (version != ((Number) dup.get("version")).intValue()) throw new SupportException(409, "SUP-409", "Someone changed this request after you opened it. Reload it and try again.");
        if (dup.get("merged_into") != null || Set.of("CLOSED", "RESOLVED").contains(String.valueOf(dup.get("status"))))
            throw new SupportException(409, "SUP-052", "Only an open issue can be merged.");
        String ref = targetRef == null ? "" : targetRef.trim().toUpperCase(Locale.ROOT);
        Map<String, Object> target = jdbc.queryForList("SELECT id, ref_no, status, merged_into FROM support_tickets WHERE ref_no = ?", ref).stream().findFirst()
            .orElseThrow(() -> new SupportException(400, "SUP-053", "No system issue has the number " + ref + "."));
        long targetId = ((Number) target.get("id")).longValue();
        if (targetId == id) throw new SupportException(400, "SUP-054", "An issue cannot be merged into itself.");
        if (target.get("merged_into") != null || "CLOSED".equals(target.get("status")))
            throw new SupportException(409, "SUP-055", target.get("ref_no") + " is closed or merged; merge into the issue that is still open.");
        String why = "Duplicate of " + target.get("ref_no");
        jdbc.update("UPDATE support_tickets SET merged_into = ?, status = 'CLOSED', resolution = ?, resolved_at = COALESCE(resolved_at, ?), "
            + "version = version + 1, updated_at = ? WHERE id = ?", targetId, why, DateUtil.now(), DateUtil.now(), id);
        jdbc.update("INSERT INTO support_status_history (parent_type, parent_id, from_status, to_status, changed_by, reason, changed_at) VALUES ('ISSUE', ?, ?, 'CLOSED', ?, ?, now())",
            id, dup.get("status"), u.getId(), why);
        jdbc.update("INSERT INTO ticket_messages (ticket_id, parent_type, sender_id, message, is_internal, created_at) VALUES (?, 'ISSUE', ?, ?, 1, ?)",
            targetId, u.getId(), dup.get("ref_no") + " was merged into this issue as a duplicate.", DateUtil.now());
        Long raiser = dup.get("user_id") == null ? null : ((Number) dup.get("user_id")).longValue();
        if (raiser != null) notices.notify(raiser, "ISSUE_MERGED", dup.get("ref_no") + " is a duplicate",
            "It was merged into " + target.get("ref_no") + ", which the desk is working on. Follow that one for updates.", "/support/requests", "merge:" + id);
        audit.record(u, "SUPPORT_MERGED", "support_ticket", id, String.valueOf(dup.get("ref_no")), null, Map.of("into", String.valueOf(target.get("ref_no"))));
        return Map.of("id", id, "merged_into", target.get("ref_no"));
    }

    // ── Reports (FR-14) ──────────────────────────────────────────────────────

    /** The last {@code days} days (7 to 365), samples left out. Desk staff of either desk. */
    public Map<String, Object> reports(User u, int days) {
        boolean issues = desk.has(u, SupportDeskService.ISSUE_DESK), feedback = desk.has(u, SupportDeskService.FEEDBACK_DESK);
        if (!issues && !feedback) throw new SupportException(403, "SUP-403", "Reports are for the desks.");
        int d = Math.max(7, Math.min(365, days));
        String since = DateUtil.todayDate().minusDays(d).toString();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("days", d);
        out.put("since", since);
        if (issues) {
            String w = " FROM support_tickets WHERE COALESCE(is_sample, FALSE) = FALSE AND created_at >= ?";
            out.put("issue_volume", jdbc.queryForList("SELECT to_char(date_trunc('week', CAST(created_at AS timestamp)), 'YYYY-MM-DD') AS week, COUNT(*) AS n" + w
                + " GROUP BY 1 ORDER BY 1", since));
            out.put("sla", jdbc.queryForList("SELECT priority, COUNT(*) AS total, "
                + "COUNT(*) FILTER (WHERE first_response_at IS NOT NULL) AS responded, "
                + "COUNT(*) FILTER (WHERE first_response_at IS NOT NULL AND response_due IS NOT NULL AND CAST(first_response_at AS timestamp) AT TIME ZONE 'Asia/Kolkata' <= response_due) AS responded_in_time, "
                + "COUNT(*) FILTER (WHERE resolved_at IS NOT NULL AND merged_into IS NULL) AS resolved, "
                + "COUNT(*) FILTER (WHERE resolved_at IS NOT NULL AND merged_into IS NULL AND resolution_due IS NOT NULL AND CAST(resolved_at AS timestamp) AT TIME ZONE 'Asia/Kolkata' <= resolution_due) AS resolved_in_time"
                + w + " GROUP BY priority ORDER BY priority", since));
            out.put("ageing", jdbc.queryForMap("SELECT "
                + "COUNT(*) FILTER (WHERE now() - CAST(created_at AS timestamp) AT TIME ZONE 'Asia/Kolkata' < interval '1 day') AS under_1d, "
                + "COUNT(*) FILTER (WHERE now() - CAST(created_at AS timestamp) AT TIME ZONE 'Asia/Kolkata' >= interval '1 day' AND now() - CAST(created_at AS timestamp) AT TIME ZONE 'Asia/Kolkata' < interval '3 days') AS d1_3, "
                + "COUNT(*) FILTER (WHERE now() - CAST(created_at AS timestamp) AT TIME ZONE 'Asia/Kolkata' >= interval '3 days' AND now() - CAST(created_at AS timestamp) AT TIME ZONE 'Asia/Kolkata' < interval '7 days') AS d3_7, "
                + "COUNT(*) FILTER (WHERE now() - CAST(created_at AS timestamp) AT TIME ZONE 'Asia/Kolkata' >= interval '7 days') AS over_7d "
                + "FROM support_tickets WHERE COALESCE(is_sample, FALSE) = FALSE AND status NOT IN ('RESOLVED', 'CLOSED')"));
            out.put("reopen", jdbc.queryForMap("SELECT COUNT(*) FILTER (WHERE resolved_at IS NOT NULL AND merged_into IS NULL) AS resolved, "
                + "COUNT(*) FILTER (WHERE COALESCE(reopen_count, 0) > 0) AS reopened, COUNT(*) FILTER (WHERE merged_into IS NOT NULL) AS merged" + w, since));
            out.put("issue_modules", jdbc.queryForList("SELECT COALESCE(NULLIF(category, ''), 'Other') AS module, COUNT(*) AS n" + w + " GROUP BY 1 ORDER BY 2 DESC LIMIT 10", since));
            out.put("satisfaction", jdbc.queryForList("SELECT to_char(date_trunc('week', CAST(created_at AS timestamp)), 'YYYY-MM-DD') AS week, "
                + "ROUND(AVG(satisfaction_rating)::numeric, 2) AS average, COUNT(satisfaction_rating) AS rated" + w + " AND satisfaction_rating IS NOT NULL GROUP BY 1 ORDER BY 1", since));
        }
        if (feedback) {
            String w = " FROM feedback WHERE COALESCE(is_sample, FALSE) = FALSE AND created_at >= ?";
            out.put("feedback_volume", jdbc.queryForList("SELECT to_char(date_trunc('week', CAST(created_at AS timestamp)), 'YYYY-MM-DD') AS week, COUNT(*) AS n" + w
                + " GROUP BY 1 ORDER BY 1", since));
            out.put("feedback_modules", jdbc.queryForList("SELECT COALESCE(NULLIF(section, ''), 'Other') AS module, COUNT(*) AS n" + w + " GROUP BY 1 ORDER BY 2 DESC LIMIT 10", since));
            out.put("feedback_categories", jdbc.queryForList("SELECT COALESCE(NULLIF(category, ''), 'Other') AS category, COUNT(*) AS n" + w + " GROUP BY 1 ORDER BY 2 DESC", since));
            out.put("rating_trend", jdbc.queryForList("SELECT to_char(date_trunc('week', CAST(created_at AS timestamp)), 'YYYY-MM-DD') AS week, "
                + "ROUND(AVG(rating)::numeric, 2) AS average, COUNT(rating) AS rated" + w + " AND rating IS NOT NULL GROUP BY 1 ORDER BY 1", since));
        }
        return out;
    }

    private static String text(Object o, int max, String label) {
        String s = o == null ? "" : String.valueOf(o).trim();
        if (s.length() < 3) throw new SupportException(400, "SUP-056", label + " is needed (at least 3 characters).");
        return cut(s, max);
    }

    private static String cut(String s, int n) { return s.length() <= n ? s : s.substring(0, n); }
}
