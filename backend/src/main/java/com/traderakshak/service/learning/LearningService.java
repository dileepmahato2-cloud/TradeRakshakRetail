package com.traderakshak.service.learning;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.entity.User;
import com.traderakshak.security.PermissionService;
import com.traderakshak.service.support.NotificationCenterService;
import com.traderakshak.service.support.SupportException;
import com.traderakshak.util.DateUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Phase 7 institute learning (design v5 section 17) on the V5/V6 teaching tables: courses, course_topics (modules),
 * lessons, batches, enrollments, live_classes, quizzes, quiz_questions, quiz_attempts, certificates, lesson_progress.
 *
 * <ul>
 *   <li>Everything is tied to the signed-in person's institute, decided here: an Institute Admin manages the whole
 *       institute; a Facilitator the courses they created and the batches they teach; a student reads only courses
 *       they are enrolled in (or free ones of their institute).</li>
 *   <li>TradeRakshak does not stream video or classes: lessons hold links; a live class holds a Zoom or Meet link.</li>
 *   <li>Tests are timed on the server: the deadline is set when the attempt starts; answers arrive only at submit.</li>
 *   <li>A certificate is issued once every published lesson is done and every published test is passed.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class LearningService {

    static final ObjectMapper JSON = new ObjectMapper();
    static final Pattern LINK = Pattern.compile("^https://[A-Za-z0-9.-]+(:\\d+)?(/[^\\s<>\"']*)?$");
    static final Set<String> LESSON_TYPES = Set.of("TEXT", "PDF", "VIDEO", "IMAGE");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final PermissionService permissions;
    private final NotificationCenterService notices;

    // ── Scope ───────────────────────────────────────────────────────────────

    static int inst(User u) { return u.getInstitutionId() == null ? 1 : u.getInstitutionId().intValue(); }
    static int uid(User u) { return u.getId().intValue(); }
    boolean instituteAdmin(User u) { String r = PermissionService.roleOf(u); return "INSTITUTE".equals(r) || "SUPER_ADMIN".equals(r) || "ADMIN".equals(r); }

    void requireManager(User u) {
        if (!permissions.of(u).contains("learning.edit")) throw new SupportException(403, "LRN-403", "Managing courses is not open to this login.");
    }

    /** The course, if this manager may change it: the whole institute for its admin, own courses for a facilitator. */
    Map<String, Object> ownCourse(User u, long courseId) {
        requireManager(u);
        Map<String, Object> c = one("SELECT * FROM courses WHERE id = ? AND institution_id = ?", courseId, inst(u));
        if (c == null) throw new SupportException(404, "LRN-404", "That course was not found.");
        if (!instituteAdmin(u) && num(c.get("created_by")) != uid(u)) throw new SupportException(403, "LRN-403", "Only the course's author or the Institute Admin can change it.");
        return c;
    }

    Map<String, Object> ownBatch(User u, long batchId) {
        requireManager(u);
        Map<String, Object> b = one("SELECT * FROM batches WHERE id = ? AND institution_id = ?", batchId, inst(u));
        if (b == null) throw new SupportException(404, "LRN-404", "That batch was not found.");
        if (!instituteAdmin(u) && num(b.get("trainer_id")) != uid(u)) throw new SupportException(403, "LRN-403", "Only the batch's facilitator or the Institute Admin can change it.");
        return b;
    }

    // ── Managing: overview and courses ──────────────────────────────────────

    public Map<String, Object> overview(User u) {
        requireManager(u);
        int i = inst(u);
        boolean admin = instituteAdmin(u);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("courses", jdbc.queryForList("SELECT c.id, c.title, c.status, c.level, c.created_by, cu.name AS author, "
            + "(SELECT COUNT(*) FROM lessons l WHERE l.course_id = c.id) AS lessons, (SELECT COUNT(*) FROM quizzes q WHERE q.course_id = c.id) AS tests, "
            + "(SELECT COUNT(DISTINCT e.user_id) FROM enrollments e WHERE e.course_id = c.id) AS learners "
            + "FROM courses c LEFT JOIN users cu ON cu.id = c.created_by WHERE c.institution_id = ? " + (admin ? "" : "AND c.created_by = ? ") + "ORDER BY c.id DESC",
            admin ? new Object[]{i} : new Object[]{i, uid(u)}));
        out.put("batches", jdbc.queryForList("SELECT b.id, b.name, b.batch_code, b.course_id, c.title AS course, b.trainer_id, tu.name AS trainer, b.start_date, b.end_date, "
            + "b.max_seats, (SELECT COUNT(*) FROM enrollments e WHERE e.batch_id = b.id AND e.status = 'active') AS enrolled, b.status, b.fee "
            + "FROM batches b LEFT JOIN courses c ON c.id = b.course_id LEFT JOIN users tu ON tu.id = b.trainer_id WHERE b.institution_id = ? "
            + (admin ? "" : "AND b.trainer_id = ? ") + "ORDER BY b.id DESC", admin ? new Object[]{i} : new Object[]{i, uid(u)}));
        out.put("live_classes", jdbc.queryForList("SELECT lc.id, lc.title, lc.batch_id, b.name AS batch, lc.scheduled_at, lc.duration_minutes, lc.platform, lc.join_url, lc.recording_url, lc.status "
            + "FROM live_classes lc LEFT JOIN batches b ON b.id = lc.batch_id WHERE lc.institution_id = ? " + (admin ? "" : "AND lc.trainer_id = ? ")
            + "ORDER BY lc.scheduled_at DESC LIMIT 100", admin ? new Object[]{i} : new Object[]{i, uid(u)}));
        out.put("facilitators", jdbc.queryForList("SELECT id, name FROM users WHERE institution_id = ? AND role_code IN ('FACILITATOR', 'INSTITUTE') AND status = 'active' ORDER BY name", i));
        out.put("institute_admin", admin);
        return out;
    }

    @Transactional
    public Map<String, Object> saveCourse(User u, Long id, Map<String, Object> b) {
        requireManager(u);
        String title = text(b.get("title"), 160, "Title", true), description = text(b.get("description"), 4000, "Description", false);
        String level = oneOf(b.get("level"), Set.of("Beginner", "Intermediate", "Advanced"), "Beginner");
        int pass = Math.max(0, Math.min(100, num(b.get("min_pass_score")) == 0 ? 60 : num(b.get("min_pass_score"))));
        boolean paid = Boolean.TRUE.equals(b.get("is_paid"));
        if (id == null) {
            Long newId = jdbc.queryForObject("INSERT INTO courses (institution_id, created_by, title, slug, description, level, is_paid, certificate_enabled, min_pass_score, status, "
                + "created_at, updated_at, version, is_latest_version) VALUES (?,?,?,?,?,?,?,1,?, 'draft', ?, ?, 1, TRUE) RETURNING id", Long.class,
                inst(u), uid(u), title, slug(title), description, level, paid ? 1 : 0, pass, DateUtil.now(), DateUtil.now());
            return course(u, newId);
        }
        ownCourse(u, id);
        jdbc.update("UPDATE courses SET title = ?, description = ?, level = ?, is_paid = ?, min_pass_score = ?, updated_at = ? WHERE id = ?",
            title, description, level, paid ? 1 : 0, pass, DateUtil.now(), id);
        return course(u, id);
    }

    @Transactional
    public Map<String, Object> setCourseStatus(User u, long id, boolean publish) {
        ownCourse(u, id);
        if (publish) {
            Integer lessons = jdbc.queryForObject("SELECT COUNT(*) FROM lessons WHERE course_id = ? AND status = 'published'", Integer.class, id);
            if (lessons == null || lessons == 0) throw new SupportException(409, "LRN-010", "Publish at least one lesson first.");
        }
        jdbc.update("UPDATE courses SET status = ?, published_at = CASE WHEN ? THEN COALESCE(published_at, ?) ELSE published_at END, updated_at = ? WHERE id = ?",
            publish ? "published" : "draft", publish, DateUtil.now(), DateUtil.now(), id);
        return course(u, id);
    }

    /** The course with its modules, lessons and tests, for the editor. */
    public Map<String, Object> course(User u, long id) {
        Map<String, Object> c = ownCourse(u, id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("course", c);
        List<Map<String, Object>> modules = jdbc.queryForList("SELECT id, title, description, display_order, status FROM course_topics WHERE course_id = ? ORDER BY display_order, id", (int) id);
        for (Map<String, Object> m : modules)
            m.put("lessons", jdbc.queryForList("SELECT id, title, content_type, content_url, pdf_url, content_text, duration_minutes, is_free_preview, display_order, status "
                + "FROM lessons WHERE topic_id = ? ORDER BY display_order, id", num(m.get("id"))));
        out.put("modules", modules);
        List<Map<String, Object>> tests = jdbc.queryForList("SELECT id, title, time_limit_mins, pass_score, max_attempts, show_answers, status, "
            + "(SELECT COUNT(*) FROM quiz_questions qq WHERE qq.quiz_id = q.id) AS questions FROM quizzes q WHERE course_id = ? ORDER BY id", (int) id);
        for (Map<String, Object> t : tests)
            t.put("items", jdbc.queryForList("SELECT id, question_text, options_json, correct_answer, explanation, marks, chart_symbol, display_order FROM quiz_questions WHERE quiz_id = ? ORDER BY display_order, id", num(t.get("id"))));
        out.put("tests", tests);
        return out;
    }

    @Transactional
    public Map<String, Object> saveModule(User u, long courseId, Long moduleId, Map<String, Object> b) {
        ownCourse(u, courseId);
        String title = text(b.get("title"), 160, "Module title", true);
        int order = num(b.get("display_order"));
        if (moduleId == null)
            jdbc.update("INSERT INTO course_topics (course_id, institution_id, title, description, display_order, status, created_at) VALUES (?,?,?,?,?, 'published', ?)",
                (int) courseId, inst(u), title, text(b.get("description"), 1000, "Description", false), order, DateUtil.now());
        else if (jdbc.update("UPDATE course_topics SET title = ?, description = ?, display_order = ? WHERE id = ? AND course_id = ?", title,
                text(b.get("description"), 1000, "Description", false), order, moduleId, (int) courseId) == 0)
            throw new SupportException(404, "LRN-404", "That module was not found.");
        return course(u, courseId);
    }

    @Transactional
    public Map<String, Object> deleteModule(User u, long courseId, long moduleId) {
        ownCourse(u, courseId);
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM lessons WHERE topic_id = ?", Integer.class, (int) moduleId);
        if (n != null && n > 0) throw new SupportException(409, "LRN-011", "Remove the module's lessons first.");
        jdbc.update("DELETE FROM course_topics WHERE id = ? AND course_id = ?", moduleId, (int) courseId);
        return course(u, courseId);
    }

    @Transactional
    public Map<String, Object> saveLesson(User u, long courseId, Long lessonId, Map<String, Object> b) {
        ownCourse(u, courseId);
        int module = num(b.get("topic_id"));
        Integer okModule = jdbc.queryForObject("SELECT COUNT(*) FROM course_topics WHERE id = ? AND course_id = ?", Integer.class, module, (int) courseId);
        if (okModule == null || okModule == 0) throw new SupportException(400, "LRN-012", "Choose the lesson's module.");
        String type = oneOf(b.get("content_type"), LESSON_TYPES, "TEXT");
        String url = link(b.get("content_url"), "Video or image link"), pdf = link(b.get("pdf_url"), "PDF link");
        String body = text(b.get("content_text"), 20000, "Lesson text", false);
        if ("VIDEO".equals(type) && url == null) throw new SupportException(400, "LRN-013", "A video lesson needs its link (https://).");
        if ("PDF".equals(type) && pdf == null) throw new SupportException(400, "LRN-014", "A PDF lesson needs the PDF link (https://).");
        if ("TEXT".equals(type) && body.isBlank()) throw new SupportException(400, "LRN-015", "A text lesson needs its text.");
        String status = Boolean.FALSE.equals(b.get("published")) ? "draft" : "published";
        Object[] vals = {module, text(b.get("title"), 160, "Lesson title", true), type, url, pdf, body, Math.max(0, num(b.get("duration_minutes"))),
            Boolean.TRUE.equals(b.get("is_free_preview")) ? 1 : 0, num(b.get("display_order")), status, DateUtil.now()};
        if (lessonId == null)
            jdbc.update("INSERT INTO lessons (topic_id, title, content_type, content_url, pdf_url, content_text, duration_minutes, is_free_preview, display_order, status, updated_at, course_id, institution_id, created_at, view_count) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,0)", concat(vals, (int) courseId, inst(u), DateUtil.now()));
        else if (jdbc.update("UPDATE lessons SET topic_id = ?, title = ?, content_type = ?, content_url = ?, pdf_url = ?, content_text = ?, duration_minutes = ?, is_free_preview = ?, "
                + "display_order = ?, status = ?, updated_at = ? WHERE id = ? AND course_id = ?", concat(vals, lessonId, (int) courseId)) == 0)
            throw new SupportException(404, "LRN-404", "That lesson was not found.");
        recount(courseId);
        return course(u, courseId);
    }

    @Transactional
    public Map<String, Object> deleteLesson(User u, long courseId, long lessonId) {
        ownCourse(u, courseId);
        jdbc.update("DELETE FROM lesson_progress WHERE lesson_id = ?", (int) lessonId);
        jdbc.update("DELETE FROM lessons WHERE id = ? AND course_id = ?", lessonId, (int) courseId);
        recount(courseId);
        return course(u, courseId);
    }

    private void recount(long courseId) {
        jdbc.update("UPDATE courses SET num_lessons = (SELECT COUNT(*) FROM lessons WHERE course_id = ?), num_topics = (SELECT COUNT(*) FROM course_topics WHERE course_id = ?), "
            + "num_quizzes = (SELECT COUNT(*) FROM quizzes WHERE course_id = ?) WHERE id = ?", (int) courseId, (int) courseId, (int) courseId, courseId);
    }

    // ── Tests ───────────────────────────────────────────────────────────────

    @Transactional
    public Map<String, Object> saveTest(User u, long courseId, Long testId, Map<String, Object> b) {
        ownCourse(u, courseId);
        String title = text(b.get("title"), 160, "Test title", true);
        int limit = Math.max(1, Math.min(300, num(b.get("time_limit_mins")) == 0 ? 20 : num(b.get("time_limit_mins"))));
        int pass = Math.max(1, Math.min(100, num(b.get("pass_score")) == 0 ? 60 : num(b.get("pass_score"))));
        int attempts = Math.max(1, Math.min(10, num(b.get("max_attempts")) == 0 ? 3 : num(b.get("max_attempts"))));
        int show = Boolean.FALSE.equals(b.get("show_answers")) ? 0 : 1;
        String status = Boolean.TRUE.equals(b.get("published")) ? "published" : "draft";
        if ("published".equals(status) && testId != null) {
            Integer q = jdbc.queryForObject("SELECT COUNT(*) FROM quiz_questions WHERE quiz_id = ?", Integer.class, testId.intValue());
            if (q == null || q == 0) throw new SupportException(409, "LRN-016", "Add at least one question before publishing the test.");
        } else if ("published".equals(status)) throw new SupportException(409, "LRN-016", "Add at least one question before publishing the test.");
        if (testId == null)
            jdbc.update("INSERT INTO quizzes (institution_id, course_id, created_by, title, quiz_type, time_limit_mins, pass_score, max_attempts, shuffle_questions, show_answers, status, created_at, updated_at) "
                + "VALUES (?,?,?,?, 'MOCK', ?,?,?,0,?,?,?,?)", inst(u), (int) courseId, uid(u), title, limit, pass, attempts, show, status, DateUtil.now(), DateUtil.now());
        else if (jdbc.update("UPDATE quizzes SET title = ?, time_limit_mins = ?, pass_score = ?, max_attempts = ?, show_answers = ?, status = ?, updated_at = ? WHERE id = ? AND course_id = ?",
                title, limit, pass, attempts, show, status, DateUtil.now(), testId, (int) courseId) == 0)
            throw new SupportException(404, "LRN-404", "That test was not found.");
        recount(courseId);
        return course(u, courseId);
    }

    /** A multiple-choice question: 2 to 6 options, one correct. Scenario questions may name a stored chart's symbol. */
    @Transactional
    public Map<String, Object> addQuestion(User u, long courseId, long testId, Map<String, Object> b) {
        ownCourse(u, courseId);
        Integer ok = jdbc.queryForObject("SELECT COUNT(*) FROM quizzes WHERE id = ? AND course_id = ?", Integer.class, testId, (int) courseId);
        if (ok == null || ok == 0) throw new SupportException(404, "LRN-404", "That test was not found.");
        List<String> options = new ArrayList<>();
        if (b.get("options") instanceof Collection<?> c) for (Object o : c) { String s = text(o, 300, "Option", false); if (!s.isBlank()) options.add(s); }
        if (options.size() < 2 || options.size() > 6) throw new SupportException(400, "LRN-017", "Give 2 to 6 options.");
        int correct = num(b.get("correct"));
        if (correct < 0 || correct >= options.size()) throw new SupportException(400, "LRN-018", "Mark which option is correct.");
        String symbol = str(b.get("chart_symbol")).trim().toUpperCase(Locale.ROOT);
        if (!symbol.isEmpty() && !symbol.matches("[A-Z0-9&-]{1,30}")) throw new SupportException(400, "LRN-019", "The chart symbol may hold letters, digits, & and - only.");
        jdbc.update("INSERT INTO quiz_questions (quiz_id, institution_id, question_text, question_type, options_json, correct_answer, explanation, marks, display_order, chart_symbol, created_at) "
            + "VALUES (?,?,?, 'MCQ', ?,?,?,?, (SELECT COALESCE(MAX(display_order), 0) + 1 FROM quiz_questions WHERE quiz_id = ?), ?, ?)",
            (int) testId, inst(u), text(b.get("question_text"), 2000, "Question", true), json(options), String.valueOf(correct),
            text(b.get("explanation"), 2000, "Explanation", false), Math.max(1, Math.min(10, num(b.get("marks")) == 0 ? 1 : num(b.get("marks")))), (int) testId,
            symbol.isEmpty() ? null : symbol, DateUtil.now());
        jdbc.update("UPDATE quizzes SET total_questions = (SELECT COUNT(*) FROM quiz_questions WHERE quiz_id = ?), total_marks = (SELECT COALESCE(SUM(marks), 0) FROM quiz_questions WHERE quiz_id = ?) WHERE id = ?",
            (int) testId, (int) testId, testId);
        return course(u, courseId);
    }

    @Transactional
    public Map<String, Object> deleteQuestion(User u, long courseId, long questionId) {
        ownCourse(u, courseId);
        jdbc.update("DELETE FROM quiz_questions WHERE id = ? AND quiz_id IN (SELECT id FROM quizzes WHERE course_id = ?)", questionId, (int) courseId);
        return course(u, courseId);
    }

    // ── Batches, enrolment, live classes ────────────────────────────────────

    @Transactional
    public Map<String, Object> saveBatch(User u, Long id, Map<String, Object> b) {
        requireManager(u);
        int course = num(b.get("course_id"));
        if (one("SELECT id FROM courses WHERE id = ? AND institution_id = ?", (long) course, inst(u)) == null) throw new SupportException(400, "LRN-020", "Choose the batch's course.");
        int trainer = instituteAdmin(u) && num(b.get("trainer_id")) > 0 ? num(b.get("trainer_id")) : uid(u);
        if (one("SELECT id FROM users WHERE id = ? AND institution_id = ?", (long) trainer, inst(u)) == null) throw new SupportException(400, "LRN-021", "The facilitator must belong to this institute.");
        int seats = Math.max(1, Math.min(5000, num(b.get("max_seats")) == 0 ? 30 : num(b.get("max_seats"))));
        String start = date(b.get("start_date"), "Start date"), end = date(b.get("end_date"), "End date");
        if (start == null || end == null) throw new SupportException(400, "LRN-026", "Give the batch's start and end dates.");
        if (end.compareTo(start) < 0) throw new SupportException(400, "LRN-022", "The end date is before the start date.");
        Object[] vals = {course, trainer, text(b.get("name"), 120, "Batch name", true), start, end, seats, oneOf(b.get("mode"), Set.of("ONLINE", "OFFLINE", "HYBRID"), "ONLINE"),
            Math.max(0, dbl(b.get("fee"))), DateUtil.now()};
        if (id == null) {
            String code = "B" + DateUtil.todayDate().getYear() % 100 + "-" + Integer.toString(RANDOM.nextInt(46656 * 36), 36).toUpperCase(Locale.ROOT);
            jdbc.update("INSERT INTO batches (course_id, trainer_id, name, start_date, end_date, max_seats, mode, fee, updated_at, institution_id, batch_code, current_seats, status, created_at) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?,?,0, 'active', ?)", concat(vals, inst(u), code, DateUtil.now()));
        } else {
            ownBatch(u, id);
            Integer enrolled = jdbc.queryForObject("SELECT COUNT(*) FROM enrollments WHERE batch_id = ? AND status = 'active'", Integer.class, id.intValue());
            if (enrolled != null && seats < enrolled) throw new SupportException(409, "LRN-023", "The batch already has " + enrolled + " students; seats cannot be fewer.");
            jdbc.update("UPDATE batches SET course_id = ?, trainer_id = ?, name = ?, start_date = ?, end_date = ?, max_seats = ?, mode = ?, fee = ?, updated_at = ? WHERE id = ?", concat(vals, id));
        }
        return overview(u);
    }

    public Map<String, Object> batchStudents(User u, long batchId) {
        ownBatch(u, batchId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enrolled", jdbc.queryForList("SELECT u.id, u.name, u.tr_user_id, e.enrolled_at, e.progress_pct FROM enrollments e JOIN users u ON u.id = e.user_id "
            + "WHERE e.batch_id = ? AND e.status = 'active' ORDER BY u.name", (int) batchId));
        out.put("available", jdbc.queryForList("SELECT id, name, tr_user_id FROM users WHERE institution_id = ? AND role_code = 'STUDENT' AND status = 'active' "
            + "AND id NOT IN (SELECT user_id FROM enrollments WHERE batch_id = ? AND status = 'active') ORDER BY name", inst(u), (int) batchId));
        return out;
    }

    @Transactional
    public Map<String, Object> enrol(User u, long batchId, List<Long> userIds) {
        Map<String, Object> b = ownBatch(u, batchId);
        int seats = num(b.get("max_seats"));
        for (Long sid : userIds) {
            Map<String, Object> s = one("SELECT id, name FROM users WHERE id = ? AND institution_id = ? AND role_code = 'STUDENT'", sid, inst(u));
            if (s == null) throw new SupportException(400, "LRN-024", "Only students of this institute can join its batches.");
            Integer taken = jdbc.queryForObject("SELECT COUNT(*) FROM enrollments WHERE batch_id = ? AND status = 'active'", Integer.class, (int) batchId);
            Integer already = jdbc.queryForObject("SELECT COUNT(*) FROM enrollments WHERE batch_id = ? AND user_id = ? AND status = 'active'", Integer.class, (int) batchId, sid.intValue());
            if (already != null && already > 0) continue;
            if (taken != null && taken >= seats) throw new SupportException(409, "LRN-025", "The batch is full (" + seats + " seats).");
            jdbc.update("INSERT INTO enrollments (institution_id, course_id, batch_id, user_id, enrolled_by, enrollment_type, status, progress_pct, enrolled_at) VALUES (?,?,?,?,?, 'BATCH', 'active', 0, ?)",
                inst(u), num(b.get("course_id")), (int) batchId, sid.intValue(), uid(u), DateUtil.now());
            notices.notify(sid, "LEARNING_ENROLLED", "You joined " + b.get("name"), "Open My Learning to start.", "/learning");
        }
        jdbc.update("UPDATE batches SET current_seats = (SELECT COUNT(*) FROM enrollments WHERE batch_id = ? AND status = 'active') WHERE id = ?", (int) batchId, batchId);
        return batchStudents(u, batchId);
    }

    @Transactional
    public Map<String, Object> unenrol(User u, long batchId, long studentId) {
        ownBatch(u, batchId);
        jdbc.update("UPDATE enrollments SET status = 'removed' WHERE batch_id = ? AND user_id = ? AND status = 'active'", (int) batchId, (int) studentId);
        jdbc.update("UPDATE batches SET current_seats = (SELECT COUNT(*) FROM enrollments WHERE batch_id = ? AND status = 'active') WHERE id = ?", (int) batchId, batchId);
        return batchStudents(u, batchId);
    }

    /** Lessons done, best test scores, certificate and paper-trading activity for each student of a batch. */
    public Map<String, Object> progress(User u, long batchId) {
        Map<String, Object> b = ownBatch(u, batchId);
        int course = num(b.get("course_id"));
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM lessons WHERE course_id = ? AND status = 'published'", Integer.class, course);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT u.id, u.name, u.tr_user_id, "
            + "(SELECT COUNT(*) FROM lesson_progress p JOIN lessons l ON l.id = p.lesson_id WHERE p.user_id = u.id AND p.course_id = ? AND p.completed = 1 AND l.status = 'published') AS lessons_done, "
            + "(SELECT MAX(a.score_pct) FROM quiz_attempts a JOIN quizzes q ON q.id = a.quiz_id WHERE a.user_id = u.id AND q.course_id = ? AND a.status = 'submitted') AS best_score, "
            + "(SELECT COUNT(*) FROM quiz_attempts a JOIN quizzes q ON q.id = a.quiz_id WHERE a.user_id = u.id AND q.course_id = ? AND a.status = 'submitted') AS attempts, "
            + "(SELECT certificate_number FROM certificates c WHERE c.user_id = u.id AND c.course_id = ? AND COALESCE(c.revoked, 0) = 0 LIMIT 1) AS certificate, "
            + "(SELECT COUNT(*) FROM paper_trades pt WHERE pt.user_id = u.id) AS paper_trades, "
            + "(SELECT COUNT(*) FROM paper_trades pt WHERE pt.user_id = u.id AND pt.status = 'CLOSED') AS paper_closed, "
            + "(SELECT ROUND(CAST(SUM(pt.pnl) AS numeric), 2) FROM paper_trades pt WHERE pt.user_id = u.id AND pt.status = 'CLOSED') AS paper_pnl "
            + "FROM enrollments e JOIN users u ON u.id = e.user_id WHERE e.batch_id = ? AND e.status = 'active' ORDER BY u.name",
            course, course, course, course, (int) batchId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("batch", b);
        out.put("lessons_total", total == null ? 0 : total);
        out.put("rows", rows);
        return out;
    }

    @Transactional
    public Map<String, Object> saveLiveClass(User u, Long id, Map<String, Object> b) {
        Map<String, Object> batch = ownBatch(u, num(b.get("batch_id")));
        String join = link(b.get("join_url"), "Meeting link"), rec = link(b.get("recording_url"), "Recording link");
        if (join == null) throw new SupportException(400, "LRN-030", "Paste the Zoom or Google Meet link (https://).");
        String platform = join.contains("zoom.") ? "ZOOM" : join.contains("meet.google.") ? "MEET" : "OTHER";
        String at = str(b.get("scheduled_at")).trim().replace('T', ' ');
        try { LocalDateTime.parse(at.replace(' ', 'T').substring(0, Math.min(16, at.length()))); } catch (Exception e) { throw new SupportException(400, "LRN-031", "Give the class date and time."); }
        Object[] vals = {num(batch.get("id")), num(batch.get("course_id")), text(b.get("title"), 160, "Class title", true), at, Math.max(15, Math.min(480, num(b.get("duration_minutes")) == 0 ? 60 : num(b.get("duration_minutes")))),
            platform, join, rec, rec != null ? "completed" : "scheduled", DateUtil.now()};
        if (id == null) {
            jdbc.update("INSERT INTO live_classes (batch_id, course_id, title, scheduled_at, duration_minutes, platform, join_url, recording_url, status, updated_at, institution_id, trainer_id, created_at) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)", concat(vals, inst(u), uid(u), DateUtil.now()));
            for (Map<String, Object> s : jdbc.queryForList("SELECT user_id FROM enrollments WHERE batch_id = ? AND status = 'active'", num(batch.get("id"))))
                notices.notify(((Number) s.get("user_id")).longValue(), "LEARNING_CLASS", "Live class: " + vals[2], "On " + at + ". The link is in My Learning.", "/learning");
        } else if (jdbc.update("UPDATE live_classes SET batch_id = ?, course_id = ?, title = ?, scheduled_at = ?, duration_minutes = ?, platform = ?, join_url = ?, recording_url = ?, status = ?, updated_at = ? "
                + "WHERE id = ? AND institution_id = ?", concat(vals, id, inst(u))) == 0)
            throw new SupportException(404, "LRN-404", "That class was not found.");
        return overview(u);
    }

    // ── Learners ────────────────────────────────────────────────────────────

    /** Courses the student is enrolled in, plus free published courses of their institute. */
    public Map<String, Object> mine(User u) {
        int me = uid(u), i = inst(u);
        List<Map<String, Object>> courses = jdbc.queryForList("SELECT c.id, c.title, c.short_description, c.description, c.level, c.min_pass_score, "
            + "(SELECT COUNT(*) FROM lessons l WHERE l.course_id = c.id AND l.status = 'published') AS lessons, "
            + "(SELECT COUNT(*) FROM lesson_progress p JOIN lessons l ON l.id = p.lesson_id WHERE p.user_id = ? AND p.course_id = c.id AND p.completed = 1 AND l.status = 'published') AS done, "
            + "(SELECT certificate_number FROM certificates ce WHERE ce.user_id = ? AND ce.course_id = c.id AND COALESCE(ce.revoked, 0) = 0 LIMIT 1) AS certificate, "
            + "(SELECT b.name FROM enrollments e JOIN batches b ON b.id = e.batch_id WHERE e.user_id = ? AND e.course_id = c.id AND e.status = 'active' LIMIT 1) AS batch "
            + "FROM courses c WHERE c.institution_id = ? AND c.status = 'published' AND (c.id IN (SELECT course_id FROM enrollments WHERE user_id = ? AND status = 'active') OR COALESCE(c.is_paid, 0) = 0) "
            + "ORDER BY c.title", me, me, me, i, me);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("courses", courses);
        out.put("classes", jdbc.queryForList("SELECT lc.id, lc.title, lc.scheduled_at, lc.duration_minutes, lc.platform, lc.join_url, lc.recording_url, b.name AS batch FROM live_classes lc "
            + "JOIN enrollments e ON e.batch_id = lc.batch_id AND e.user_id = ? AND e.status = 'active' JOIN batches b ON b.id = lc.batch_id ORDER BY lc.scheduled_at DESC LIMIT 50", me));
        out.put("certificates", jdbc.queryForList("SELECT ce.id, ce.certificate_number, ce.issued_at, ce.final_score, c.title FROM certificates ce JOIN courses c ON c.id = ce.course_id "
            + "WHERE ce.user_id = ? AND COALESCE(ce.revoked, 0) = 0 ORDER BY ce.id DESC", me));
        out.put("comments", jdbc.queryForList("SELECT jc.id, jc.journal_id, jc.body, jc.created_at, au.name AS author FROM journal_comment jc LEFT JOIN users au ON au.id = jc.author_id "
            + "WHERE jc.student_id = ? ORDER BY jc.id DESC LIMIT 50", u.getId()));
        return out;
    }

    Map<String, Object> learnable(User u, long courseId) {
        Map<String, Object> c = one("SELECT * FROM courses WHERE id = ? AND institution_id = ? AND status = 'published' AND (COALESCE(is_paid, 0) = 0 "
            + "OR id IN (SELECT course_id FROM enrollments WHERE user_id = ? AND status = 'active'))", courseId, inst(u), uid(u));
        if (c == null) throw new SupportException(404, "LRN-404", "That course is not open to you.");
        return c;
    }

    public Map<String, Object> learn(User u, long courseId) {
        Map<String, Object> c = learnable(u, courseId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("course", Map.of("id", c.get("id"), "title", str(c.get("title")), "description", str(c.get("description")), "level", str(c.get("level"))));
        List<Map<String, Object>> modules = jdbc.queryForList("SELECT id, title, description FROM course_topics WHERE course_id = ? ORDER BY display_order, id", (int) courseId);
        for (Map<String, Object> m : modules)
            m.put("lessons", jdbc.queryForList("SELECT l.id, l.title, l.content_type, l.content_url, l.pdf_url, l.content_text, l.duration_minutes, "
                + "COALESCE((SELECT p.completed FROM lesson_progress p WHERE p.user_id = ? AND p.lesson_id = l.id LIMIT 1), 0) AS completed "
                + "FROM lessons l WHERE l.topic_id = ? AND l.status = 'published' ORDER BY l.display_order, l.id", uid(u), num(m.get("id"))));
        out.put("modules", modules);
        out.put("tests", jdbc.queryForList("SELECT q.id, q.title, q.time_limit_mins, q.pass_score, q.max_attempts, q.total_questions, "
            + "(SELECT COUNT(*) FROM quiz_attempts a WHERE a.quiz_id = q.id AND a.user_id = ? AND a.status = 'submitted') AS attempts, "
            + "(SELECT MAX(a.score_pct) FROM quiz_attempts a WHERE a.quiz_id = q.id AND a.user_id = ? AND a.status = 'submitted') AS best, "
            + "(SELECT MAX(a.passed) FROM quiz_attempts a WHERE a.quiz_id = q.id AND a.user_id = ? AND a.status = 'submitted') AS passed "
            + "FROM quizzes q WHERE q.course_id = ? AND q.status = 'published' ORDER BY q.id", uid(u), uid(u), uid(u), (int) courseId));
        out.put("certificate", one("SELECT id, certificate_number, issued_at FROM certificates WHERE user_id = ? AND course_id = ? AND COALESCE(revoked, 0) = 0 LIMIT 1", (long) uid(u), (int) courseId));
        return out;
    }

    @Transactional
    public Map<String, Object> complete(User u, long lessonId) {
        Map<String, Object> l = one("SELECT id, course_id FROM lessons WHERE id = ? AND status = 'published'", lessonId);
        if (l == null) throw new SupportException(404, "LRN-404", "That lesson was not found.");
        long course = ((Number) l.get("course_id")).longValue();
        learnable(u, course);
        if (jdbc.update("UPDATE lesson_progress SET completed = 1, progress_pct = 100, completed_at = COALESCE(completed_at, ?), updated_at = ? WHERE user_id = ? AND lesson_id = ?",
                DateUtil.now(), DateUtil.now(), uid(u), (int) lessonId) == 0)
            jdbc.update("INSERT INTO lesson_progress (user_id, lesson_id, course_id, institution_id, started, completed, progress_pct, completed_at, updated_at) VALUES (?,?,?,?,1,1,100,?,?)",
                uid(u), (int) lessonId, (int) course, inst(u), DateUtil.now(), DateUtil.now());
        updateEnrollment(u, course);
        maybeCertify(u, course);
        return learn(u, course);
    }

    /** Starts a timed attempt: the questions go out without their answers, and the server keeps the deadline. */
    @Transactional
    public Map<String, Object> start(User u, long testId) {
        Map<String, Object> q = one("SELECT * FROM quizzes WHERE id = ? AND status = 'published'", testId);
        if (q == null) throw new SupportException(404, "LRN-404", "That test was not found.");
        learnable(u, num(q.get("course_id")));
        Integer used = jdbc.queryForObject("SELECT COUNT(*) FROM quiz_attempts WHERE quiz_id = ? AND user_id = ? AND status = 'submitted'", Integer.class, (int) testId, uid(u));
        int max = Math.max(1, num(q.get("max_attempts")));
        if (used != null && used >= max) throw new SupportException(409, "LRN-040", "You have used all " + max + " attempts.");
        jdbc.update("UPDATE quiz_attempts SET status = 'abandoned' WHERE quiz_id = ? AND user_id = ? AND status = 'in_progress'", (int) testId, uid(u));
        Instant deadline = Instant.now().plusSeconds(60L * Math.max(1, num(q.get("time_limit_mins"))));
        Long id = jdbc.queryForObject("INSERT INTO quiz_attempts (quiz_id, user_id, institution_id, attempt_number, started_at, status, deadline_at) VALUES (?,?,?,?,?, 'in_progress', ?) RETURNING id",
            Long.class, (int) testId, uid(u), inst(u), (used == null ? 0 : used) + 1, DateUtil.now(), java.sql.Timestamp.from(deadline));
        List<Map<String, Object>> qs = jdbc.queryForList("SELECT id, question_text, options_json, marks, chart_symbol FROM quiz_questions WHERE quiz_id = ? ORDER BY display_order, id", (int) testId);
        for (Map<String, Object> x : qs) x.put("options", parseList(str(x.remove("options_json"))));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("attempt_id", id);
        out.put("title", q.get("title"));
        out.put("deadline", deadline.toString());
        out.put("seconds", 60L * Math.max(1, num(q.get("time_limit_mins"))));
        out.put("questions", qs);
        return out;
    }

    /** Scores on the server. Answers after the deadline (with 30 s for the network) are refused. */
    @Transactional
    public Map<String, Object> submit(User u, long attemptId, Map<String, Object> answers) {
        Map<String, Object> a = one("SELECT * FROM quiz_attempts WHERE id = ? AND user_id = ?", attemptId, uid(u));
        if (a == null) throw new SupportException(404, "LRN-404", "That attempt was not found.");
        if (!"in_progress".equals(a.get("status"))) throw new SupportException(409, "LRN-041", "This attempt is already closed.");
        Instant deadline = a.get("deadline_at") instanceof java.sql.Timestamp t ? t.toInstant() : Instant.now();
        boolean late = Instant.now().isAfter(deadline.plusSeconds(30));
        Map<String, Object> q = one("SELECT * FROM quizzes WHERE id = ?", (long) num(a.get("quiz_id")));
        List<Map<String, Object>> qs = jdbc.queryForList("SELECT id, question_text, options_json, correct_answer, explanation, marks FROM quiz_questions WHERE quiz_id = ? ORDER BY display_order, id", num(a.get("quiz_id")));
        double score = 0, max = 0;
        List<Map<String, Object>> review = new ArrayList<>();
        Map<String, Object> given = new LinkedHashMap<>();
        for (Map<String, Object> x : qs) {
            int marks = Math.max(1, num(x.get("marks")));
            max += marks;
            String key = String.valueOf(x.get("id"));
            Object pick = late ? null : answers.get(key);
            boolean right = pick != null && String.valueOf(num(pick)).equals(str(x.get("correct_answer"))) && !String.valueOf(pick).isBlank();
            if (right) score += marks;
            given.put(key, pick);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", x.get("id"));
            r.put("question_text", x.get("question_text"));
            r.put("options", parseList(str(x.get("options_json"))));
            r.put("your_answer", pick);
            r.put("correct", right);
            if (num(q.get("show_answers")) == 1) { r.put("correct_answer", num(x.get("correct_answer"))); r.put("explanation", x.get("explanation")); }
            review.add(r);
        }
        double pct = max == 0 ? 0 : Math.round(score * 1000.0 / max) / 10.0;
        boolean passed = !late && pct >= num(q.get("pass_score"));
        jdbc.update("UPDATE quiz_attempts SET submitted_at = ?, score = ?, max_score = ?, score_pct = ?, passed = ?, answers_json = ?, status = 'submitted' WHERE id = ?",
            DateUtil.now(), score, max, pct, passed ? 1 : 0, json(given), attemptId);
        long course = num(q.get("course_id"));
        if (passed) maybeCertify(u, course);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("score", score);
        out.put("max", max);
        out.put("pct", pct);
        out.put("passed", passed);
        out.put("late", late);
        out.put("pass_score", num(q.get("pass_score")));
        out.put("review", review);
        out.put("certificate", one("SELECT id, certificate_number FROM certificates WHERE user_id = ? AND course_id = ? AND COALESCE(revoked, 0) = 0 LIMIT 1", (long) uid(u), (int) course));
        return out;
    }

    private void updateEnrollment(User u, long course) {
        Integer total = jdbc.queryForObject("SELECT COUNT(*) FROM lessons WHERE course_id = ? AND status = 'published'", Integer.class, (int) course);
        Integer done = jdbc.queryForObject("SELECT COUNT(*) FROM lesson_progress p JOIN lessons l ON l.id = p.lesson_id WHERE p.user_id = ? AND p.course_id = ? AND p.completed = 1 AND l.status = 'published'",
            Integer.class, uid(u), (int) course);
        int pct = total == null || total == 0 ? 0 : (int) Math.round((done == null ? 0 : done) * 100.0 / total);
        jdbc.update("UPDATE enrollments SET progress_pct = ? WHERE user_id = ? AND course_id = ? AND status = 'active'", pct, uid(u), (int) course);
    }

    /** Every published lesson done and every published test passed: one certificate, numbered, with a verification code. */
    void maybeCertify(User u, long course) {
        Map<String, Object> c = one("SELECT id, title, certificate_enabled FROM courses WHERE id = ?", course);
        if (c == null || num(c.get("certificate_enabled")) == 0) return;
        Integer have = jdbc.queryForObject("SELECT COUNT(*) FROM certificates WHERE user_id = ? AND course_id = ? AND COALESCE(revoked, 0) = 0", Integer.class, uid(u), (int) course);
        if (have != null && have > 0) return;
        Integer missingLessons = jdbc.queryForObject("SELECT COUNT(*) FROM lessons l WHERE l.course_id = ? AND l.status = 'published' AND NOT EXISTS "
            + "(SELECT 1 FROM lesson_progress p WHERE p.lesson_id = l.id AND p.user_id = ? AND p.completed = 1)", Integer.class, (int) course, uid(u));
        Integer missingTests = jdbc.queryForObject("SELECT COUNT(*) FROM quizzes q WHERE q.course_id = ? AND q.status = 'published' AND NOT EXISTS "
            + "(SELECT 1 FROM quiz_attempts a WHERE a.quiz_id = q.id AND a.user_id = ? AND a.passed = 1)", Integer.class, (int) course, uid(u));
        Integer lessons = jdbc.queryForObject("SELECT COUNT(*) FROM lessons WHERE course_id = ? AND status = 'published'", Integer.class, (int) course);
        if (lessons == null || lessons == 0 || (missingLessons != null && missingLessons > 0) || (missingTests != null && missingTests > 0)) return;
        Double best = jdbc.queryForObject("SELECT AVG(best) FROM (SELECT MAX(a.score_pct) AS best FROM quiz_attempts a JOIN quizzes q ON q.id = a.quiz_id "
            + "WHERE q.course_id = ? AND a.user_id = ? AND a.status = 'submitted' GROUP BY a.quiz_id) t", Double.class, (int) course, uid(u));
        byte[] t = new byte[12];
        RANDOM.nextBytes(t);
        String token = HexFormat.of().formatHex(t);
        String number = "TR-CERT-" + DateUtil.todayDate().getYear() + "-" + token.substring(0, 8).toUpperCase(Locale.ROOT);
        // A certificate belongs to an enrolment; a free course taken without a batch gets a self-enrolment here.
        Long enrolment = jdbc.queryForList("SELECT id FROM enrollments WHERE user_id = ? AND course_id = ? AND status = 'active' ORDER BY id LIMIT 1", Long.class, uid(u), (int) course)
            .stream().findFirst().orElseGet(() -> jdbc.queryForObject("INSERT INTO enrollments (institution_id, course_id, user_id, enrolled_by, enrollment_type, status, progress_pct, enrolled_at) "
                + "VALUES (?,?,?,?, 'SELF', 'active', 100, ?) RETURNING id", Long.class, inst(u), (int) course, uid(u), uid(u), DateUtil.now()));
        jdbc.update("INSERT INTO certificates (institution_id, user_id, course_id, enrollment_id, certificate_number, issued_at, final_score, revoked, verification_token, min_score_met) VALUES (?,?,?,?,?,?,?,0,?,TRUE)",
            inst(u), uid(u), (int) course, enrolment, number, DateUtil.now(), best, token);
        jdbc.update("UPDATE enrollments SET certificate_issued = 1, completed_at = COALESCE(completed_at, ?), status = status WHERE user_id = ? AND course_id = ?", DateUtil.now(), uid(u), (int) course);
        notices.notify(u.getId(), "LEARNING_CERTIFICATE", "Certificate issued: " + c.get("title"), "Number " + number + ". Open My Learning to view or print it.", "/learning");
    }

    public Map<String, Object> certificate(User u, long id) {
        Map<String, Object> c = one("SELECT ce.certificate_number, ce.issued_at, ce.final_score, ce.verification_token, c.title, u.name AS learner, i.name AS institute "
            + "FROM certificates ce JOIN courses c ON c.id = ce.course_id JOIN users u ON u.id = ce.user_id LEFT JOIN institutions i ON i.id = ce.institution_id "
            + "WHERE ce.id = ? AND COALESCE(ce.revoked, 0) = 0 AND (ce.user_id = ? OR (ce.institution_id = ? AND ?))", id, uid(u), inst(u), permissions.of(u).contains("learning.edit"));
        if (c == null) throw new SupportException(404, "LRN-404", "That certificate was not found.");
        return c;
    }

    /** Public check of a certificate by its code: name, course and date only. */
    public Map<String, Object> verify(String token) {
        if (token == null || !token.matches("[0-9a-f]{24}")) throw new SupportException(404, "LRN-404", "No certificate has this code.");
        Map<String, Object> c = one("SELECT ce.certificate_number, ce.issued_at, c.title, u.name AS learner, i.name AS institute, COALESCE(ce.revoked, 0) AS revoked "
            + "FROM certificates ce JOIN courses c ON c.id = ce.course_id JOIN users u ON u.id = ce.user_id LEFT JOIN institutions i ON i.id = ce.institution_id WHERE ce.verification_token = ?", token);
        if (c == null) throw new SupportException(404, "LRN-404", "No certificate has this code.");
        return c;
    }

    // ── Facilitator comments on journals ────────────────────────────────────

    /** A read-only view of a student's trade journal, with comments. Students of the institute (a facilitator: their own students). */
    public Map<String, Object> journal(User u, long studentId) {
        requireManager(u);
        Map<String, Object> s = one("SELECT id, name, tr_user_id, parent_user_id FROM users WHERE id = ? AND institution_id = ? AND role_code = 'STUDENT'", studentId, inst(u));
        if (s == null) throw new SupportException(404, "LRN-404", "That student was not found.");
        if (!instituteAdmin(u)) {
            Integer teaches = jdbc.queryForObject("SELECT COUNT(*) FROM enrollments e JOIN batches b ON b.id = e.batch_id WHERE e.user_id = ? AND b.trainer_id = ? AND e.status = 'active'",
                Integer.class, (int) studentId, uid(u));
            if ((teaches == null || teaches == 0) && num(s.get("parent_user_id")) != uid(u)) throw new SupportException(403, "LRN-403", "Only the student's facilitator or the Institute Admin can read this journal.");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("student", s);
        out.put("entries", jdbc.queryForList("SELECT id, trade_ref, symbol, trade_type, trading_mode, quantity, buy_price, sell_price, net_profit_loss, outcome, user_remarks, created_at "
            + "FROM trading_journal WHERE user_id = ? ORDER BY id DESC LIMIT 200", studentId));
        out.put("comments", jdbc.queryForList("SELECT jc.id, jc.journal_id, jc.body, jc.created_at, au.name AS author FROM journal_comment jc LEFT JOIN users au ON au.id = jc.author_id "
            + "WHERE jc.student_id = ? ORDER BY jc.id DESC", studentId));
        return out;
    }

    @Transactional
    public Map<String, Object> comment(User u, long studentId, Long journalId, String body) {
        journal(u, studentId);
        String text = text(body, 2000, "Comment", true);
        if (journalId != null) {
            Integer own = jdbc.queryForObject("SELECT COUNT(*) FROM trading_journal WHERE id = ? AND user_id = ?", Integer.class, journalId, studentId);
            if (own == null || own == 0) throw new SupportException(404, "LRN-404", "That journal entry was not found.");
        }
        jdbc.update("INSERT INTO journal_comment (student_id, journal_id, author_id, body) VALUES (?,?,?,?)", studentId, journalId, u.getId(), text);
        notices.notify(studentId, "LEARNING_COMMENT", u.getName() + " commented on your journal", text.length() > 140 ? text.substring(0, 139) + "…" : text, "/learning");
        return journal(u, studentId);
    }

    public List<Map<String, Object>> students(User u) {
        requireManager(u);
        return jdbc.queryForList("SELECT id, name, tr_user_id FROM users WHERE institution_id = ? AND role_code = 'STUDENT' AND status = 'active' ORDER BY name", inst(u));
    }

    // ── Helpers ─────────────────────────────────────────────────────────────

    Map<String, Object> one(String sql, Object... args) { return jdbc.queryForList(sql, args).stream().findFirst().orElse(null); }

    static Object[] concat(Object[] a, Object... b) { Object[] o = Arrays.copyOf(a, a.length + b.length); System.arraycopy(b, 0, o, a.length, b.length); return o; }
    static String str(Object o) { return o == null ? "" : String.valueOf(o); }
    static int num(Object o) { if (o instanceof Number n) return n.intValue(); try { return Integer.parseInt(str(o).trim()); } catch (Exception e) { return 0; } }
    static double dbl(Object o) { if (o instanceof Number n) return n.doubleValue(); try { return Double.parseDouble(str(o).trim()); } catch (Exception e) { return 0; } }

    static String text(Object o, int max, String label, boolean required) {
        String v = str(o).replaceAll("[\\p{Cntrl}&&[^\n\t]]", "").trim();
        if (required && v.isEmpty()) throw new SupportException(400, "LRN-001", label + " is required.");
        if (v.length() > max) throw new SupportException(400, "LRN-002", label + " may be at most " + max + " characters.");
        return v;
    }

    /** Only https links; shown as links, never embedded as HTML. */
    static String link(Object o, String label) {
        String v = str(o).trim();
        if (v.isEmpty()) return null;
        if (!LINK.matcher(v).matches() || v.length() > 1000) throw new SupportException(400, "LRN-003", label + " must be an https:// address.");
        return v;
    }

    static String oneOf(Object o, Set<String> allowed, String dflt) { String v = str(o).trim(); return allowed.contains(v) ? v : dflt; }

    static String date(Object o, String label) {
        String v = str(o).trim();
        if (v.isEmpty()) return null;
        try { return java.time.LocalDate.parse(v).toString(); } catch (Exception e) { throw new SupportException(400, "LRN-004", label + " must be a date (YYYY-MM-DD)."); }
    }

    static String slug(String title) {
        String s = title.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
        return (s.isEmpty() ? "course" : s.substring(0, Math.min(60, s.length()))) + "-" + Integer.toString(RANDOM.nextInt(1 << 20), 36);
    }

    static String json(Object o) { try { return JSON.writeValueAsString(o); } catch (Exception e) { throw new IllegalStateException(e); } }
    static List<String> parseList(String s) { try { return JSON.readValue(s, new TypeReference<List<String>>() {}); } catch (Exception e) { return List.of(); } }
}
