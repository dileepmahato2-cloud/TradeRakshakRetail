package com.traderakshak.service.insights;

import com.traderakshak.entity.User;
import com.traderakshak.security.PermissionService;
import com.traderakshak.service.AuditLog;
import com.traderakshak.service.DataLagService;
import com.traderakshak.service.insights.InsightCatalog.Filters;
import com.traderakshak.service.insights.InsightCatalog.Metric;
import com.traderakshak.service.insights.InsightsService.ListQuery;
import com.traderakshak.service.support.SupportDeskService;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.security.access.AccessDeniedException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * "The count and the list must always match." For every number on the page and four kinds of viewer, the number's
 * COUNT equals the list's total, and walking the list's pages gives exactly that many rows.
 *
 * Runs against the local database in one transaction that is rolled back at the end: it applies V123/V124 and the
 * sample data (tools/insights-sample.sql) inside the transaction when they are not there yet. Skipped when no
 * local database answers.
 */
class InsightsCountMatchesListTest {

    static Connection conn;
    static JdbcTemplate jdbc;
    static InsightsService svc;
    static PermissionService perms;

    @BeforeAll
    static void open() throws Exception {
        try {
            conn = DriverManager.getConnection("jdbc:postgresql://localhost:5432/traderakshak", "postgres",
                Optional.ofNullable(System.getenv("TR_TEST_DB_PASSWORD")).orElse("123456"));
        } catch (Exception e) {
            Assumptions.assumeTrue(false, "No local database: " + e.getMessage());
        }
        conn.setAutoCommit(false);
        Path mig = Path.of("src/main/resources/db/migration/postgresql");
        try (Statement s = conn.createStatement()) {
            if (!exists("insight_risk_rule")) s.execute(Files.readString(mig.resolve("V123__application_insights.sql")));
            if (!exists("demo_booking")) {
                try (var files = Files.list(mig)) {
                    Optional<Path> v124 = files.filter(p -> p.getFileName().toString().startsWith("V124__")).findFirst();
                    if (v124.isPresent()) s.execute(Files.readString(v124.get()));
                }
            }
            if (!hasSample()) {
                Path sample = Path.of("../tools/insights-sample.sql");
                String sql = Files.readString(sample).replaceAll("(?m)^\\\\set.*$", "").replaceAll("(?m)^BEGIN;$", "").replaceAll("(?m)^COMMIT;$", "");
                s.execute(sql);
            }
        }
        jdbc = new JdbcTemplate(new SingleConnectionDataSource(conn, true));
        perms = mock(PermissionService.class);
        when(perms.can(any(), anyString())).thenReturn(true);
        DataLagService lag = mock(DataLagService.class);
        when(lag.instituteLagDays()).thenReturn(30);
        svc = new InsightsService(jdbc, perms, mock(AuditLog.class), lag, mock(SupportDeskService.class));
    }

    static boolean exists(String table) throws Exception {
        try (Statement s = conn.createStatement(); var r = s.executeQuery("SELECT to_regclass('" + table + "') IS NOT NULL")) { r.next(); return r.getBoolean(1); }
    }

    static boolean hasSample() throws Exception {
        try (Statement s = conn.createStatement(); var r = s.executeQuery("SELECT COUNT(*) FROM users WHERE email LIKE '%@sample.insights.local'")) { r.next(); return r.getLong(1) > 0; }
    }

    @AfterAll
    static void close() throws Exception {
        if (conn != null) { conn.rollback(); conn.close(); }
    }

    static User viewer(String sql, Object... args) {
        Map<String, Object> r = jdbc.queryForMap("SELECT id, role_code, institution_id FROM users WHERE " + sql + " ORDER BY id LIMIT 1", args);
        User u = new User();
        u.setId(((Number) r.get("id")).longValue());
        u.setRoleCode((String) r.get("role_code"));
        u.setInstitutionId(r.get("institution_id") == null ? null : ((Number) r.get("institution_id")).longValue());
        return u;
    }

    static List<User> viewers() {
        User staff = viewer("role_code = 'STAFF' AND deleted_at IS NULL AND NOT EXISTS (SELECT 1 FROM acl_user_institutes a WHERE a.user_id = users.id)");
        return List.of(
            viewer("role_code = 'SUPER_ADMIN' AND lower(status) = 'active'"),
            viewer("role_code = 'INSTITUTE' AND email = 'academy@sta.demo'"),
            viewer("role_code = 'FACILITATOR' AND EXISTS (SELECT 1 FROM student_facilitator_mapping m WHERE m.facilitator_id = users.id)"),
            staff);
    }

