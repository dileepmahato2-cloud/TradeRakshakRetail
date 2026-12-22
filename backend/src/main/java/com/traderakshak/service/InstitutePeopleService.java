package com.traderakshak.service;

import com.traderakshak.entity.User;
import com.traderakshak.exception.TradeRakshakException;
import com.traderakshak.repository.UserRepository;
import com.traderakshak.security.AccessGuard;
import com.traderakshak.util.DateUtil;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;

/**
 * The people of one institute: its facilitators, its students, and who looks after whom.
 *
 * <p>The institute always comes from the login, never from the request, and every account is looked up
 * together with it: an account of another institute is simply "not found".
 */
@Service
public class InstitutePeopleService {

    public enum Kind {
        FACILITATOR("trainer", "facilitator", "max_facilitators"), STUDENT("paid_subscriber", "student", "max_students");
        final String userType, word, limit;
        Kind(String userType, String word, String limit) { this.userType = userType; this.word = word; this.limit = limit; }
    }

    /** TradeRakshak itself: its users are Retail, not students (V82). */
    static final long PLATFORM = 1L;
    static final int PAGE = 50, MAX_ROWS = 500;
    private static final Pattern EMAIL = Pattern.compile("[^@\\s,\"<>]+@[^@\\s,\"<>]+\\.[^@\\s,\"<>]+");
    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9._-]{3,60}");
    private static final Pattern MOBILE = Pattern.compile("\\+?[0-9 -]{8,16}");

    private final JdbcTemplate jdbc;
    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final AuditLog audit;
    private final TransactionTemplate tx;

    public InstitutePeopleService(JdbcTemplate jdbc, UserRepository users, PasswordEncoder encoder, AuditLog audit, PlatformTransactionManager tm) {
        this.jdbc = jdbc;
        this.users = users;
        this.encoder = encoder;
        this.audit = audit;
        this.tx = new TransactionTemplate(tm);
    }

    public record Person(String name, String email, String mobile, String username, Long facilitatorId) {}

    private static TradeRakshakException no(String code, String text) { return new TradeRakshakException(code, text); }

    private static long institute(User actor) {
        if (actor.getInstitutionId() == null || actor.getInstitutionId() == PLATFORM)
            throw no("INS-001", "This screen is for training institutes. Use Users to manage people of TradeRakshak itself.");
        return actor.getInstitutionId();
    }

    // ── Lists ────────────────────────────────────────────────────────────────

    /** @param facilitator for students: a facilitator's number, "none" for those without one, or empty */
    public Map<String, Object> page(User actor, Kind kind, String search, String status, String facilitator, int page) {
        long institute = institute(actor);
        List<Object> args = new ArrayList<>(List.of(institute, kind.name()));
        StringBuilder w = new StringBuilder(" FROM users u LEFT JOIN student_facilitator_mapping m ON m.student_id=u.id "
            + "LEFT JOIN users f ON f.id=m.facilitator_id WHERE u.institution_id=? AND u.role_code=?");
        if ("active".equals(status)) w.append(" AND lower(u.status)='active'");
        else if ("inactive".equals(status)) w.append(" AND lower(COALESCE(u.status,''))<>'active'");
        if ("none".equals(facilitator)) w.append(" AND m.facilitator_id IS NULL");
        else if (facilitator != null && !facilitator.isBlank()) { w.append(" AND m.facilitator_id=?"); args.add(number(facilitator)); }
        search(w, args, search);
        Map<String, Object> out = list(w, args, page, kind == Kind.FACILITATOR
            ? "(SELECT COUNT(*) FROM student_facilitator_mapping x WHERE x.facilitator_id=u.id) AS students,"
            : "m.facilitator_id,COALESCE(f.name,'') AS facilitator,to_char(CASE WHEN m.facilitator_id IS NOT NULL THEN m.changed_at END AT TIME ZONE 'Asia/Kolkata','DD-Mon-YYYY') AS assigned_at,");
        out.put("limits", limits(institute, kind));
        if (kind == Kind.STUDENT) {
            out.put("facilitators", jdbc.queryForList("SELECT u.id,u.name,lower(u.status)='active' AS active,(SELECT COUNT(*) FROM student_facilitator_mapping x WHERE x.facilitator_id=u.id) AS students "
                + "FROM users u WHERE u.institution_id=? AND u.role_code='FACILITATOR' ORDER BY u.name", institute));
            out.put("unassigned", jdbc.queryForObject("SELECT COUNT(*) FROM users u LEFT JOIN student_facilitator_mapping m ON m.student_id=u.id "
                + "WHERE u.institution_id=? AND u.role_code='STUDENT' AND m.facilitator_id IS NULL", Long.class, institute));
        }
        return out;
    }

    /** The students assigned to the facilitator who is signed in. */
    public Map<String, Object> mine(User facilitator, String search, int page) {
        List<Object> args = new ArrayList<>(List.of(facilitator.getId()));
        StringBuilder w = new StringBuilder(" FROM student_facilitator_mapping m JOIN users u ON u.id=m.student_id WHERE m.facilitator_id=?");
        search(w, args, search);
        return list(w, args, page, "to_char(m.changed_at AT TIME ZONE 'Asia/Kolkata','DD-Mon-YYYY') AS assigned_at,");
    }

    private static void search(StringBuilder w, List<Object> args, String search) {
        if (search == null || search.isBlank()) return;
        w.append(" AND (u.name ILIKE ? OR u.email ILIKE ? OR u.username ILIKE ? OR u.mobile ILIKE ?)");
        for (int i = 0; i < 4; i++) args.add(AuditLog.like(search));
    }

    private Map<String, Object> list(StringBuilder w, List<Object> args, int page, String extra) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", jdbc.queryForObject("SELECT COUNT(*)" + w, Long.class, args.toArray()));
        out.put("page_size", PAGE);
        args.add(PAGE);
        args.add((long) Math.max(0, page) * PAGE);
        out.put("rows", jdbc.queryForList("SELECT u.id,u.name,u.username,u.email,COALESCE(u.mobile,'') AS mobile,lower(u.status)='active' AS active,"
            + "u.must_change_password AS password_due," + extra
            + "to_char(u.last_active_at AT TIME ZONE 'Asia/Kolkata','DD-Mon-YYYY HH24:MI') AS last_active,left(COALESCE(u.created_at,''),10) AS created_on"
            + w + " ORDER BY lower(u.name),u.id LIMIT ? OFFSET ?", args.toArray()));
        return out;
    }

    private Map<String, Object> limits(long institute, Kind kind) {
        Map<String, Object> m = jdbc.queryForMap("SELECT COALESCE(" + kind.limit + ",0) AS max,can_create_users AS can_create FROM institutions WHERE id=?", institute);
        Map<String, Object> out = new LinkedHashMap<>(m);
        out.put("used", active(institute, kind));
        return out;
    }

    private long active(long institute, Kind kind) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE institution_id=? AND role_code=? AND lower(status)='active'", Long.class, institute, kind.name());
        return n == null ? 0 : n;
    }

    private static long number(String v) {
        try { return Long.parseLong(v.trim()); } catch (NumberFormatException e) { throw no("INS-002", "That choice does not exist."); }
    }

    // ── Adding ───────────────────────────────────────────────────────────────

    /** One login, with a password shown once to the person who made it. */
    public Map<String, Object> create(User actor, Kind kind, Person p) {
        long institute = institute(actor);
        String password = UserAccessService.temporaryPassword();
        User made = tx.execute(t -> insert(actor, institute, kind, p, password));
        return credentials(made, password);
    }

    private static Map<String, Object> credentials(User u, String password) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", u.getId());
        out.put("name", u.getName());
        out.put("username", u.getLoginName());
        out.put("email", u.getEmail());
        out.put("password", password);
        return out;
    }

    private User insert(User actor, long institute, Kind kind, Person p, String password) {
        seat(institute, kind, true);
        User u = save(actor, institute, kind.userType, kind.word, p, password);
        if (kind == Kind.STUDENT && p.facilitatorId != null) assign(actor, institute, List.of(u.getId()), p.facilitatorId);
        return u;
    }

    private User save(User actor, long institute, String userType, String word, Person p, String password) {
        Person c = checked(p, null);
        User u = User.builder().trUserId("TR-" + UUID.randomUUID().toString().substring(0, 13).toUpperCase(Locale.ROOT)).institutionId(institute)
            .name(c.name).email(c.email).mobile(c.mobile).password(encoder.encode(password)).mustChangePassword(true)
            .role(userType).userType(userType).level("level_1").plan("Institutional").segments("EQ-INT,EQ-SWG")
            .status("active").createdBy(actor.getId()).createdAt(DateUtil.now()).updatedAt(DateUtil.now()).build();
        u = users.saveAndFlush(u);
        if (c.username != null) {
            jdbc.update("UPDATE users SET username=? WHERE id=?", c.username, u.getId());
            u.setLoginName(c.username);
        }
        audit.user(actor, "USER_CREATED", u, Map.of("type", word, "email", c.email));
        return u;
    }

    /** Room for one more active login? The institute's row is locked, so two requests cannot both take the last seat. */
    private void seat(long institute, Kind kind, boolean creating) {
        Map<String, Object> m = jdbc.queryForMap("SELECT COALESCE(" + kind.limit + ",0) AS max,can_create_users FROM institutions WHERE id=? FOR UPDATE", institute);
        if (creating && !Boolean.TRUE.equals(m.get("can_create_users")))
            throw no("INS-003", "Creating logins is switched off for your institute. Please ask the TradeRakshak administrator.");
        int max = ((Number) m.get("max")).intValue();
        if (active(institute, kind) >= max)
            throw no("INS-004", "Your institute may have " + max + " active " + kind.word + (max == 1 ? "" : "s") + ". Deactivate one first, or ask for a higher limit.");
    }

    private Person checked(Person p, Long except) {
        String name = clean(p.name), email = clean(p.email).toLowerCase(Locale.ROOT), mobile = clean(p.mobile), username = clean(p.username);
        if (name.isEmpty() || name.length() > 120) throw no("INS-010", "Enter a name.");
        if (!EMAIL.matcher(email).matches() || email.length() > 200) throw no("INS-011", "Enter a valid email address.");
        if (!mobile.isEmpty() && !MOBILE.matcher(mobile).matches()) throw no("INS-012", "The mobile number is not valid.");
        if (!username.isEmpty() && !USERNAME.matcher(username).matches())
            throw no("INS-013", "A username has 3 to 60 letters, digits, dots, dashes or underscores.");
        long me = except == null ? -1 : except;
        if (exists("lower(email)=?", email, me)) throw no("USR-002", "Email already registered: " + email);
        if (!username.isEmpty() && exists("lower(username)=?", username.toLowerCase(Locale.ROOT), me)) throw no("INS-014", "Username already taken: " + username);
        return new Person(name, email, mobile, username.isEmpty() ? null : username, p.facilitatorId);
    }

    private boolean exists(String where, String value, long except) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE " + where + " AND id<>?", Integer.class, value, except);
        return n != null && n > 0;
    }

    private static String clean(String v) { return v == null ? "" : v.replaceAll("[\\p{Cntrl}]", " ").trim(); }

    // ── Changing ─────────────────────────────────────────────────────────────

    /** The account when it is this institute's and of this kind; otherwise the same answer as for one that does not exist. */
    private User require(User actor, Kind kind, Long id) {
        long institute = institute(actor);
        return (id == null ? Optional.<User>empty() : users.findById(id))
            .filter(u -> Objects.equals(u.getInstitutionId(), institute) && kind.name().equals(u.getRoleCode()))
            .orElseThrow(() -> no("USR-404", "User not found or not yours to manage."));
    }

    @Transactional
    public void update(User actor, Kind kind, Long id, Person p) {
        User u = require(actor, kind, id);
        Person c = checked(p, id);
        Map<String, Object> changes = new LinkedHashMap<>();
        if (!c.name.equals(u.getName())) changes.put("name", u.getName() + " -> " + c.name);
        if (!c.email.equalsIgnoreCase(u.getEmail())) changes.put("email", u.getEmail() + " -> " + c.email);
        String username = c.username == null ? u.getLoginName() : c.username;
        if (!username.equals(u.getLoginName())) changes.put("username", u.getLoginName() + " -> " + username);
        jdbc.update("UPDATE users SET name=?,email=?,mobile=?,username=?,updated_at=? WHERE id=?", c.name, c.email, c.mobile, username, DateUtil.now(), id);
        audit.user(actor, "USER_UPDATED", u, changes);
    }

    @Transactional
    public void setActive(User actor, Kind kind, Long id, boolean active) {
        User u = require(actor, kind, id);
        if (u.isEnabled() == active) return;
        if (active) seat(u.getInstitutionId(), kind, false);
        jdbc.update("UPDATE users SET status=?,failed_login_count=0,lockout_until=NULL,updated_at=? WHERE id=?", active ? "active" : "inactive", DateUtil.now(), id);
        audit.user(actor, active ? "USER_STATUS_ACTIVE" : "USER_STATUS_INACTIVE", u, null);
    }

    @Transactional
    public Map<String, Object> resetPassword(User actor, Kind kind, Long id) {
        User u = require(actor, kind, id);
        String password = UserAccessService.temporaryPassword();
        jdbc.update("UPDATE users SET password=?,must_change_password=TRUE,failed_login_count=0,lockout_until=NULL,updated_at=? WHERE id=?",
            encoder.encode(password), DateUtil.now(), id);
        audit.user(actor, "PASSWORD_RESET", u, null);
        return credentials(u, password);
    }

    // ── Many at once ─────────────────────────────────────────────────────────

    public static final List<String> HEADER = List.of("name", "email", "mobile", "username", "facilitator_email");

    public static String template(Kind kind) {
        boolean s = kind == Kind.STUDENT;
        return String.join(",", s ? HEADER : HEADER.subList(0, 4)) + "\r\nAsha Verma,asha.verma@example.com,9800000000,asha.verma" + (s ? ",trainer@example.com" : "") + "\r\n";
    }

    /** Each row is saved or refused on its own; the answer has one line per row, with the password of each login made. */
    public Map<String, Object> upload(User actor, Kind kind, String fileName, byte[] file) {
        long institute = institute(actor);
        List<List<String>> rows = read(fileName, file);
        if (rows.isEmpty()) throw no("INS-020", "The file is empty.");
        List<String> head = rows.get(0).stream().map(h -> h.trim().toLowerCase(Locale.ROOT).replace(' ', '_')).toList();
        if (!head.contains("name") || !head.contains("email")) throw no("INS-021", "The first line must hold the headings name and email. Use the template.");
        if (rows.size() - 1 > MAX_ROWS) throw no("INS-022", "A file may hold " + MAX_ROWS + " people. Split it into smaller files.");
        List<Map<String, Object>> results = new ArrayList<>();
        int made = 0;
        for (int i = 1; i < rows.size(); i++) {
            List<String> r = rows.get(i);
            if (r.stream().allMatch(String::isBlank)) continue;
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("row", i + 1);
            line.put("name", at(r, head, "name"));
            line.put("email", at(r, head, "email"));
            String password = UserAccessService.temporaryPassword();
            try {
                String fac = at(r, head, "facilitator_email");
                User u = tx.execute(t -> insert(actor, institute, kind,
                    new Person(at(r, head, "name"), at(r, head, "email"), at(r, head, "mobile"), at(r, head, "username"), facilitator(institute, kind, fac)), password));
                line.put("username", u.getLoginName());
                line.put("password", password);
                line.put("ok", true);
                made++;
            } catch (TradeRakshakException e) {
                line.put("ok", false);
                line.put("error", e.getMessage());
            } catch (org.springframework.dao.DataAccessException e) {
                line.put("ok", false);
                line.put("error", "This row could not be saved.");
            }
            results.add(line);
        }
        if (results.isEmpty()) throw no("INS-020", "The file holds no people.");
        audit.record(actor, "USER_BULK_UPLOAD", "FILE", null, fileName, null, Map.of("type", kind.word, "created", made, "refused", results.size() - made));
        return Map.of("created", made, "refused", results.size() - made, "rows", results);
    }

    private Long facilitator(long institute, Kind kind, String email) {
        if (kind != Kind.STUDENT || email.isBlank()) return null;
        return jdbc.queryForList("SELECT id FROM users WHERE institution_id=? AND role_code='FACILITATOR' AND lower(email)=?", Long.class, institute, email.toLowerCase(Locale.ROOT))
            .stream().findFirst().orElseThrow(() -> no("INS-023", "No facilitator of your institute has the email " + email));
    }

    private static String at(List<String> row, List<String> head, String column) {
        int i = head.indexOf(column);
        return i < 0 || i >= row.size() ? "" : row.get(i).trim();
    }

    private static List<List<String>> read(String fileName, byte[] file) {
        if (fileName == null || !fileName.toLowerCase(Locale.ROOT).matches(".*\\.(csv|xlsx|xls)")) throw no("INS-024", "Choose a CSV or Excel file.");
        if (fileName.toLowerCase(Locale.ROOT).endsWith(".csv")) return csv(new String(file, StandardCharsets.UTF_8).replace("﻿", ""));
        DataFormatter text = new DataFormatter();
        List<List<String>> out = new ArrayList<>();
        try (Workbook book = WorkbookFactory.create(new ByteArrayInputStream(file))) {
            for (Row r : book.getSheetAt(0)) {
                if (out.size() > MAX_ROWS + 1) break;
                List<String> line = new ArrayList<>();
                for (int i = 0; i < Math.min(20, Math.max(0, r.getLastCellNum())); i++) line.add(text.formatCellValue(r.getCell(i)));
                out.add(line);
            }
        } catch (Exception e) {
            throw no("INS-025", "The Excel file could not be read.");
        }
        return out;
    }

    static List<List<String>> csv(String text) {
        List<List<String>> out = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c != '"') cell.append(c);
                else if (i + 1 < text.length() && text.charAt(i + 1) == '"') { cell.append('"'); i++; }
                else quoted = false;
            } else if (c == '"') quoted = true;
            else if (c == ',') { row.add(cell.toString()); cell.setLength(0); }
            else if (c == '\n') { row.add(cell.toString()); cell.setLength(0); out.add(row); row = new ArrayList<>(); }
            else if (c != '\r') cell.append(c);
        }
        if (cell.length() > 0 || !row.isEmpty()) { row.add(cell.toString()); out.add(row); }
        return out;
    }

    // ── Who looks after whom ─────────────────────────────────────────────────

    /** @param facilitatorId null takes the students away from whoever has them */
    @Transactional
    public int map(User actor, List<Long> studentIds, Long facilitatorId) {
        long institute = institute(actor);
        if (studentIds == null || studentIds.isEmpty()) throw no("INS-030", "Choose at least one student.");
        if (studentIds.size() > 1000) throw no("INS-031", "Choose at most 1000 students at once.");
        return assign(actor, institute, studentIds.stream().filter(Objects::nonNull).distinct().toList(), facilitatorId);
    }

    private int assign(User actor, long institute, List<Long> studentIds, Long facilitatorId) {
        String name = "Nobody";
        if (facilitatorId != null) {
            User f = require(actor, Kind.FACILITATOR, facilitatorId);
            if (!f.isEnabled()) throw no("INS-032", f.getName() + " is not active. Choose another facilitator.");
            name = f.getName();
        }
        int changed = 0;
        for (Long id : studentIds) {
            User s = require(actor, Kind.STUDENT, id);
            int n = jdbc.update("INSERT INTO student_facilitator_mapping(student_id,facilitator_id,institution_id,changed_by) VALUES (?,?,?,?) "
                + "ON CONFLICT (student_id) DO UPDATE SET facilitator_id=EXCLUDED.facilitator_id,changed_by=EXCLUDED.changed_by,changed_at=now() "
                + "WHERE student_facilitator_mapping.facilitator_id IS DISTINCT FROM EXCLUDED.facilitator_id", s.getId(), facilitatorId, institute, actor.getId());
            changed += n;
        }
        if (changed > 0) audit.record(actor, "STUDENTS_MAPPED", "USER", facilitatorId, name, null, Map.of("students", changed));
        return changed;
    }

    public Map<String, Object> history(User actor, String search, int page) {
        List<Object> args = new ArrayList<>(List.of(institute(actor)));
        StringBuilder w = new StringBuilder(" FROM student_facilitator_mapping_history h LEFT JOIN users s ON s.id=h.student_id LEFT JOIN users a ON a.id=h.from_facilitator "
            + "LEFT JOIN users b ON b.id=h.to_facilitator LEFT JOIN users c ON c.id=h.changed_by WHERE h.institution_id=?");
        if (search != null && !search.isBlank()) {
            w.append(" AND (s.name ILIKE ? OR s.email ILIKE ? OR a.name ILIKE ? OR b.name ILIKE ?)");
            for (int i = 0; i < 4; i++) args.add(AuditLog.like(search));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", jdbc.queryForObject("SELECT COUNT(*)" + w, Long.class, args.toArray()));
        out.put("page_size", PAGE);
        args.add(PAGE);
        args.add((long) Math.max(0, page) * PAGE);
        out.put("rows", jdbc.queryForList("SELECT h.id,to_char(h.changed_at AT TIME ZONE 'Asia/Kolkata','DD-Mon-YYYY HH24:MI') AS at,COALESCE(s.name,'(deleted)') AS student,"
            + "COALESCE(s.email,'') AS email,COALESCE(a.name,'-') AS from_name,COALESCE(b.name,'-') AS to_name,COALESCE(c.name,'') AS changed_by" + w + " ORDER BY h.id DESC LIMIT ? OFFSET ?", args.toArray()));
        return out;
    }

    // ── Institutes themselves: administrators only ───────────────────────────

    public record Institute(String name, String contactPerson, String contactEmail, String contactMobile, String city,
                            Integer maxFacilitators, Integer maxStudents, Boolean canCreateUsers, Boolean active) {}

    public List<Map<String, Object>> institutes() {
        return jdbc.queryForList("SELECT i.id,COALESCE(i.name,'') AS name,COALESCE(i.contact_person,'') AS contact_person,COALESCE(i.contact_email,'') AS contact_email,"
            + "COALESCE(i.contact_mobile,'') AS contact_mobile,COALESCE(i.city,'') AS city,i.max_facilitators,COALESCE(i.max_students,0) AS max_students,i.can_create_users,"
            + "COALESCE(lower(i.status),'active')='active' AS active,i.id=" + PLATFORM + " AS platform,"
            + "COALESCE((SELECT string_agg(u.name||' ('||u.email||')',', ' ORDER BY u.id) FROM users u WHERE u.institution_id=i.id AND u.role_code='INSTITUTE' AND lower(u.status)='active'),'') AS managers,"
            // One entry per manager login, so the screen can offer Set password on each (2026-12-22).
            + "COALESCE((SELECT json_agg(json_build_object('id',u.id,'name',u.name,'email',u.email) ORDER BY u.id)::text FROM users u WHERE u.institution_id=i.id AND u.role_code='INSTITUTE' AND lower(u.status)='active'),'[]') AS manager_list,"
            + "(SELECT COUNT(*) FROM users u WHERE u.institution_id=i.id AND u.role_code='FACILITATOR' AND lower(u.status)='active') AS facilitators,"
            + "(SELECT COUNT(*) FROM users u WHERE u.institution_id=i.id AND u.role_code='STUDENT' AND lower(u.status)='active') AS students FROM institutions i ORDER BY i.id");
    }

    /** The login with which an institute manages itself. */
    public Map<String, Object> addManager(User actor, long institute, Person p) {
        return addManager(actor, institute, p, null);
    }

    /**
     * As above, with the password the administrator chose (2026-12-22); blank makes one. Either way the
     * manager is asked to change it at the first sign-in, as with every password an administrator hands out.
     */
    public Map<String, Object> addManager(User actor, long institute, Person p, String chosen) {
        AccessGuard.requireOperator(actor);
        if (institute == PLATFORM || jdbc.queryForObject("SELECT COUNT(*) FROM institutions WHERE id=?", Integer.class, institute) == 0)
            throw no("INS-002", "That choice does not exist.");
        boolean typed = chosen != null && !chosen.isBlank();
        String password = typed ? UserAccessService.checkPassword(chosen) : UserAccessService.temporaryPassword();
        Map<String, Object> out = credentials(tx.execute(t -> save(actor, institute, "institution_admin", "institute manager", p, password)), password);
        out.put("chosen", typed);
        return out;
    }

    /**
     * Set the password of one of an institute's manager logins: the one typed, or a new random one when
     * blank. Only operators, only a manager of that institute. The manager must change it at the next
     * sign-in; a lock-out from failed attempts is lifted.
     */
    @Transactional
    public Map<String, Object> setManagerPassword(User actor, long institute, Long userId, String chosen) {
        AccessGuard.requireOperator(actor);
        User u = (userId == null ? Optional.<User>empty() : users.findById(userId))
            .filter(x -> Objects.equals(x.getInstitutionId(), institute) && "INSTITUTE".equals(x.getRoleCode()))
            .orElseThrow(() -> no("USR-404", "That manager login does not belong to this institute."));
        boolean typed = chosen != null && !chosen.isBlank();
        String password = typed ? UserAccessService.checkPassword(chosen) : UserAccessService.temporaryPassword();
        jdbc.update("UPDATE users SET password=?,must_change_password=TRUE,failed_login_count=0,lockout_until=NULL,updated_at=? WHERE id=?",
            encoder.encode(password), DateUtil.now(), u.getId());
        audit.user(actor, "PASSWORD_RESET", u, Map.of("type", "institute manager", "chosen", typed));
        Map<String, Object> out = credentials(u, password);
        out.put("chosen", typed);
        return out;
    }

    @Transactional
    public Long saveInstitute(User actor, Long id, Institute i) {
        AccessGuard.requireOperator(actor);
        String name = clean(i.name), email = clean(i.contactEmail).toLowerCase(Locale.ROOT);
        if (name.isEmpty() || name.length() > 120) throw no("INS-010", "Enter a name.");
        if (!email.isEmpty() && !EMAIL.matcher(email).matches()) throw no("INS-011", "Enter a valid email address.");
        int f = i.maxFacilitators == null ? 20 : i.maxFacilitators, s = i.maxStudents == null ? 500 : i.maxStudents;
        if (f < 0 || s < 0 || f > 100_000 || s > 100_000) throw no("INS-040", "A limit must be between 0 and 100,000.");
        boolean create = !Boolean.FALSE.equals(i.canCreateUsers), active = !Boolean.FALSE.equals(i.active);
        if (!active && id != null && id == PLATFORM) throw no("INS-041", "TradeRakshak itself cannot be switched off.");
        Integer clash = jdbc.queryForObject("SELECT COUNT(*) FROM institutions WHERE lower(trim(name))=lower(?) AND id<>?", Integer.class, name, id == null ? -1L : id);
        if (clash != null && clash > 0) throw no("INS-042", "Another institute already has this name.");
        boolean isNew = id == null, wasActive = isNew;
        if (isNew) {
            id = jdbc.queryForObject("INSERT INTO institutions(name,status,created_at) VALUES (?,'active',?) RETURNING id", Long.class, name, DateUtil.now());
        } else {
            wasActive = Boolean.TRUE.equals(jdbc.queryForList("SELECT COALESCE(lower(status),'active')='active' FROM institutions WHERE id=?", Boolean.class, id).stream().findFirst()
                .orElseThrow(() -> no("INS-002", "That choice does not exist.")));
        }
        jdbc.update("UPDATE institutions SET name=?,contact_person=?,contact_email=?,contact_mobile=?,city=?,max_facilitators=?,max_students=?,can_create_users=?,status=?,updated_at=? WHERE id=?",
            name, clean(i.contactPerson), email, clean(i.contactMobile), clean(i.city), f, s, create, active ? "active" : "inactive", DateUtil.now(), id);
        // Its people cannot sign in while it is off (AuthService); sessions that are open end now.
        if (wasActive && !active) jdbc.update("UPDATE users SET token_version=token_version+1 WHERE institution_id=? AND role_code IN ('INSTITUTE','FACILITATOR','STUDENT')", id);
        audit.record(actor, isNew ? "INSTITUTE_CREATED" : "INSTITUTE_UPDATED", "INSTITUTE", id, name, id,
            Map.of("max_facilitators", f, "max_students", s, "can_create_users", create, "active", active));
        return id;
    }
}
