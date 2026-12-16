package com.traderakshak.service.support;

import com.traderakshak.entity.User;
import com.traderakshak.security.PermissionService;
import com.traderakshak.service.AuditLog;
import com.traderakshak.service.MarketCalendarService;
import com.traderakshak.util.DateUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Phase 6: System Issue and Feedback queues (TradeRakshak_Feedback_SystemIssue_Design v1.0, Part C).
 *
 * <ul>
 *   <li>Visibility is decided here, on the server, for every read and write: own; the whole institute for an
 *       Institute Admin; own and assigned students for a Facilitator; the whole queue for its desk. A ticket
 *       outside that answers "not found", so changing an id in the address shows nothing.</li>
 *   <li>Each desk sees one queue: issue_desk.view opens system issues only, feedback_desk.view feedback only.</li>
 *   <li>Updates carry the version the person saw; a stale one is refused with 409.</li>
 *   <li>Staff-only notes are never sent to the raiser.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SupportDeskService {

    public enum Kind { ISSUE, FEEDBACK }

    public static final String ISSUE_DESK = "issue_desk.view", FEEDBACK_DESK = "feedback_desk.view", SLA_ADMIN = "support_sla.edit";

    static final Map<String, Set<String>> ISSUE_FLOW = Map.of(
        "NEW", Set.of("ASSIGNED", "IN_PROGRESS", "WAITING_ON_USER", "RESOLVED", "CLOSED"),
        "ASSIGNED", Set.of("IN_PROGRESS", "WAITING_ON_USER", "RESOLVED"),
        "IN_PROGRESS", Set.of("WAITING_ON_USER", "RESOLVED"),
        "WAITING_ON_USER", Set.of("IN_PROGRESS", "RESOLVED"),
        "RESOLVED", Set.of("CLOSED"),
        "REOPENED", Set.of("ASSIGNED", "IN_PROGRESS", "WAITING_ON_USER", "RESOLVED"),
        "CLOSED", Set.of());
    static final Map<String, Set<String>> FEEDBACK_FLOW = Map.of(
        "SUBMITTED", Set.of("UNDER_REVIEW"),
        "UNDER_REVIEW", Set.of("PLANNED", "DECLINED"),
        "PLANNED", Set.of("RELEASED"),
        "RELEASED", Set.of("CLOSED"),
        "DECLINED", Set.of("CLOSED"),
        "CLOSED", Set.of());
    static final Set<String> IMPACTS = Set.of("MANY_BLOCKED", "BLOCKED", "WORKAROUND", "COSMETIC", "SECURITY");
    /** The supplied Excel templates' lists first (Lists sheet), then this application's own screens. */
    static final List<String> MODULES = List.of("Login", "Dashboard", "Orders", "Charts", "Reports", "Payments", "Training", "Profile",
        "Stock Upload", "Qualified Stocks", "Strategy Builder", "Backtesting", "Paper Trading", "Trade Journal", "Market Data", "Broker", "Data Hub", "Other");
    static final List<String> CATEGORIES = List.of("Suggestion", "Appreciation", "Usability", "Feature request", "Training content", "Complaint");
    /** The issue template's impact wording, and the one this screen adds (design: data or security risk is P1). */
    static final Map<String, String> IMPACT_LABELS = new LinkedHashMap<>(Map.of(
        "Many users cannot work", "MANY_BLOCKED", "I cannot trade or work", "BLOCKED",
        "Partly working, I have a workaround", "WORKAROUND", "Cosmetic or minor", "COSMETIC", "Data or security risk", "SECURITY"));

    private final JdbcTemplate jdbc;
    private final PermissionService permissions;
    private final NotificationCenterService notices;
    private final MarketCalendarService calendar;
    private final AuditLog audit;

    SupportSla sla() { return new SupportSla(calendar::isTradingDay); }

    // ── Options ──────────────────────────────────────────────────────────────

    public Map<String, Object> options(User u) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("modules", MODULES);
        m.put("categories", CATEGORIES);
        List<Map<String, String>> impacts = new ArrayList<>();
        IMPACT_LABELS.forEach((label, code) -> impacts.add(opt(code, label)));
        m.put("impacts", impacts);
        m.put("policies", policies());
        m.put("issue_desk", has(u, ISSUE_DESK));
        m.put("feedback_desk", has(u, FEEDBACK_DESK));
        return m;
    }

    private static Map<String, String> opt(String v, String l) { return Map.of("value", v, "label", l); }

    // ── Create ───────────────────────────────────────────────────────────────

    @Transactional
    public Map<String, Object> createIssue(User u, Map<String, Object> b) { return createIssue(u, u, b); }

    /** {@code actor} files it; {@code u} raised it (the same person, except for a desk's Excel import). */
    @Transactional
    public Map<String, Object> createIssue(User actor, User u, Map<String, Object> b) {
        String module = req(b, "module", 80), title = req(b, "title", 160), description = req(b, "description", 5000), impact = str(b.get("impact"));
        if (!IMPACTS.contains(impact)) throw new SupportException(400, "SUP-010", "Choose the impact.");
        String priority = SupportSla.suggestPriority(impact);
        Map<String, Object> policy = policy(priority);
        boolean allDay = "24x7".equals(policy.get("calendar"));
        Instant now = Instant.now();
        SupportSla s = sla();
        String ref = nextRef("SI");
        Long id = jdbc.queryForObject("INSERT INTO support_tickets (ticket_id, ref_no, user_id, institution_id, category, subject, title, description, priority, status, "
                + "impact, steps, observed_at, page_url, client_info, is_sample, response_due, resolution_due, created_at, updated_at) "
                + "VALUES (?,?,?,?,?,?,?,?,?, 'NEW', ?,?,?,?,?,?,?,?,?,?) RETURNING id", Long.class,
            ref, ref, u.getId().intValue(), inst(u), module, title, title, description, priority, impact,
            opt(b, "steps", 3000), opt(b, "observedAt", 40), opt(b, "pageUrl", 300), opt(b, "clientInfo", 300), bool(b.get("sample")),
            ts(s.add(now, num(policy.get("response_min")), allDay)), ts(s.add(now, num(policy.get("resolution_min")), allDay)), DateUtil.now(), DateUtil.now());
        history(Kind.ISSUE, id, null, "NEW", actor.getId(), actor == u ? null : "Imported from Excel by " + actor.getName());
        notices.notify(deskHolders(Kind.ISSUE), "ISSUE_NEW", "New system issue " + ref + " (" + priority + ")", title, "/admin/issue-desk?open=" + id);
        notices.notify(u.getId(), "ISSUE_RECEIVED", "We received " + ref, "Suggested priority " + priority + ". You can follow it in My Requests.", "/support/requests?open=ISSUE-" + id);
        return Map.of("id", id, "ref_no", ref, "priority", priority);
    }

    @Transactional
    public Map<String, Object> createFeedback(User u, Map<String, Object> b) { return createFeedback(u, u, b); }

    @Transactional
    public Map<String, Object> createFeedback(User actor, User u, Map<String, Object> b) {
        String category = req(b, "category", 60), module = req(b, "module", 80), title = req(b, "title", 160), description = req(b, "description", 5000);
        int given = num(b.get("rating"));
        // The older Feedback form has no rating: it is stored as not given, never as a made-up score.
        Integer rating = given == 0 && bool(b.get("ratingOptional")) ? null : Integer.valueOf(given);
        if (rating != null && (rating < 1 || rating > 5)) throw new SupportException(400, "SUP-011", "Give a rating from 1 to 5.");
        String ref = nextRef("FB");
        Long id = jdbc.queryForObject("INSERT INTO feedback (user_id, institution_id, section, sub_section, message, priority, status, rating, ref_no, category, title, is_sample, created_at, updated_at) "
                + "VALUES (?,?,?,?,?, 'Medium', 'SUBMITTED', ?,?,?,?,?,?,?) RETURNING id", Long.class,
            u.getId().intValue(), inst(u), module, opt(b, "suggestion", 2000), description, rating, ref, category, title, bool(b.get("sample")), DateUtil.now(), DateUtil.now());
        history(Kind.FEEDBACK, id, null, "SUBMITTED", actor.getId(), actor == u ? null : "Imported from Excel by " + actor.getName());
        notices.notify(deskHolders(Kind.FEEDBACK), "FEEDBACK_NEW", "New feedback " + ref, title, "/admin/feedback-desk?open=" + id);
        notices.notify(u.getId(), "FEEDBACK_RECEIVED", "Thank you: we received " + ref, "We acknowledge feedback within one business day.", "/support/requests?open=FEEDBACK-" + id);
        return Map.of("id", id, "ref_no", ref);
    }

    /** SI-YYMM-NNNN / FB-YYMM-NNNN, numbered per month without gaps between two people at once. */
    String nextRef(String kind) {
        String prefix = kind + "-" + DateUtil.todayDate().toString().substring(2, 7).replace("-", "");
        Integer n = jdbc.queryForObject("INSERT INTO support_ref_counter (prefix, last_no) VALUES (?, 1) "
            + "ON CONFLICT (prefix) DO UPDATE SET last_no = support_ref_counter.last_no + 1 RETURNING last_no", Integer.class, prefix);
        return prefix + "-" + String.format("%04d", n == null ? 1 : n);
    }

    // ── Visibility ───────────────────────────────────────────────────────────

    public boolean has(User u, String perm) { return permissions.of(u).contains(perm); }

    public static String deskPerm(Kind k) { return k == Kind.ISSUE ? ISSUE_DESK : FEEDBACK_DESK; }

    /** The rows this person may see, as a condition on alias t. The desk sees the whole queue unless {@code ownView}. */
    String scope(User u, Kind k, boolean ownView, List<Object> args) {
        if (!ownView && has(u, deskPerm(k))) return "TRUE";
        String role = PermissionService.roleOf(u);
        if ("INSTITUTE".equals(role) && u.getInstitutionId() != null) { args.add(u.getInstitutionId().intValue()); return "t.institution_id = ?"; }
        if ("FACILITATOR".equals(role)) { args.add(u.getId().intValue()); args.add(u.getId()); return "(t.user_id = ? OR t.user_id IN (SELECT id FROM users WHERE parent_user_id = ?))"; }
        args.add(u.getId().intValue());
        return "t.user_id = ?";
    }

    private static String table(Kind k) { return k == Kind.ISSUE ? "support_tickets" : "feedback"; }

    private Map<String, Object> visible(User u, Kind k, long id) {
        List<Object> args = new ArrayList<>();
        String where = scope(u, k, false, args);
        args.add(0, id);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT t.*, ru.name AS raised_by_name, au.name AS assigned_name FROM " + table(k) + " t "
            + "LEFT JOIN users ru ON ru.id = t.user_id LEFT JOIN users au ON au.id = t.assigned_to WHERE t.id = ? AND " + where, args.toArray());
        if (rows.isEmpty()) throw new SupportException(404, "SUP-404", "That request was not found.");
        return rows.get(0);
    }

    // ── Track my requests ────────────────────────────────────────────────────

    public Map<String, Object> mine(User u) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Kind k : Kind.values()) {
            List<Object> args = new ArrayList<>();
            String where = scope(u, k, true, args);
            String cols = k == Kind.ISSUE
                ? "t.id, t.ref_no, t.title, t.category AS module, t.priority, t.status, t.created_at, t.response_due, t.resolution_due, t.sla_paused_at, t.first_response_at, t.user_id, ru.name AS raised_by_name"
                : "t.id, t.ref_no, t.title, t.category, t.section AS module, t.rating, t.status, t.created_at, t.user_id, ru.name AS raised_by_name";
            List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + cols + " FROM " + table(k) + " t LEFT JOIN users ru ON ru.id = t.user_id WHERE "
                + where + " ORDER BY t.id DESC LIMIT 200", args.toArray());
            if (k == Kind.ISSUE) rows.forEach(this::timeLeft);
            out.put(k == Kind.ISSUE ? "issues" : "feedback", rows);
        }
        return out;
    }

    public Map<String, Object> detail(User u, Kind k, long id) {
        Map<String, Object> t = visible(u, k, id);
        boolean desk = has(u, deskPerm(k));
        if (k == Kind.ISSUE) timeLeft(t);
        List<Map<String, Object>> messages = jdbc.queryForList("SELECT m.id, m.message, m.is_internal, m.created_at, m.sender_id, su.name AS sender_name "
            + "FROM ticket_messages m LEFT JOIN users su ON su.id = m.sender_id WHERE m.parent_type = ? AND m.ticket_id = ? "
            + (desk ? "" : "AND COALESCE(m.is_internal, 0) = 0 ") + "ORDER BY m.id", k.name(), (int) id);
        List<Map<String, Object>> timeline = jdbc.queryForList("SELECT h.from_status, h.to_status, h.reason, h.changed_at, cu.name AS changed_by_name "
            + "FROM support_status_history h LEFT JOIN users cu ON cu.id = h.changed_by WHERE h.parent_type = ? AND h.parent_id = ? ORDER BY h.id", k.name(), id);
        boolean raiser = Objects.equals(num(t.get("user_id")), u.getId().intValue());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", k.name());
        out.put("ticket", t);
        out.put("messages", messages);
        out.put("timeline", timeline);
        out.put("desk", desk);
        out.put("me_id", u.getId());
        out.put("can_reopen", k == Kind.ISSUE && raiser && canReopen(t));
        out.put("can_rate", k == Kind.ISSUE && raiser && Set.of("RESOLVED", "CLOSED").contains(str(t.get("status"))) && t.get("satisfaction_rating") == null);
        out.put("next", (k == Kind.ISSUE ? ISSUE_FLOW : FEEDBACK_FLOW).getOrDefault(str(t.get("status")), Set.of()).stream().sorted().toList());
        return out;
    }

    @Transactional
    public void comment(User u, Kind k, long id, String body, boolean internal) {
        Map<String, Object> t = visible(u, k, id);
        String text = body == null ? "" : body.trim();
        if (text.isEmpty() || text.length() > 5000) throw new SupportException(400, "SUP-012", "Write a reply of up to 5,000 characters.");
        boolean desk = has(u, deskPerm(k));
        if (internal && !desk) throw new SupportException(403, "SUP-403", "Only the desk can add staff notes.");
        jdbc.update("INSERT INTO ticket_messages (ticket_id, sender_id, message, is_internal, created_at, parent_type) VALUES (?,?,?,?,?,?)",
            (int) id, u.getId().intValue(), text, internal ? 1 : 0, DateUtil.now(), k.name());
        String ref = str(t.get("ref_no"));
        if (desk && !internal) {
            if (k == Kind.ISSUE && t.get("first_response_at") == null) jdbc.update("UPDATE support_tickets SET first_response_at = ?, updated_at = ? WHERE id = ?", DateUtil.now(), DateUtil.now(), id);
            notices.notify(longOf(t.get("user_id")), k.name() + "_REPLY", "Reply on " + ref, cut(text, 140), "/support/requests?open=" + k.name() + "-" + id);
        } else if (!desk) {
            if (k == Kind.ISSUE && "WAITING_ON_USER".equals(str(t.get("status")))) move(u, Kind.ISSUE, t, "IN_PROGRESS", "The raiser replied.");
            Long to = longOf(t.get("assigned_to"));
            notices.notify(to != null ? List.of(to) : deskHolders(k), k.name() + "_REPLY", "Raiser replied on " + ref, cut(text, 140),
                (k == Kind.ISSUE ? "/admin/issue-desk?open=" : "/admin/feedback-desk?open=") + id);
        }
    }

    @Transactional
    public void reopen(User u, long id, String reason) {
        Map<String, Object> t = visible(u, Kind.ISSUE, id);
        if (!Objects.equals(num(t.get("user_id")), u.getId().intValue())) throw new SupportException(403, "SUP-403", "Only the person who raised it can reopen it.");
        if (!canReopen(t)) throw new SupportException(409, "SUP-020", "It can be reopened only within 7 days of being resolved.");
        Map<String, Object> policy = policy(str(t.get("priority")));
        boolean allDay = "24x7".equals(policy.get("calendar"));
        jdbc.update("UPDATE support_tickets SET status = 'REOPENED', reopen_count = reopen_count + 1, resolved_at = NULL, resolution_due = ?, escalated_at = NULL, "
            + "due_soon_sent_at = NULL, version = version + 1, updated_at = ? WHERE id = ?", ts(sla().add(Instant.now(), num(policy.get("resolution_min")), allDay)), DateUtil.now(), id);
        history(Kind.ISSUE, id, str(t.get("status")), "REOPENED", u.getId(), cut(reason, 500));
        Long to = longOf(t.get("assigned_to"));
        notices.notify(to != null ? List.of(to) : deskHolders(Kind.ISSUE), "ISSUE_REOPENED", str(t.get("ref_no")) + " was reopened", cut(reason, 140), "/admin/issue-desk?open=" + id);
    }

    @Transactional
    public void rate(User u, long id, int score) {
        Map<String, Object> t = visible(u, Kind.ISSUE, id);
        if (!Objects.equals(num(t.get("user_id")), u.getId().intValue())) throw new SupportException(403, "SUP-403", "Only the person who raised it can rate it.");
        if (score < 1 || score > 5) throw new SupportException(400, "SUP-013", "Give a score from 1 to 5.");
        if (!Set.of("RESOLVED", "CLOSED").contains(str(t.get("status")))) throw new SupportException(409, "SUP-021", "It can be rated once it is resolved.");
        jdbc.update("UPDATE support_tickets SET satisfaction_rating = ?, updated_at = ? WHERE id = ?", score, DateUtil.now(), id);
    }

    static boolean canReopen(Map<String, Object> t) {
        if (!"RESOLVED".equals(str(t.get("status"))) && !"CLOSED".equals(str(t.get("status")))) return false;
        LocalDateTime at = parse(str(t.get("resolved_at")));
        return at != null && !at.plusDays(7).isBefore(LocalDateTime.now(SupportSla.IST));
    }

    // ── Desks ────────────────────────────────────────────────────────────────

    private void requireDesk(User u, Kind k) {
        if (!has(u, deskPerm(k))) throw new SupportException(403, "SUP-403", k == Kind.ISSUE ? "The System Issue desk is not open to this login." : "The Feedback desk is not open to this login.");
    }

    public Map<String, Object> issueDesk(User u) {
        requireDesk(u, Kind.ISSUE);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT t.id, t.ref_no, t.title, t.category AS module, t.priority, t.status, t.assigned_to, au.name AS assigned_name, "
            + "t.user_id, ru.name AS raised_by_name, ru.role_code AS raised_by_role, t.created_at, t.response_due, t.resolution_due, t.sla_paused_at, t.first_response_at, "
            + "t.escalated_at, t.is_sample, t.version FROM support_tickets t LEFT JOIN users ru ON ru.id = t.user_id LEFT JOIN users au ON au.id = t.assigned_to "
            + "WHERE t.status <> 'CLOSED' OR t.updated_at >= ? ORDER BY t.id DESC LIMIT 500", DateUtil.todayDate().toString());
        rows.forEach(this::timeLeft);
        rows.sort(Comparator.comparing((Map<String, Object> r) -> "CLOSED".equals(r.get("status")) || "RESOLVED".equals(r.get("status")) ? 1 : 0)
            .thenComparing(r -> r.get("minutes_left") == null ? Long.MAX_VALUE : ((Number) r.get("minutes_left")).longValue()));
        Map<String, Object> kpi = new LinkedHashMap<>();
        kpi.put("unassigned", rows.stream().filter(r -> r.get("assigned_to") == null && Set.of("NEW", "REOPENED").contains(r.get("status"))).count());
        kpi.put("due_within_hour", rows.stream().filter(r -> Boolean.FALSE.equals(r.get("breached")) && r.get("minutes_left") != null && ((Number) r.get("minutes_left")).longValue() <= 60).count());
        kpi.put("breached", rows.stream().filter(r -> Boolean.TRUE.equals(r.get("breached"))).count());
        kpi.put("closed_today", rows.stream().filter(r -> "CLOSED".equals(r.get("status"))).count());
        return Map.of("rows", rows, "kpi", kpi, "me_id", u.getId());
    }

    public Map<String, Object> feedbackDesk(User u) {
        requireDesk(u, Kind.FEEDBACK);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT t.id, t.ref_no, t.title, t.category, t.section AS module, t.rating, t.status, t.assigned_to, au.name AS assigned_name, "
            + "t.user_id, ru.name AS raised_by_name, ru.role_code AS raised_by_role, t.created_at, t.is_sample, t.version FROM feedback t "
            + "LEFT JOIN users ru ON ru.id = t.user_id LEFT JOIN users au ON au.id = t.assigned_to ORDER BY (t.status = 'CLOSED'), t.id DESC LIMIT 500");
        Map<String, Object> kpi = new LinkedHashMap<>();
        for (String s : List.of("SUBMITTED", "UNDER_REVIEW", "PLANNED", "RELEASED")) kpi.put(s.toLowerCase(Locale.ROOT), rows.stream().filter(r -> s.equals(r.get("status"))).count());
        OptionalDouble avg = rows.stream().filter(r -> !Boolean.TRUE.equals(r.get("is_sample")) && r.get("rating") != null).mapToInt(r -> ((Number) r.get("rating")).intValue()).average();
        kpi.put("average_rating", avg.isPresent() ? Math.round(avg.getAsDouble() * 10) / 10.0 : null);
        return Map.of("rows", rows, "kpi", kpi, "me_id", u.getId());
    }

    /** Assign, move, re-prioritise. {@code version} is the one the person saw; a later change refuses this one (409). */
    @Transactional
    public Map<String, Object> update(User u, Kind k, long id, Map<String, Object> b) {
        requireDesk(u, k);
        Map<String, Object> t = visible(u, k, id);
        int version = num(b.get("version"));
        if (version != num(t.get("version"))) throw new SupportException(409, "SUP-409", "Someone changed this request after you opened it. Reload it and try again.");
        String reason = str(b.get("reason")).trim();
        if (bool(b.get("assignToMe"))) {
            jdbc.update("UPDATE " + table(k) + " SET assigned_to = ?, updated_at = ? WHERE id = ?", u.getId().intValue(), DateUtil.now(), id);
            if (k == Kind.ISSUE && Set.of("NEW", "REOPENED").contains(str(t.get("status")))) { move(u, k, t, "ASSIGNED", null); t = visible(u, k, id); }
            else if (k == Kind.FEEDBACK && "SUBMITTED".equals(str(t.get("status")))) { move(u, k, t, "UNDER_REVIEW", null); t = visible(u, k, id); }
        }
        String priority = str(b.get("priority"));
        if (k == Kind.ISSUE && !priority.isEmpty() && !priority.equals(str(t.get("priority")))) {
            if (!Set.of("P1", "P2", "P3", "P4").contains(priority)) throw new SupportException(400, "SUP-014", "Priority is P1, P2, P3 or P4.");
            if (reason.length() < 5) throw new SupportException(400, "SUP-015", "Give a reason of at least 5 characters for the new priority.");
            Map<String, Object> policy = policy(priority);
            boolean allDay = "24x7".equals(policy.get("calendar"));
            Instant created = instantOf(str(t.get("created_at")));
            SupportSla s = sla();
            jdbc.update("UPDATE support_tickets SET priority = ?, response_due = ?, resolution_due = ?, escalated_at = NULL, due_soon_sent_at = NULL, updated_at = ? WHERE id = ?",
                priority, ts(s.add(created, num(policy.get("response_min")), allDay)), ts(s.add(created, num(policy.get("resolution_min")), allDay)), DateUtil.now(), id);
            history(k, id, str(t.get("status")), str(t.get("status")), u.getId(), "Priority " + t.get("priority") + " → " + priority + ": " + reason);
            audit.record(u, "SUPPORT_PRIORITY", "support_ticket", id, str(t.get("ref_no")), null, Map.of("from", str(t.get("priority")), "to", priority, "reason", reason));
        }
        String status = str(b.get("status"));
        if (!status.isEmpty() && !status.equals(str(t.get("status")))) {
            if (k == Kind.FEEDBACK && "DECLINED".equals(status) && reason.length() < 5) throw new SupportException(400, "SUP-016", "Give the reason for declining (at least 5 characters).");
            if (k == Kind.ISSUE && "RESOLVED".equals(status) && str(b.get("resolution")).trim().length() < 5) throw new SupportException(400, "SUP-017", "Write what was done (at least 5 characters).");
            if (k == Kind.ISSUE && "RESOLVED".equals(status)) jdbc.update("UPDATE support_tickets SET resolution = ? WHERE id = ?", cut(str(b.get("resolution")).trim(), 3000), id);
            if (k == Kind.FEEDBACK && "DECLINED".equals(status)) jdbc.update("UPDATE feedback SET decision_reason = ? WHERE id = ?", cut(reason, 1000), id);
            move(u, k, visible(u, k, id), status, reason.isEmpty() ? null : reason);
        }
        jdbc.update("UPDATE " + table(k) + " SET version = version + 1 WHERE id = ?", id);
        return detail(u, k, id);
    }

    /** One status move, checked against the flow, with its SLA pause/resume, history row and notice to the raiser. */
    void move(User u, Kind k, Map<String, Object> t, String to, String reason) {
        String from = str(t.get("status"));
        if (!(k == Kind.ISSUE ? ISSUE_FLOW : FEEDBACK_FLOW).getOrDefault(from, Set.of()).contains(to))
            throw new SupportException(409, "SUP-022", "A request that is " + label(from) + " cannot move to " + label(to) + ".");
        long id = ((Number) t.get("id")).longValue();
        if (k == Kind.ISSUE) {
            SupportSla s = sla();
            boolean allDay = "24x7".equals(policy(str(t.get("priority"))).get("calendar"));
            Instant now = Instant.now();
            if ("WAITING_ON_USER".equals(to)) {
                // Pause: keep the minutes left on each clock.
                jdbc.update("UPDATE support_tickets SET sla_paused_at = ?, sla_left_response_min = ?, sla_left_resolution_min = ? WHERE id = ?", ts(now),
                    t.get("first_response_at") == null && t.get("response_due") != null ? (int) Math.max(0, s.between(now, toInstant(t.get("response_due")), allDay)) : null,
                    t.get("resolution_due") == null ? null : (int) Math.max(0, s.between(now, toInstant(t.get("resolution_due")), allDay)), id);
            } else if ("WAITING_ON_USER".equals(from)) {
                // Resume: due again from now with what was left.
                Integer leftR = t.get("sla_left_response_min") == null ? null : num(t.get("sla_left_response_min"));
                Integer leftS = t.get("sla_left_resolution_min") == null ? null : num(t.get("sla_left_resolution_min"));
                jdbc.update("UPDATE support_tickets SET sla_paused_at = NULL, response_due = COALESCE(?, response_due), resolution_due = COALESCE(?, resolution_due) WHERE id = ?",
                    leftR == null ? null : ts(s.add(now, leftR, allDay)), leftS == null ? null : ts(s.add(now, leftS, allDay)), id);
            }
            if ("RESOLVED".equals(to)) jdbc.update("UPDATE support_tickets SET resolved_at = ?, first_response_at = COALESCE(first_response_at, ?) WHERE id = ?", DateUtil.now(), DateUtil.now(), id);
            if ("IN_PROGRESS".equals(to) || "ASSIGNED".equals(to)) jdbc.update("UPDATE support_tickets SET first_response_at = COALESCE(first_response_at, ?) WHERE id = ?", DateUtil.now(), id);
        }
        jdbc.update("UPDATE " + table(k) + " SET status = ?, updated_at = ? WHERE id = ?", to, DateUtil.now(), id);
        history(k, id, from, to, u == null ? null : u.getId(), reason);
        Long raiser = longOf(t.get("user_id"));
        if (u == null || !Objects.equals(raiser, u.getId())) {
            String note = "RESOLVED".equals(to) ? "Please confirm, or reopen it within 7 days. You can also rate the help you got."
                : "WAITING_ON_USER".equals(to) ? "The desk needs a reply from you; the clock is paused until you answer." : "Now " + label(to) + ".";
            notices.notify(raiser, k.name() + "_STATUS", str(t.get("ref_no")) + ": " + label(to), note, "/support/requests?open=" + k.name() + "-" + id);
        }
    }

    // ── SLA policy ───────────────────────────────────────────────────────────

    public List<Map<String, Object>> policies() {
        return jdbc.queryForList("SELECT priority, label, response_min, resolution_min, calendar, updated_at FROM support_sla_policy ORDER BY priority");
    }

    Map<String, Object> policy(String priority) {
        return jdbc.queryForList("SELECT * FROM support_sla_policy WHERE priority = ?", priority).stream().findFirst()
            .orElse(Map.of("response_min", 240, "resolution_min", 1080, "calendar", "BUSINESS"));
    }

    @Transactional
    public List<Map<String, Object>> savePolicy(User u, String priority, Map<String, Object> b) {
        if (!has(u, SLA_ADMIN)) throw new SupportException(403, "SUP-403", "Only the Super Admin changes response targets.");
        int resp = num(b.get("response_min")), resol = num(b.get("resolution_min"));
        String cal = str(b.get("calendar"));
        if (resp < 1 || resol < resp || resol > 60 * 24 * 30 || !Set.of("24x7", "BUSINESS").contains(cal))
            throw new SupportException(400, "SUP-018", "Response must be at least 1 minute, resolution no shorter than response and at most 30 days.");
        if (jdbc.update("UPDATE support_sla_policy SET response_min = ?, resolution_min = ?, calendar = ?, updated_by = ?, updated_at = now() WHERE priority = ?", resp, resol, cal, u.getId(), priority) == 0)
            throw new SupportException(404, "SUP-404", "No such priority.");
        audit.record(u, "SUPPORT_SLA", "support_sla_policy", null, priority, null, Map.of("response_min", resp, "resolution_min", resol, "calendar", cal));
        return policies();
    }

    // ── Jobs: due soon, breach escalation, auto-close ───────────────────────

    /** Every minute: each alert once. A P1 with no response is escalated when its 15 minutes run out. */
    @Scheduled(fixedDelay = 60_000, initialDelay = 90_000)
    public void tick() {
        try { escalate(Instant.now()); autoClose(); } catch (Exception e) { log.warn("[SupportDesk] SLA check failed: {}", e.getMessage()); }
    }

    int escalate(Instant now) {
        int sent = 0;
        List<Map<String, Object>> open = jdbc.queryForList("SELECT id, ref_no, title, priority, assigned_to, created_at, response_due, resolution_due, first_response_at, "
            + "due_soon_sent_at, escalated_at FROM support_tickets WHERE status NOT IN ('RESOLVED', 'CLOSED', 'WAITING_ON_USER') AND is_sample = FALSE");
        for (Map<String, Object> t : open) {
            long id = ((Number) t.get("id")).longValue();
            Instant resp = toInstant(t.get("response_due")), resol = toInstant(t.get("resolution_due"));
            boolean responseBreached = t.get("first_response_at") == null && resp != null && now.isAfter(resp);
            boolean resolutionBreached = resol != null && now.isAfter(resol);
            if ((responseBreached || resolutionBreached) && t.get("escalated_at") == null) {
                if (jdbc.update("UPDATE support_tickets SET escalated_at = ? WHERE id = ? AND escalated_at IS NULL", ts(now), id) == 1) {
                    Set<Long> to = new LinkedHashSet<>(superAdmins());
                    to.addAll(deskHolders(Kind.ISSUE));
                    notices.notify(to, "ISSUE_BREACHED", "SLA breached: " + t.get("ref_no") + " (" + t.get("priority") + ")",
                        (responseBreached ? "No first response in time. " : "Not resolved in time. ") + str(t.get("title")), "/admin/issue-desk?open=" + id);
                    sent++;
                }
            } else if (!responseBreached && !resolutionBreached && t.get("due_soon_sent_at") == null && resol != null) {
                Instant created = instantOf(str(t.get("created_at")));
                long total = Math.max(1, resol.getEpochSecond() - created.getEpochSecond()), used = now.getEpochSecond() - created.getEpochSecond();
                if (used * 4 >= total * 3 && jdbc.update("UPDATE support_tickets SET due_soon_sent_at = ? WHERE id = ? AND due_soon_sent_at IS NULL", ts(now), id) == 1) {
                    Long a = longOf(t.get("assigned_to"));
                    notices.notify(a != null ? List.of(a) : deskHolders(Kind.ISSUE), "ISSUE_DUE_SOON", "Due soon: " + t.get("ref_no") + " (" + t.get("priority") + ")",
                        "75% of the time is used. " + str(t.get("title")), "/admin/issue-desk?open=" + id);
                    sent++;
                }
            }
        }
        return sent;
    }

    /** Resolved for 3 business days without a reopen: closed. */
    int autoClose() {
        int n = 0;
        SupportSla s = sla();
        Instant now = Instant.now();
        for (Map<String, Object> t : jdbc.queryForList("SELECT id, ref_no, user_id, status, resolved_at, priority FROM support_tickets WHERE status = 'RESOLVED' AND resolved_at IS NOT NULL")) {
            Instant at = instantOf(str(t.get("resolved_at")));
            if (s.between(at, now, false) >= 3L * SupportSla.DAY_MINUTES) { move(null, Kind.ISSUE, t, "CLOSED", "Closed automatically after 3 business days."); n++; }
        }
        return n;
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    /** Minutes left on the clock that matters (first response until answered, then resolution); paused shows no count. */
    void timeLeft(Map<String, Object> r) {
        String status = str(r.get("status"));
        boolean paused = r.get("sla_paused_at") != null;
        Instant due = r.get("first_response_at") == null && r.get("response_due") != null ? toInstant(r.get("response_due")) : toInstant(r.get("resolution_due"));
        r.put("paused", paused);
        if (Set.of("RESOLVED", "CLOSED").contains(status) || paused || due == null) { r.put("minutes_left", null); r.put("breached", false); return; }
        long left = ChronoUnit.MINUTES.between(Instant.now(), due);
        r.put("minutes_left", left);
        r.put("breached", left < 0);
        r.put("clock", r.get("first_response_at") == null ? "RESPONSE" : "RESOLUTION");
    }

    private void history(Kind k, long id, String from, String to, Long by, String reason) {
        jdbc.update("INSERT INTO support_status_history (parent_type, parent_id, from_status, to_status, changed_by, reason) VALUES (?,?,?,?,?,?)", k.name(), id, from, to, by, reason);
    }

    List<Long> deskHolders(Kind k) {
        return jdbc.queryForList("SELECT id FROM users WHERE status = 'active' AND (role_code IN ('SUPER_ADMIN', 'ADMIN') "
            + "OR id IN (SELECT user_id FROM acl_user_templates WHERE template_code = ?)) ORDER BY id LIMIT 50", Long.class, k == Kind.ISSUE ? "ISSUE_DESK" : "FEEDBACK_DESK");
    }

    private List<Long> superAdmins() { return jdbc.queryForList("SELECT id FROM users WHERE status = 'active' AND role_code = 'SUPER_ADMIN' ORDER BY id LIMIT 20", Long.class); }

    static String label(String status) {
        return switch (status == null ? "" : status) {
            case "NEW" -> "New"; case "ASSIGNED" -> "Assigned"; case "IN_PROGRESS" -> "In progress"; case "WAITING_ON_USER" -> "Waiting on you";
            case "RESOLVED" -> "Resolved"; case "CLOSED" -> "Closed"; case "REOPENED" -> "Reopened"; case "SUBMITTED" -> "Submitted";
            case "UNDER_REVIEW" -> "Under review"; case "PLANNED" -> "Planned"; case "RELEASED" -> "Released"; case "DECLINED" -> "Declined";
            default -> status;
        };
    }

    private static Integer inst(User u) { return u.getInstitutionId() == null ? null : u.getInstitutionId().intValue(); }
    private static Timestamp ts(Instant i) { return i == null ? null : Timestamp.from(i); }
    static String str(Object o) { return o == null ? "" : String.valueOf(o); }
    static int num(Object o) { if (o instanceof Number n) return n.intValue(); try { return Integer.parseInt(str(o).trim()); } catch (Exception e) { return 0; } }
    private static Long longOf(Object o) { return o instanceof Number n ? n.longValue() : null; }
    private static boolean bool(Object o) { return o instanceof Boolean b ? b : "true".equalsIgnoreCase(str(o)); }
    private static String cut(String s, int n) { return s == null ? null : s.length() <= n ? s : s.substring(0, n - 1) + "…"; }

    private static String req(Map<String, Object> b, String key, int max) {
        String v = str(b.get(key)).trim();
        if (v.isEmpty()) throw new SupportException(400, "SUP-001", "Fill in " + key.replaceAll("([A-Z])", " $1").toLowerCase(Locale.ROOT) + ".");
        if (v.length() > max) throw new SupportException(400, "SUP-002", key + " is longer than " + max + " characters.");
        return v;
    }

    private static String opt(Map<String, Object> b, String key, int max) { String v = str(b.get(key)).trim(); return v.isEmpty() ? null : cut(v, max); }

    static LocalDateTime parse(String s) {
        if (s == null || s.isBlank()) return null;
        try { return LocalDateTime.parse(s.trim().replace(' ', 'T').substring(0, Math.min(19, s.trim().length()))); } catch (Exception e) { return null; }
    }

    /** Stored text times are IST wall-clock (DateUtil.now()). */
    static Instant instantOf(String s) { LocalDateTime t = parse(s); return t == null ? Instant.now() : t.atZone(SupportSla.IST).toInstant(); }

    static Instant toInstant(Object o) {
        if (o == null) return null;
        if (o instanceof Timestamp t) return t.toInstant();
        if (o instanceof java.time.OffsetDateTime t) return t.toInstant();
        if (o instanceof Instant i) return i;
        return instantOf(str(o));
    }
}
