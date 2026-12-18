package com.traderakshak.service.registration;

import com.traderakshak.entity.User;
import com.traderakshak.exception.TradeRakshakException;
import com.traderakshak.security.AccessGuard;
import com.traderakshak.security.PermissionService;
import com.traderakshak.service.AuditLog;
import com.traderakshak.service.support.NotificationCenterService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Demo booking from the sign-in page: a slot in the next 14 days (Monday to Saturday, four a day,
 * India time), confirmed only after a code sent to the email or the mobile. One live booking per slot,
 * held by a unique index, so two people can never get the same slot. The booker can move or cancel
 * it with the reference and a new code. Reminders go one day and one hour before.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DemoBookingService {

    public static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    public static final List<LocalTime> SLOT_TIMES = List.of(LocalTime.of(10, 0), LocalTime.of(12, 0), LocalTime.of(15, 0), LocalTime.of(17, 0));
    public static final int DAYS = 14;
    public static final Duration SLOT_LENGTH = Duration.ofMinutes(45);
    public static final Duration LEAD = Duration.ofHours(2);           // a slot closer than this is not offered
    public static final Duration MANAGE_WINDOW = Duration.ofMinutes(15);
    public static final List<String> STATUSES = List.of("REQUESTED", "CONFIRMED", "COMPLETED", "NO_SHOW", "CANCELLED");
    static final DateTimeFormatter SHOW = DateTimeFormatter.ofPattern("EEE d MMM yyyy, h:mm a", Locale.ENGLISH);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final OtpService otp;
    private final BotCheck bot;
    private final PreAccountMessages messages;
    private final AuditLog audit;
    private final NotificationCenterService notices;
    private final PermissionService permissions;

    LocalDateTime nowIst() { return LocalDateTime.now(IST); }

    /** Every slot of the next 14 days, Monday to Saturday, after the lead time. Pure. */
    public static List<LocalDateTime> allSlots(LocalDateTime now) {
        List<LocalDateTime> out = new ArrayList<>();
        for (int d = 0; d <= DAYS; d++) {
            LocalDate day = now.toLocalDate().plusDays(d);
            if (day.getDayOfWeek() == DayOfWeek.SUNDAY) continue;
            for (LocalTime t : SLOT_TIMES) {
                LocalDateTime s = day.atTime(t);
                if (s.isAfter(now.plus(LEAD)) && s.isBefore(now.toLocalDate().plusDays(DAYS + 1).atStartOfDay())) out.add(s);
            }
        }
        return out;
    }

    /** Free slots grouped by day; taken slots are left out. */
    public List<Map<String, Object>> slots() {
        LocalDateTime now = nowIst();
        Set<LocalDateTime> taken = new HashSet<>();
        for (Timestamp t : jdbc.queryForList("SELECT slot_at FROM demo_booking WHERE status IN ('REQUESTED','CONFIRMED') AND slot_at >= ?",
                Timestamp.class, Timestamp.valueOf(now))) taken.add(t.toLocalDateTime());
        Map<LocalDate, List<Map<String, Object>>> byDay = new LinkedHashMap<>();
        for (LocalDateTime s : allSlots(now)) {
            if (taken.contains(s)) continue;
            byDay.computeIfAbsent(s.toLocalDate(), k -> new ArrayList<>())
                .add(Map.of("at", s.toString(), "label", s.format(DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH))));
        }
        List<Map<String, Object>> out = new ArrayList<>();
        byDay.forEach((d, l) -> out.add(Map.of("date", d.toString(), "label", d.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)), "slots", l)));
        return out;
    }

    private LocalDateTime slot(Object v) {
        LocalDateTime s;
        try { s = LocalDateTime.parse(RegistrationService.str(v)); } catch (Exception e) { throw new RegistrationService.FieldErrors(Map.of("slot", "Choose a time.")); }
        if (!allSlots(nowIst()).contains(s)) throw new RegistrationService.FieldErrors(Map.of("slot", "That time cannot be booked. Choose another."));
        return s;
    }

    public static Map<String, String> fieldErrors(Map<String, Object> b) {
        Map<String, String> e = new LinkedHashMap<>();
        String name = RegistrationService.str(b.get("name")).trim();
        if (name.isEmpty()) e.put("name", "Enter your name.");
        else if (name.length() > 100) e.put("name", "The name is too long.");
        if (!RegistrationService.EMAIL.matcher(RegistrationService.str(b.get("email")).trim()).matches()) e.put("email", "Enter a valid email address.");
        if (!RegistrationService.MOBILE.matcher(RegistrationService.mobile(b.get("mobile"))).matches()) e.put("mobile", "Enter a valid 10-digit Indian mobile number.");
        if (!List.of("ONLINE", "IN_PERSON").contains(RegistrationService.str(b.get("mode")).toUpperCase(Locale.ROOT))) e.put("mode", "Choose Online or In person.");
        if (RegistrationService.str(b.get("slot")).isBlank()) e.put("slot", "Choose a time.");
        if (!List.of("EMAIL", "SMS", "MOBILE").contains(RegistrationService.str(b.get("channel")).toUpperCase(Locale.ROOT))) e.put("channel", "Choose where to send the code.");
        return e;
    }

    // ── Book ─────────────────────────────────────────────────────────────────────

    @Transactional
    public Map<String, Object> start(Map<String, Object> b, String ip) {
        bot.limit("demo", ip, 10, Duration.ofHours(1));
        bot.check(RegistrationService.str(b.get("challengeToken")), RegistrationService.str(b.get("challengeAnswer")), RegistrationService.str(b.get("website")));
        Map<String, String> errors = fieldErrors(b);
        if (!errors.isEmpty()) throw new RegistrationService.FieldErrors(errors);
        LocalDateTime s = slot(b.get("slot"));
        if (taken(s, null)) throw new RegistrationService.FieldErrors(Map.of("slot", "That time was just booked. Please choose another."));
        String ch = RegistrationService.channel(RegistrationService.str(b.get("channel")));
        if (!messages.ready(ch)) throw new TradeRakshakException("DEMO-CHANNEL", "Codes cannot be sent there right now. Try the other option.");
        String email = RegistrationService.str(b.get("email")).trim().toLowerCase(Locale.ROOT), mobile = RegistrationService.mobile(b.get("mobile"));
        Timestamp dayAgo = Timestamp.from(Instant.now().minus(Duration.ofDays(1)));
        Long recent = jdbc.queryForObject("SELECT COUNT(*) FROM demo_booking_draft WHERE action = 'BOOK' AND created_at >= ? AND (lower(email) = ? OR mobile = ? OR ip = ?)",
            Long.class, dayAgo, email, mobile, ip);
        if (recent != null && recent >= 10) throw new TradeRakshakException("DEMO-LIMIT", "Too many booking tries with these details today. Please try again tomorrow.");
        String token = OtpService.token();
        Long id = jdbc.queryForObject("INSERT INTO demo_booking_draft (token_hash, action, full_name, email, mobile, mode, slot_at, channel, device_id, ip) "
            + "VALUES (?,'BOOK',?,?,?,?,?,?,?,?) RETURNING id", Long.class, OtpService.tokenHash(token),
            RegistrationService.str(b.get("name")).trim().replaceAll("\\s+", " "), email, mobile, RegistrationService.str(b.get("mode")).toUpperCase(Locale.ROOT),
            Timestamp.valueOf(s), ch, RegistrationService.cut(RegistrationService.str(b.get("deviceId")), 64), ip);
        return sent(id, "DEMO_BOOK", ch, "EMAIL".equals(ch) ? email : mobile, token);
    }

    private Map<String, Object> sent(long draftId, String purpose, String ch, String to, String token) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("token", token);
        out.put("demo", messages.demo());
        out.put("sentTo", PreAccountMessages.mask(ch, to));
        out.put("resendAfter", OtpService.RESEND_GAP.getSeconds());
        if (to != null) {
            String code = otp.issue(purpose, draftId, ch, Instant.now());
            if (!messages.code(ch, to, purpose + "_OTP", "for your demo booking", code))
                throw new TradeRakshakException("DEMO-SEND", "We could not send the code just now. Please try again in a few minutes.");
            if (messages.demo()) out.put("demoCode", code);
        } else if (messages.demo()) {
            out.put("demoCode", "No code: reference and contact do not match (demo note only)");
        }
        return out;
    }

    @Transactional
    public Map<String, Object> resend(String token, String ip) {
        bot.limit("demo-resend", ip, 20, Duration.ofHours(1));
        Map<String, Object> d = draft(token, null);
        String ch = RegistrationService.str(d.get("channel"));
        String purpose = "BOOK".equals(d.get("action")) ? "DEMO_BOOK" : "DEMO_MANAGE";
        String to = d.get("booking_id") == null && "MANAGE".equals(d.get("action")) ? null : RegistrationService.str("EMAIL".equals(ch) ? d.get("email") : d.get("mobile"));
        if (to == null) otp.issue(purpose, id(d), ch, Instant.now());   // same limits, nothing sent
        Map<String, Object> out = sent(id(d), purpose, ch, to, token);
        out.remove("token");
        return out;
    }

    // A refused code must not undo the draft's removal after too many tries; a taken slot is SlotTaken.
    @Transactional(noRollbackFor = TradeRakshakException.class)
    public Map<String, Object> confirm(String token, String code, String ip) {
        bot.limit("demo-verify", ip, 40, Duration.ofHours(1));
        Map<String, Object> d = draft(token, "BOOK");
        check("DEMO_BOOK", id(d), RegistrationService.str(d.get("channel")), code);
        LocalDateTime s = ((Timestamp) d.get("slot_at")).toLocalDateTime();
        if (!allSlots(nowIst()).contains(s)) throw new TradeRakshakException("DEMO-SLOT", "That time has passed. Please book again.");
        String ref = newRef();
        long bookingId;
        try {
            bookingId = jdbc.queryForObject("INSERT INTO demo_booking (ref_no, full_name, email, mobile, mode, slot_at, verified_by, device_id, ip) "
                + "VALUES (?,?,?,?,?,?,?,?,?) RETURNING id", Long.class, ref, d.get("full_name"), d.get("email"), d.get("mobile"), d.get("mode"),
                Timestamp.valueOf(s), d.get("channel"), d.get("device_id"), ip);
        } catch (DuplicateKeyException e) {
            throw new SlotTaken("Sorry, that time was just booked by someone else. Please choose another time.");
        }
        jdbc.update("DELETE FROM demo_booking_draft WHERE id = ?", id(d));
        Map<String, Object> b = booking(bookingId);
        audit.record(null, "DEMO_BOOKED", "demo_booking", bookingId, ref, null, Map.of("slot", s.toString(), "mode", b.get("mode")));
        tell(b, "DEMO_BOOKED", "Your TradeRakshak demo is booked: " + ref,
            "Your demo is booked for " + s.format(SHOW) + " (India time), " + modeText(b) + ". Reference: " + ref
            + ". To move or cancel it, use Book a demo > Manage booking on the sign-in page with this reference.");
        staffBell(b, "New demo booking " + ref, RegistrationService.str(b.get("full_name")) + " booked a demo for " + s.format(SHOW) + ".");
        return view(b, true);
    }

    // ── Manage ───────────────────────────────────────────────────────────────────

    /** The reference and the email or mobile used to book. The answer is the same whether they match or not. */
    @Transactional
    public Map<String, Object> manageStart(Map<String, Object> b, String ip) {
        bot.limit("demo-manage", ip, 10, Duration.ofHours(1));
        bot.check(RegistrationService.str(b.get("challengeToken")), RegistrationService.str(b.get("challengeAnswer")), RegistrationService.str(b.get("website")));
        String ref = RegistrationService.str(b.get("ref")).trim().toUpperCase(Locale.ROOT);
        String contact = RegistrationService.str(b.get("contact")).trim();
        if (ref.isEmpty() || contact.isEmpty()) throw new RegistrationService.FieldErrors(Map.of("ref", "Enter the reference and the email or mobile you booked with."));
        boolean byEmail = contact.contains("@");
        String ch = byEmail ? "EMAIL" : "SMS";
        String value = byEmail ? contact.toLowerCase(Locale.ROOT) : RegistrationService.mobile(contact);
        List<Long> ids = jdbc.queryForList("SELECT id FROM demo_booking WHERE ref_no = ? AND " + (byEmail ? "lower(email) = ?" : "mobile = ?")
            + " AND status IN ('REQUESTED','CONFIRMED')", Long.class, ref, value);
        Long bookingId = ids.isEmpty() ? null : ids.get(0);
        String token = OtpService.token();
        Long id = jdbc.queryForObject("INSERT INTO demo_booking_draft (token_hash, action, booking_id, email, mobile, channel, ip) VALUES (?,'MANAGE',?,?,?,?,?) RETURNING id",
            Long.class, OtpService.tokenHash(token), bookingId, byEmail ? value : null, byEmail ? null : value, ch, ip);
        Map<String, Object> out = sent(id, "DEMO_MANAGE", ch, bookingId == null ? null : value, token);
        out.put("message", "If the reference and the contact match a booking, we have sent a code.");
        return out;
    }

    @Transactional(noRollbackFor = TradeRakshakException.class)
    public Map<String, Object> manageVerify(String token, String code, String ip) {
        bot.limit("demo-verify", ip, 40, Duration.ofHours(1));
        Map<String, Object> d = draft(token, "MANAGE");
        if (d.get("verified_at") == null) {
            if (d.get("booking_id") == null) throw new TradeRakshakException("OTP-WRONG", OtpService.message(OtpService.Result.WRONG));
            check("DEMO_MANAGE", id(d), RegistrationService.str(d.get("channel")), code);
            jdbc.update("UPDATE demo_booking_draft SET verified_at = now() WHERE id = ?", id(d));
        }
        Map<String, Object> out = view(booking(((Number) d.get("booking_id")).longValue()), false);
        out.put("slots", slots());
        return out;
    }

    @Transactional
    public Map<String, Object> reschedule(String token, Object slotValue, String ip) {
        Map<String, Object> b = managed(token);
        LocalDateTime s = slot(slotValue);
        long id = id(b);
        LocalDateTime old = ((Timestamp) b.get("slot_at")).toLocalDateTime();
        if (s.equals(old)) throw new RegistrationService.FieldErrors(Map.of("slot", "That is the time already booked."));
        try {
            jdbc.update("UPDATE demo_booking SET slot_at = ?, status = 'REQUESTED', reminder_day_at = NULL, reminder_hour_at = NULL, updated_at = now() WHERE id = ?",
                Timestamp.valueOf(s), id);
        } catch (DuplicateKeyException e) {
            throw new SlotTaken("Sorry, that time was just booked by someone else. Please choose another time.");
        }
        b = booking(id);
        audit.record(null, "DEMO_RESCHEDULED", "demo_booking", id, RegistrationService.str(b.get("ref_no")), null, Map.of("from", old.toString(), "to", s.toString()));
        tell(b, "DEMO_RESCHEDULED", "Your TradeRakshak demo has moved: " + b.get("ref_no"),
            "Your demo " + b.get("ref_no") + " is now on " + s.format(SHOW) + " (India time), " + modeText(b) + ".");
        staffBell(b, "Demo " + b.get("ref_no") + " moved", "Moved from " + old.format(SHOW) + " to " + s.format(SHOW) + ".");
        return view(b, true);
    }

    @Transactional
    public Map<String, Object> cancel(String token, String ip) {
        Map<String, Object> b = managed(token);
        long id = id(b);
        jdbc.update("UPDATE demo_booking SET status = 'CANCELLED', updated_at = now() WHERE id = ?", id);
        jdbc.update("DELETE FROM demo_booking_draft WHERE token_hash = ?", OtpService.tokenHash(token));
        b = booking(id);
        audit.record(null, "DEMO_CANCELLED", "demo_booking", id, RegistrationService.str(b.get("ref_no")), null, Map.of("by", "booker"));
        tell(b, "DEMO_CANCELLED", "Your TradeRakshak demo is cancelled: " + b.get("ref_no"),
            "Your demo " + b.get("ref_no") + " on " + ((Timestamp) b.get("slot_at")).toLocalDateTime().format(SHOW) + " is cancelled. You can book a new one at any time.");
        staffBell(b, "Demo " + b.get("ref_no") + " cancelled", "The booker cancelled it.");
        return view(b, false);
    }

    // ── Reminders ────────────────────────────────────────────────────────────────

    @Scheduled(fixedDelay = 300_000, initialDelay = 120_000)
    public void reminders() {
        try { sendReminders(nowIst()); } catch (Exception e) { log.warn("[Demo] Reminders failed: {}", e.getMessage()); }
    }

    int sendReminders(LocalDateTime now) {
        int n = 0;
        for (Map<String, Object> b : jdbc.queryForList("SELECT * FROM demo_booking WHERE status IN ('REQUESTED','CONFIRMED') AND slot_at > ? AND slot_at <= ? "
                + "AND (reminder_day_at IS NULL OR reminder_hour_at IS NULL)", Timestamp.valueOf(now), Timestamp.valueOf(now.plusDays(1)))) {
            LocalDateTime s = ((Timestamp) b.get("slot_at")).toLocalDateTime();
            boolean hour = !s.isAfter(now.plusHours(1));
            String col = hour ? "reminder_hour_at" : "reminder_day_at";
            if (b.get(col) != null) continue;
            // Claimed first, so two servers never send the same reminder.
            if (jdbc.update("UPDATE demo_booking SET " + col + " = now() WHERE id = ? AND " + col + " IS NULL", id(b)) == 0) continue;
            if (hour && b.get("reminder_day_at") == null) jdbc.update("UPDATE demo_booking SET reminder_day_at = now() WHERE id = ?", id(b));
            tell(b, hour ? "DEMO_REMINDER_HOUR" : "DEMO_REMINDER_DAY", "Reminder: your TradeRakshak demo " + (hour ? "starts within the hour" : "is tomorrow"),
                "Reminder: your demo " + b.get("ref_no") + " is on " + s.format(SHOW) + " (India time), " + modeText(b) + ".");
            n++;
        }
        return n;
    }

    // ── Desk: Super Admin, Admins, and the assigned employee ──────────────────────

    private boolean seesAll(User u) {
        String role = PermissionService.roleOf(u);
        return "SUPER_ADMIN".equals(role) || "ADMIN".equals(role);
    }

    public Map<String, Object> desk(User actor, String status, String search, int page) {
        if (actor == null || !permissions.can(actor, "demo_desk.view")) throw AccessGuard.denied();
        String st = status == null || status.isBlank() ? null : status.toUpperCase(Locale.ROOT);
        String q = search == null || search.isBlank() ? null : "%" + search.trim().toLowerCase(Locale.ROOT) + "%";
        Long mine = seesAll(actor) ? null : actor.getId();
        int p = Math.max(1, page), size = 20;
        String where = "(CAST(? AS TEXT) IS NULL OR d.status = ?) AND (CAST(? AS TEXT) IS NULL OR lower(d.full_name) LIKE ? OR lower(d.ref_no) LIKE ?) "
            + "AND (CAST(? AS BIGINT) IS NULL OR d.assigned_to = ?)";
        Object[] args = {st, st, q, q, q, mine, mine};
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM demo_booking d WHERE " + where, Long.class, args);
        List<Object> all = new ArrayList<>(java.util.Arrays.asList(args));   // the filters may be null
        all.add(size); all.add((long) (p - 1) * size);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT d.id, d.ref_no, d.full_name, d.email, d.mobile, d.mode, to_char(d.slot_at, 'YYYY-MM-DD\"T\"HH24:MI') AS slot_at, "
            + "to_char(d.slot_at, 'Dy DD Mon YYYY, HH12:MI AM') AS slot_label, d.status, d.verified_by, "
            + "d.assigned_to, a.name AS assigned_name, d.outcome_note, d.created_at, d.reminder_day_at, d.reminder_hour_at FROM demo_booking d "
            + "LEFT JOIN users a ON a.id = d.assigned_to WHERE " + where
            + " ORDER BY (d.status IN ('REQUESTED','CONFIRMED') AND d.slot_at >= now() AT TIME ZONE 'Asia/Kolkata') DESC, d.slot_at LIMIT ? OFFSET ?", all.toArray());
        Map<String, Object> counts = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT status, COUNT(*) AS n FROM demo_booking WHERE (CAST(? AS BIGINT) IS NULL OR assigned_to = ?) GROUP BY status", mine, mine))
            counts.put(String.valueOf(r.get("status")), r.get("n"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rows", rows); out.put("total", total == null ? 0 : total); out.put("page", p); out.put("pageSize", size); out.put("counts", counts);
        out.put("mayAssign", seesAll(actor) && permissions.can(actor, "demo_desk.edit"));
        out.put("staff", seesAll(actor) ? jdbc.queryForList("SELECT id, name FROM users WHERE role_code IN ('STAFF','ADMIN','SUPER_ADMIN') AND deleted_at IS NULL "
            + "AND lower(COALESCE(status,'active')) = 'active' ORDER BY name") : List.of());
        return out;
    }

    public List<Map<String, Object>> history(User actor, long id) {
        Map<String, Object> b = mayOpen(actor, id, false);
        return jdbc.queryForList("SELECT at, actor_name, action, detail::text AS detail FROM audit_log WHERE target_type = 'demo_booking' AND target_id = ? ORDER BY at, id", id(b));
    }

    @Transactional
    public Map<String, Object> update(User actor, long id, Map<String, Object> req) {
        Map<String, Object> b = mayOpen(actor, id, true);
        String ref = RegistrationService.str(b.get("ref_no"));
        if (req.containsKey("status")) {
            String st = RegistrationService.str(req.get("status")).toUpperCase(Locale.ROOT);
            if (!STATUSES.contains(st)) throw new TradeRakshakException("DEMO-STATUS", "Status is Requested, Confirmed, Completed, No-show or Cancelled.");
            if (!st.equals(b.get("status"))) {
                try {
                    jdbc.update("UPDATE demo_booking SET status = ?, updated_at = now() WHERE id = ?", st, id);
                } catch (DuplicateKeyException e) {
                    throw new SlotTaken("Another live booking already holds this time.");
                }
                audit.record(actor, "DEMO_STATUS", "demo_booking", id, ref, null, Map.of("from", b.get("status"), "to", st));
                Map<String, Object> nb = booking(id);
                if ("CONFIRMED".equals(st)) tell(nb, "DEMO_CONFIRMED", "Your TradeRakshak demo is confirmed: " + ref,
                    "Your demo " + ref + " on " + ((Timestamp) nb.get("slot_at")).toLocalDateTime().format(SHOW) + " (India time) is confirmed, " + modeText(nb) + ".");
                if ("CANCELLED".equals(st)) tell(nb, "DEMO_CANCELLED", "Your TradeRakshak demo is cancelled: " + ref,
                    "We are sorry: your demo " + ref + " had to be cancelled. Please book another time from the sign-in page.");
            }
        }
        if (req.containsKey("assignedTo")) {
            if (!(seesAll(actor) && permissions.can(actor, "demo_desk.edit"))) throw AccessGuard.denied();
            Long to = req.get("assignedTo") instanceof Number n ? n.longValue() : null;
            if (to != null && jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE id = ? AND role_code IN ('STAFF','ADMIN','SUPER_ADMIN') AND deleted_at IS NULL",
                    Long.class, to) == 0) throw new TradeRakshakException("DEMO-ASSIGN", "Choose an employee.");
            jdbc.update("UPDATE demo_booking SET assigned_to = ?, updated_at = now() WHERE id = ?", to, id);
            audit.record(actor, "DEMO_ASSIGNED", "demo_booking", id, ref, null, Map.of("to", to == null ? "nobody" : to));
            if (to != null) notices.notify(to, "DEMO_ASSIGNED", "Demo " + ref + " is assigned to you",
                RegistrationService.str(b.get("full_name")) + ", " + ((Timestamp) b.get("slot_at")).toLocalDateTime().format(SHOW) + ".", "/admin/demos");
        }
        if (req.containsKey("outcomeNote")) {
            String note = RegistrationService.str(req.get("outcomeNote")).trim();
            if (note.length() > 2000) throw new TradeRakshakException("DEMO-NOTE", "Keep the note under 2000 characters.");
            jdbc.update("UPDATE demo_booking SET outcome_note = ?, updated_at = now() WHERE id = ?", note.isEmpty() ? null : note, id);
            audit.record(actor, "DEMO_NOTE", "demo_booking", id, ref, null, Map.of("length", note.length()));
        }
        return booking(id);
    }

    /** Super Admin and Admins open any demo; anyone else only one assigned to them. */
    private Map<String, Object> mayOpen(User actor, long id, boolean edit) {
        if (actor == null || !permissions.can(actor, "demo_desk.view")) throw AccessGuard.denied();
        List<Map<String, Object>> rs = jdbc.queryForList("SELECT * FROM demo_booking WHERE id = ?", id);
        if (rs.isEmpty()) throw AccessGuard.denied();
        Map<String, Object> b = rs.get(0);
        boolean assigned = b.get("assigned_to") != null && ((Number) b.get("assigned_to")).longValue() == actor.getId();
        if (!seesAll(actor) && !assigned) throw AccessGuard.denied();
        if (edit && seesAll(actor) && !permissions.can(actor, "demo_desk.edit")) throw AccessGuard.denied();
        return b;
    }

    // ── Helpers ───────────────────────────────────────────────────────────────────

    private void check(String purpose, long ownerId, String ch, String code) {
        OtpService.Result r = otp.verify(purpose, ownerId, ch, code, Instant.now());
        if (r == OtpService.Result.TOO_MANY) jdbc.update("DELETE FROM demo_booking_draft WHERE id = ?", ownerId);
        if (r != OtpService.Result.OK) throw new TradeRakshakException("OTP-" + r.name(), OtpService.message(r));
    }

    private Map<String, Object> draft(String token, String action) {
        List<Map<String, Object>> rs = jdbc.queryForList("SELECT * FROM demo_booking_draft WHERE token_hash = ?", OtpService.tokenHash(token));
        if (rs.isEmpty() || action != null && !action.equals(rs.get(0).get("action")))
            throw new TradeRakshakException("DEMO-RESTART", "This request was not found or has ended. Please start again.");
        Map<String, Object> d = rs.get(0);
        if (((Timestamp) d.get("created_at")).toInstant().plus(Duration.ofHours(1)).isBefore(Instant.now()))
            throw new TradeRakshakException("DEMO-RESTART", "This request took too long. Please start again.");
        return d;
    }

    private Map<String, Object> managed(String token) {
        Map<String, Object> d = draft(token, "MANAGE");
        if (d.get("verified_at") == null || d.get("booking_id") == null) throw new TradeRakshakException("DEMO-VERIFY", "Please verify the code first.");
        if (((Timestamp) d.get("verified_at")).toInstant().plus(MANAGE_WINDOW).isBefore(Instant.now()))
            throw new TradeRakshakException("DEMO-RESTART", "Please start again: the verified code is valid for 15 minutes.");
        Map<String, Object> b = booking(((Number) d.get("booking_id")).longValue());
        if (!List.of("REQUESTED", "CONFIRMED").contains(b.get("status"))) throw new TradeRakshakException("DEMO-CLOSED", "This booking can no longer be changed.");
        return b;
    }

    private boolean taken(LocalDateTime s, Long except) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM demo_booking WHERE slot_at = ? AND status IN ('REQUESTED','CONFIRMED') AND (CAST(? AS BIGINT) IS NULL OR id <> ?)",
            Long.class, Timestamp.valueOf(s), except, except) > 0;
    }

    private Map<String, Object> booking(long id) {
        return jdbc.queryForMap("SELECT * FROM demo_booking WHERE id = ?", id);
    }

    private Map<String, Object> view(Map<String, Object> b, boolean withIcs) {
        LocalDateTime s = ((Timestamp) b.get("slot_at")).toLocalDateTime();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("reference", b.get("ref_no"));
        out.put("slot", s.toString());
        out.put("slotLabel", s.format(SHOW) + " (India time)");
        out.put("mode", b.get("mode"));
        out.put("status", b.get("status"));
        out.put("email", PreAccountMessages.mask("EMAIL", RegistrationService.str(b.get("email"))));
        out.put("mobile", PreAccountMessages.mask("SMS", RegistrationService.str(b.get("mobile"))));
        if (withIcs) out.put("ics", ics(b));
        return out;
    }

    /** A calendar file for the booking. Times are written in UTC so every calendar shows them right. */
    static String ics(Map<String, Object> b) {
        LocalDateTime s = ((Timestamp) b.get("slot_at")).toLocalDateTime();
        DateTimeFormatter f = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'");
        String start = s.atZone(IST).withZoneSameInstant(ZoneId.of("UTC")).format(f);
        String end = s.plus(SLOT_LENGTH).atZone(IST).withZoneSameInstant(ZoneId.of("UTC")).format(f);
        String stamp = LocalDateTime.now(ZoneId.of("UTC")).format(f);
        return String.join("\r\n", "BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//TradeRakshak//Demo//EN", "METHOD:PUBLISH", "BEGIN:VEVENT",
            "UID:" + b.get("ref_no") + "@traderakshak", "DTSTAMP:" + stamp, "DTSTART:" + start, "DTEND:" + end,
            "SUMMARY:TradeRakshak demo (" + b.get("ref_no") + ")",
            "DESCRIPTION:" + modeText(b) + ". Reference " + b.get("ref_no") + ". TradeRakshak is for education only.",
            "END:VEVENT", "END:VCALENDAR", "");
    }

    static String modeText(Map<String, Object> b) {
        return "IN_PERSON".equals(b.get("mode")) ? "in person (we will share the address)" : "online (we will share the link)";
    }

    private void tell(Map<String, Object> b, String type, String subject, String body) {
        messages.message("EMAIL", RegistrationService.str(b.get("email")), type, subject, body + "\n\nTradeRakshak is for education only. It does not give advice on trades.");
        LocalDateTime s = ((Timestamp) b.get("slot_at")).toLocalDateTime();
        messages.message("SMS", RegistrationService.str(b.get("mobile")), type, "demo " + b.get("ref_no") + " " + s.format(SHOW) + " IST: "
            + type.replace("DEMO_", "").replace('_', ' ').toLowerCase(Locale.ROOT), "");
    }

    private void staffBell(Map<String, Object> b, String subject, String message) {
        List<Long> to = new ArrayList<>(jdbc.queryForList("SELECT id FROM users WHERE role_code = 'SUPER_ADMIN' AND deleted_at IS NULL", Long.class));
        if (b.get("assigned_to") != null) {
            long a = ((Number) b.get("assigned_to")).longValue();
            if (!to.contains(a)) to.add(a);
        }
        notices.notify(to, "DEMO_BOOKING", subject, message, "/admin/demos");
    }

    private String newRef() {
        for (int i = 0; i < 50; i++) {
            String c = "DEMO-" + String.format("%06d", 100000 + RANDOM.nextInt(900000));
            if (jdbc.queryForObject("SELECT COUNT(*) FROM demo_booking WHERE ref_no = ?", Long.class, c) == 0) return c;
        }
        throw new IllegalStateException("No free reference");
    }

    private static long id(Map<String, Object> m) { return ((Number) m.get("id")).longValue(); }

    /** The slot was taken by another booking at the same moment (the unique index refused it). */
    public static class SlotTaken extends RuntimeException {
        public SlotTaken(String message) { super(message); }
    }
}
