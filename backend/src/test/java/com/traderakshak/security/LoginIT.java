package com.traderakshak.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.entity.User;
import com.traderakshak.repository.UserRepository;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/** Phase 2: signing in and out with real tokens, login history and the audit log. Own database, dropped afterwards. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@TestPropertySource(properties = {"spring.datasource.password=123456", "sync.enabled=false", "server.ssl.enabled=false",
    "volbreakout.entry930.enabled=false", "spring.flyway.enabled=true"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class LoginIT {

    private static final String DB = "traderakshak_login_test";
    private static final String HOST = "jdbc:postgresql://localhost:5432/";

    private static void admin(String... sql) throws Exception {
        try (Connection c = DriverManager.getConnection(HOST + "postgres", "postgres", "123456"); Statement s = c.createStatement()) {
            for (String q : sql) s.execute(q);
        }
    }

    @DynamicPropertySource
    static void ownDatabase(DynamicPropertyRegistry r) throws Exception {
        admin("DROP DATABASE IF EXISTS " + DB + " WITH (FORCE)", "CREATE DATABASE " + DB);
        Path dir = Files.createTempDirectory("tr-login");
        r.add("spring.datasource.url", () -> HOST + DB);
        r.add("app.storage.data-dir", dir::toString);
        r.add("app.security.key-dir", () -> dir.resolve("keys").toString());
    }

    @AfterAll
    void dropIt() throws Exception { admin("DROP DATABASE IF EXISTS " + DB + " WITH (FORCE)"); }

    @Autowired MockMvc mvc;
    @Autowired UserRepository users;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired ObjectMapper json;
    @Autowired SessionService sessions;

    private record Answer(int status, JsonNode body) {
        JsonNode data() { return body.path("data"); }
        String message() { return body.path("message").asText(); }
        String code() { return body.path("error").asText(); }
    }

    @BeforeAll
    void people() {
        person("admin", "admin", 1L);
        person("retail", "paid_subscriber", 1L);
        person("institute", "institution_admin", 2L);
        person("facilitator", "trainer", 2L);
        person("student", "paid_subscriber", 2L);
        person("other", "paid_subscriber", 3L);
        jdbc.update("UPDATE acl_mode SET mode='ENFORCE'");
    }

    private User person(String name, String type, long institution) {
        return users.save(User.builder().trUserId("L-" + name).institutionId(institution).name(name).email(name + "@p.local")
            .password(encoder.encode("Correct#" + name)).role(type).userType(type).level("level_2").plan("Pro").segments("ALL")
            .status("active").createdAt("2026-12-14 10:00:00").updatedAt("2026-12-14 10:00:00").build());
    }

    private Answer call(String token, String method, String path, Object body) throws Exception {
        var req = request(HttpMethod.valueOf(method), path).contentType(MediaType.APPLICATION_JSON)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0) Chrome/140.0").content(json.writeValueAsString(body == null ? Map.of() : body));
        if (token != null) req.header("Authorization", "Bearer " + token);
        var res = mvc.perform(req).andReturn().getResponse();
        return new Answer(res.getStatus(), json.readTree(res.getContentAsString().isEmpty() ? "{}" : res.getContentAsString()));
    }

    private Answer login(String name, String password, String type) throws Exception {
        return call(null, "POST", "/api/auth/login", Map.of("email", name, "password", password, "loginType", type, "consent", true));
    }

    private String token(String name, String type) throws Exception {
        Answer a = login(name + "@p.local", "Correct#" + name, type);
        assertEquals(200, a.status, a.message());
        return a.data().path("token").asText();
    }

    @Test
    void emailOrUsernameWithTheRightCard() throws Exception {
        assertEquals("retail", users.findByEmail("retail@p.local").orElseThrow().getLoginName());
        for (String name : List.of("retail@p.local", "RETAIL@p.local", "retail", "Retail"))
            assertEquals(200, login(name, "Correct#retail", "RETAIL").status, name);
        for (String name : List.of("institute", "facilitator", "student"))
            assertEquals(200, login(name, "Correct#" + name, "INSTITUTE").status, name);
        assertEquals(200, login(users.findByEmail("admin@p.local").orElseThrow().getLoginName(), "Correct#admin", "ADMIN").status);

        // Wrong password, unknown name and wrong card cannot be told apart.
        Answer wrong = login("retail", "Nope#1234", "RETAIL");
        for (Answer a : List.of(login("nobody", "Nope#1234", "RETAIL"), login("nobody@p.local", "x", "ADMIN"),
            login("retail", "Correct#retail", "ADMIN"), login("admin@p.local", "Correct#admin", "RETAIL"),
            login("student", "Correct#student", "RETAIL"), login("retail", "Correct#retail", "DISTRIBUTOR"), login("retail", "Correct#retail", "x"))) {
            assertEquals(wrong.status, a.status);
            assertEquals(wrong.code(), a.code());
            assertEquals(wrong.message(), a.message());
        }
    }

    @Test
    void twoPeopleWithTheSameNameGetDifferentUsernames() {
        User a = users.save(User.builder().trUserId("L-s1").institutionId(1L).name("S").email("sita@one.local").password("x").role("user").userType("user").build());
        User b = users.save(User.builder().trUserId("L-s2").institutionId(1L).name("S").email("sita@two.local").password("x").role("user").userType("user").build());
        assertEquals("sita", a.getLoginName());
        assertEquals("sita2", b.getLoginName());
        assertThrows(DataAccessException.class, () -> jdbc.update("UPDATE users SET username='SITA' WHERE id=?", b.getId()));
        assertThrows(DataAccessException.class, () -> jdbc.update("UPDATE users SET username='a@b' WHERE id=?", b.getId()));
    }

    @Test
    void temporaryPasswordHasToBeChangedFirst() throws Exception {
        String boss = token("admin", "ADMIN");
        Answer made = call(boss, "POST", "/api/admin/management/users", Map.of("name", "New Person", "email", "new.person@p.local", "role", "paid_subscriber"));
        assertEquals(200, made.status, made.message());
        String temporary = made.message().replaceAll("(?s).*: ", "").trim();

        Answer in = login("new.person", temporary, "RETAIL");
        assertTrue(in.data().path("mustChangePassword").asBoolean());
        String first = in.data().path("token").asText();
        Answer blocked = call(first, "GET", "/api/profile", null);
        assertEquals(403, blocked.status);
        assertEquals("PWD-001", blocked.code());
        assertEquals(200, call(first, "GET", "/api/access/me", null).status);

        String path = "/api/auth/change-password";
        assertEquals(400, call(first, "POST", path, Map.of("currentPassword", "wrong", "newPassword", "Mine#12345")).status);
        assertEquals(400, call(first, "POST", path, Map.of("currentPassword", temporary, "newPassword", "short")).status);
        assertEquals(400, call(first, "POST", path, Map.of("currentPassword", temporary, "newPassword", temporary)).status);
        assertNotEquals(200, call(null, "POST", path, Map.of("currentPassword", temporary, "newPassword", "Mine#12345")).status);

        String elsewhere = login("new.person", temporary, "RETAIL").data().path("token").asText();
        Answer changed = call(first, "POST", path, Map.of("currentPassword", temporary, "newPassword", "Mine#12345"));
        assertEquals(200, changed.status, changed.message());
        assertFalse(changed.data().path("mustChangePassword").asBoolean());
        assertEquals(200, call(changed.data().path("token").asText(), "GET", "/api/profile", null).status);
        assertNotEquals(200, call(elsewhere, "GET", "/api/profile", null).status, "other sessions end");
        assertNotEquals(200, call(first, "GET", "/api/profile", null).status, "and the old token");
        assertFalse(login("new.person", "Mine#12345", "RETAIL").data().path("mustChangePassword").asBoolean());
    }

    @Test
    void resetAndSwitchOffEndOpenSessions() throws Exception {
        person("victim", "paid_subscriber", 1L);
        long id = users.findByEmail("victim@p.local").orElseThrow().getId();
        String boss = token("admin", "ADMIN");
        Answer in = login("victim", "Correct#victim", "RETAIL");
        String t = in.data().path("token").asText(), refresh = in.data().path("refreshToken").asText();
        assertEquals(200, call(t, "GET", "/api/profile", null).status);
        assertNotEquals(200, call(refresh, "GET", "/api/profile", null).status, "a refresh token opens nothing");

        Answer reset = call(boss, "POST", "/api/admin/management/users/" + id + "/reset-password", Map.of());
        assertEquals(200, reset.status, reset.message());
        assertNotEquals(200, call(t, "GET", "/api/profile", null).status);
        assertNotEquals(200, call(null, "POST", "/api/auth/refresh", Map.of("refreshToken", refresh)).status);

        String temporary = reset.message().replaceAll("(?s).*: ", "").trim();
        Answer again = login("victim", temporary, "RETAIL");
        assertTrue(again.data().path("mustChangePassword").asBoolean());
        assertEquals(200, call(boss, "PUT", "/api/admin/management/users/" + id + "/status", Map.of("status", "inactive")).status);
        assertNotEquals(200, call(null, "POST", "/api/auth/refresh", Map.of("refreshToken", again.data().path("refreshToken").asText())).status);
        // Switched on again, the old token stays dead.
        assertEquals(200, call(boss, "PUT", "/api/admin/management/users/" + id + "/status", Map.of("status", "active")).status);
        assertNotEquals(200, call(again.data().path("token").asText(), "GET", "/api/access/me", null).status);

        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE action='PASSWORD_RESET' AND target_id=? AND actor_name='admin'", Integer.class, id));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE action='USER_STATUS_INACTIVE' AND target_id=?", Integer.class, id));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE detail::text LIKE ?", Integer.class, "%" + temporary + "%"));
    }

    @Test
    void signingOutEndsThisSessionOnly() throws Exception {
        Answer in = login("other", "Correct#other", "INSTITUTE");
        String one = in.data().path("token").asText(), refresh = in.data().path("refreshToken").asText(), two = token("other", "INSTITUTE");
        assertEquals(200, call(one, "POST", "/api/auth/logout", null).status);
        assertNotEquals(200, call(one, "GET", "/api/profile", null).status);
        assertNotEquals(200, call(null, "POST", "/api/auth/refresh", Map.of("refreshToken", refresh)).status);
        assertEquals(200, call(two, "GET", "/api/profile", null).status);
        assertEquals(200, call(null, "POST", "/api/auth/logout", null).status, "without a token there is nothing to end");
    }

    @Test
    void loginActivityShowsEachLoginItsOwnPeople() throws Exception {
        login("student", "Wrong#1", "INSTITUTE");
        login("stranger@nowhere.local", "Wrong#1", "RETAIL");
        token("retail", "RETAIL");
        String boss = token("admin", "ADMIN"), inst = token("institute", "INSTITUTE"), stu = token("student", "INSTITUTE");
        call(stu, "GET", "/api/profile", null);
        sessions.saveLastActive();
        assertNotNull(jdbc.queryForObject("SELECT last_active_at FROM users WHERE email='student@p.local'", java.sql.Timestamp.class));

        Answer all = call(boss, "GET", "/api/login-activity", null);
        assertEquals(200, all.status);
        String text = all.data().toString();
        for (String s : List.of("stranger@nowhere.local", "No such account", "Wrong password", "\"REFUSED\"", "\"ACTIVE\"", "Chrome", "retail@p.local")) assertTrue(text.contains(s), s);

        JsonNode own = call(inst, "GET", "/api/login-activity", null).data();
        assertTrue(own.path("total").asLong() >= 3);
        for (JsonNode r : own.path("rows")) {
            assertTrue(List.of("institute@p.local", "facilitator@p.local", "student@p.local").contains(r.path("email").asText()), r.toString());
            assertTrue(r.path("institute").isMissingNode());
        }
        JsonNode refused = call(inst, "GET", "/api/login-activity?result=refused&search=stud", null).data();
        assertTrue(refused.path("total").asLong() >= 1);
        for (JsonNode r : refused.path("rows")) assertEquals("REFUSED", r.path("state").asText());
        assertEquals(0, call(boss, "GET", "/api/login-activity?to=2020-01-01", null).data().path("total").asLong());
        assertEquals(400, call(boss, "GET", "/api/login-activity?from=x'--", null).status);

        assertEquals(403, call(stu, "GET", "/api/login-activity", null).status);
        assertEquals(403, call(inst, "GET", "/api/audit-log", null).status);
    }

    @Test
    void auditLogCannotBeChanged() throws Exception {
        String boss = token("admin", "ADMIN");
        long id = users.findByEmail("facilitator@p.local").orElseThrow().getId();
        assertEquals(200, call(boss, "POST", "/api/admin/management/users", Map.of("id", id, "name", "facilitator", "email", "facilitator@p.local",
            "role", "trainer", "password", "VerySecret#1")).status);
        JsonNode page = call(boss, "GET", "/api/audit-log?action=USER_UPDATED", null).data();
        assertTrue(page.path("total").asLong() >= 1);
        assertEquals("facilitator", page.path("rows").get(0).path("target").asText());
        assertFalse(page.toString().contains("VerySecret"));
        for (String sql : List.of("UPDATE audit_log SET action='x'", "DELETE FROM audit_log", "TRUNCATE audit_log"))
            assertThrows(DataAccessException.class, () -> jdbc.execute(sql), sql);
    }

    @Test
    void firstSuperAdminHasToReplaceThePasswordFromTheFile() {
        assertTrue(users.findByEmail("superadmin@traderakshak.local").orElseThrow().isMustChangePassword());
    }
}