    @Test
    void everyNumberMatchesItsList() {
        Filters f = new Filters(null, null, null, null, null, null);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        long dist = jdbc.queryForObject("SELECT COALESCE(MIN(referrer_user_id), 1) FROM referrals", Long.class);
        long inst = jdbc.queryForObject("SELECT id FROM institutions WHERE name = 'Sahi Traders Academy' UNION ALL SELECT MIN(id) FROM institutions LIMIT 1", Long.class);
        int checked = 0, nonZero = 0;
        for (User v : viewers()) {
            InsightCatalog c = svc.catalog(v, f);
            for (String[] k : InsightKeys.all(today, dist, inst)) {
                Metric m = c.metric(k[0], k[1]);
                long count = svc.count(c, m);
                Map<String, Object> list = svc.list(v, f, new ListQuery(k[0], k[1], 1, null, null, null));
                String what = v.getRoleCode() + " " + k[0] + " " + k[1];
                assertEquals(count, ((Number) list.get("total")).longValue(), what);
                assertEquals(Math.min(count, InsightsService.PAGE), ((List<?>) list.get("rows")).size(), what);
                if (count > 0 && count <= 40) {
                    Set<Object> ids = new HashSet<>();
                    for (int p = 1; p <= (count + InsightsService.PAGE - 1) / InsightsService.PAGE; p++) {
                        for (Object row : (List<?>) svc.list(v, f, new ListQuery(k[0], k[1], p, null, null, null)).get("rows"))
                            ids.add(row.toString());
                    }
                    assertEquals(count, ids.size(), what + ": walking the pages");
                }
                checked++;
                if (count > 0) nonZero++;
            }
        }
        assertTrue(nonZero > 100, "the sample data should make most numbers non-zero, got " + nonZero + " of " + checked);
    }

    @Test
    void filtersAndPastDateApplyToCountAndListAlike() {
        User sup = viewers().get(0);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Kolkata"));
        for (Filters f : List.of(new Filters(today.minusDays(60), today.minusDays(10), null, null, null, null),
                                 new Filters(null, null, today.minusDays(45), null, "RETAIL", "active"),
                                 new Filters(null, null, null, 2L, "STUDENT", null))) {
            InsightCatalog c = svc.catalog(sup, f);
            for (String key : List.of("u.total", "u.new_range", "s.all", "g.signins", "t.all", "dm.all")) {
                long count = svc.count(c, c.metric(key, ""));
                assertEquals(count, ((Number) svc.list(sup, f, new ListQuery(key, "", 1, null, null, null)).get("total")).longValue(), key + " " + f);
            }
        }
        // The headline cards and the category cards add up.
        Map<String, Object> s = svc.summary(sup, new Filters(null, null, null, null, null, null));
        List<Map<String, Object>> head = castList(s.get("headline"));
        long total = (Long) head.get(0).get("count");
        long cards = castList(s.get("cards")).stream().mapToLong(cd -> (Long) cd.get("count")).sum();
        assertEquals(total, cards, "every user is in exactly one category card");
    }

    @Test
    void searchNarrowsTheListOnly() {
        User sup = viewers().get(0);
        Filters f = new Filters(null, null, null, null, null, null);
        Map<String, Object> all = svc.list(sup, f, new ListQuery("u.total", "", 1, null, null, null));
        Map<String, Object> some = svc.list(sup, f, new ListQuery("u.total", "", 1, "sample.insights", "name", "asc"));
        assertTrue(((Number) some.get("total")).longValue() < ((Number) all.get("total")).longValue());
        assertTrue(((Number) some.get("total")).longValue() >= 200);
    }

    @Test
    void outsideTheScopeIsNotFound() {
        User fac = viewers().get(2);
        long retail = jdbc.queryForObject("SELECT MIN(id) FROM users WHERE role_code = 'RETAIL'", Long.class);
        assertThrows(AccessDeniedException.class, () -> svc.user(fac, retail));
        User inst = viewers().get(1);
        assertThrows(AccessDeniedException.class, () -> svc.user(inst, retail));
        long demo = jdbc.queryForObject("SELECT COALESCE(MIN(id), 0) FROM demo_booking", Long.class);
        assertThrows(AccessDeniedException.class, () -> svc.demo(inst, demo));
        User student = viewer("role_code = 'STUDENT'");
        assertThrows(AccessDeniedException.class, () -> svc.summary(student, new Filters(null, null, null, null, null, null)));
        User retailUser = viewer("role_code = 'RETAIL'");
        assertThrows(AccessDeniedException.class, () -> svc.list(retailUser, new Filters(null, null, null, null, null, null), new ListQuery("u.total", "", 1, null, null, null)));
    }

    @Test
    void underEighteenIsNotRecordedNotZero() {
        Map<String, Object> r = svc.risks(viewers().get(0), new Filters(null, null, null, null, null, null));
        Map<String, Object> minors = castList(r.get("risks")).stream().filter(x -> "co_minors".equals(x.get("key"))).findFirst().orElseThrow();
        assertEquals("NOT_RECORDED", minors.get("status"));
        assertNull(minors.get("count"));
    }

    /** The app's JSON writer has no Java-time support: every answer must be plain maps, numbers, text and SQL times. */
    @Test
    void everyAnswerTurnsIntoJson() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        Filters f = new Filters(null, null, null, null, null, null);
        for (User v : viewers()) {
            json.writeValueAsString(svc.me(v));
            json.writeValueAsString(svc.summary(v, f));
            json.writeValueAsString(svc.risks(v, f));
            json.writeValueAsString(svc.support(v, f));
            json.writeValueAsString(svc.usage(v, f));
            json.writeValueAsString(svc.list(v, f, new ListQuery("u.total", "", 1, null, null, null)));
        }
        User sup = viewers().get(0);
        json.writeValueAsString(svc.sales(sup, f));
        json.writeValueAsString(svc.ruleList(sup));
        long uid = jdbc.queryForObject("SELECT MIN(id) FROM users WHERE email LIKE '%@sample.insights.local'", Long.class);
        json.writeValueAsString(svc.user(sup, uid));
        long demo = jdbc.queryForObject("SELECT MIN(id) FROM demo_booking", Long.class);
        json.writeValueAsString(svc.demo(sup, demo));
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> castList(Object o) { return (List<Map<String, Object>>) o; }
}
