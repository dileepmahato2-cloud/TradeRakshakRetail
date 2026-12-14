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
import org.springframework.mock.web.MockMultipartFile;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/** Phase 4: an institute, its facilitators, students and mapping, with real tokens. Own database, dropped afterwards. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@TestPropertySource(properties = {"spring.datasource.password=123456", "sync.enabled=false", "server.ssl.enabled=false",
    "volbreakout.entry930.enabled=false", "spring.flyway.enabled=true"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class InstituteIT {

    private static final String DB = "traderakshak_institute_test";
    private static final String HOST = "jdbc:postgresql://localhost:5432/";

    private static void admin(String... sql) throws Exception {
        try (Connection c = DriverManager.getConnection(HOST + "postgres", "postgres", "123456"); Statement s = c.createStatement()) {
            for (String q : sql) s.execute(q);
        }
    }

    @DynamicPropertySource
    static void ownDatabase(DynamicPropertyRegistry r) throws Exception {
        admin("DROP DATABASE IF EXISTS " + DB + " WITH (FORCE)", "CREATE DATABASE " + DB);
        Path dir = Files.createTempDirectory("tr-institute");
        java.nio.file.Files.writeString(dir.resolve("chunk-RULES.js"), "selectors:[[\"app-stock-tracker\"]]");
        java.nio.file.Files.writeString(dir.resolve("chunk-OPEN.js"), "selectors:[[\"app-journal\"]],text:\"app-stock-tracker\"");
        java.nio.file.Files.writeString(dir.resolve("main-X.js"), "selectors:[[\"app-stock-tracker\"]]");
        r.add("app.screen-files", () -> dir.toUri() + "*.js");
        r.add("spring.datasource.url", () -> HOST + DB);
        r.add("app.storage.data-dir", dir::toString);
        r.add("app.security.key-dir", () -> dir.resolve("keys").toString());
    }

    @AfterAll
    void dropIt() throws Exception { admin("DROP DATABASE IF EXISTS " + DB + " WITH (FORCE)"); }

    @Autowired MockMvc mvc;
    @Autowired UserRepository users;
    @Autowired JdbcTemplate jdbc;
    @Autowired AdminScreenFiles screenFiles;
    @Autowired PermissionService permissions;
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
        jdbc.update("INSERT INTO institutions(id,name,status) VALUES (3,'Third Academy','active')");
        jdbc.queryForObject("SELECT setval(pg_get_serial_sequence('institutions','id'),3)", Long.class);
        person("institute", "institution_admin", 2L);
        person("facilitator", "trainer", 2L);
        person("student", "paid_subscriber", 2L);
        person("other", "institution_admin", 3L);
        person("othertrainer", "trainer", 3L);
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

    private long id(String email) { return users.findByEmail(email).orElseThrow().getId(); }

    private Answer create(String token, String kind, String name) throws Exception {
        return call(token, "POST", "/api/institute/" + kind, Map.of("name", name, "email", name + "@p.local"));
    }

    @Test
    void addEditSwitchOffAndReset() throws Exception {
        String inst = token("institute", "INSTITUTE"), two = token("other", "INSTITUTE");
        Answer made = create(inst, "students", "ravi");
        assertEquals(200, made.status, made.message());
        long id = made.data().path("id").asLong();
        String password = made.data().path("password").asText();
        assertEquals("ravi", made.data().path("username").asText());
        Answer in = login("ravi", password, "INSTITUTE");
        assertTrue(in.data().path("mustChangePassword").asBoolean());
        assertEquals("STUDENT", users.findById(id).orElseThrow().getRoleCode());
        assertEquals(2L, users.findById(id).orElseThrow().getInstitutionId());

        assertEquals(400, create(inst, "students", "ravi").status, "same email");
        for (Map<String, String> bad : List.of(Map.of("name", "", "email", "x@y.zz"), Map.of("name", "X", "email", "nope"), Map.of("name", "X", "email", "x@y.zz", "username", "a b"),
            Map.of("name", "X", "email", "x@y.zz", "username", "RAVI"), Map.of("name", "X", "email", "x@y.zz", "mobile", "abc")))
            assertEquals(400, call(inst, "POST", "/api/institute/students", bad).status, bad.toString());

        // Another institute gets the answer it would get for a number that does not exist; so does the wrong kind.
        Answer none = call(two, "PUT", "/api/institute/students/999999", Map.of("name", "X", "email", "x@y.zz"));
        for (Answer a : List.of(call(two, "PUT", "/api/institute/students/" + id, Map.of("name", "X", "email", "x@y.zz")), call(two, "PUT", "/api/institute/students/" + id + "/status", Map.of("active", false)),
            call(two, "POST", "/api/institute/students/" + id + "/reset-password", null), call(inst, "POST", "/api/institute/facilitators/" + id + "/reset-password", null),
            call(inst, "POST", "/api/institute/students/" + id("institute@p.local") + "/reset-password", null), call(inst, "POST", "/api/institute/students/" + id("retail@p.local") + "/reset-password", null))) {
            assertEquals(none.status, a.status);
            assertEquals(none.message(), a.message());
        }
        assertFalse(call(two, "GET", "/api/institute/students", null).data().toString().contains("ravi"));

        assertEquals(200, call(inst, "PUT", "/api/institute/students/" + id, Map.of("name", "Ravi K", "email", "ravi@p.local", "username", "ravi.k")).status);
        assertEquals(200, login("ravi.k", password, "INSTITUTE").status);
        assertEquals(200, call(inst, "PUT", "/api/institute/students/" + id + "/status", Map.of("active", false)).status);
        assertNotEquals(200, call(in.data().path("token").asText(), "GET", "/api/access/me", null).status);
        assertEquals(400, login("ravi.k", password, "INSTITUTE").status);
        assertEquals(200, call(inst, "PUT", "/api/institute/students/" + id + "/status", Map.of("active", true)).status);
        Answer reset = call(inst, "POST", "/api/institute/students/" + id + "/reset-password", null);
        assertEquals(400, login("ravi.k", password, "INSTITUTE").status);
        assertEquals(200, login("ravi.k", reset.data().path("password").asText(), "INSTITUTE").status);
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE detail::text LIKE ?", Integer.class, "%" + password + "%"));
    }

    @Test
    void limitsHold() throws Exception {
        String boss = token("admin", "ADMIN");
        Answer inst = call(boss, "POST", "/api/institutes", Map.of("name", "Small Academy", "maxFacilitators", 1, "maxStudents", 2));
        assertEquals(200, inst.status, inst.message());
        long institute = inst.data().asLong();
        assertEquals(400, call(boss, "POST", "/api/institutes", Map.of("name", "small academy")).status);
        Answer m = call(boss, "POST", "/api/institutes/" + institute + "/managers", Map.of("name", "Head", "email", "head@p.local"));
        assertEquals(200, m.status, m.message());
        jdbc.update("UPDATE users SET must_change_password=FALSE WHERE email='head@p.local'");
        String password = m.data().path("password").asText(), head = login("head", password, "INSTITUTE").data().path("token").asText();

        assertEquals(200, create(head, "facilitators", "small.f1").status);
        assertEquals(400, create(head, "facilitators", "small.f2").status);
        long first = create(head, "students", "small.s1").data().path("id").asLong();
        assertEquals(200, create(head, "students", "small.s2").status);
        assertEquals("INS-004", create(head, "students", "small.s3").code());
        assertEquals(200, call(head, "PUT", "/api/institute/students/" + first + "/status", Map.of("active", false)).status);
        assertEquals(200, create(head, "students", "small.s3").status);
        assertEquals(400, call(head, "PUT", "/api/institute/students/" + first + "/status", Map.of("active", true)).status, "no seat to come back to");

        Map<String, Object> off = Map.of("name", "Small Academy", "maxFacilitators", 5, "maxStudents", 50, "canCreateUsers", false);
        assertEquals(200, call(boss, "PUT", "/api/institutes/" + institute, off).status);
        assertEquals("INS-003", create(head, "students", "small.s4").code());
        assertEquals(403, call(head, "PUT", "/api/institutes/" + institute, off).status);

        // Switched off: open sessions end, nobody of it gets in, and everything is back when it is switched on.
        assertEquals(200, call(boss, "PUT", "/api/institutes/" + institute, Map.of("name", "Small Academy", "active", false)).status);
        assertNotEquals(200, call(head, "GET", "/api/institute/students", null).status);
        assertEquals("AUTH-005", login("head", password, "INSTITUTE").code());
        assertEquals(200, call(boss, "PUT", "/api/institutes/" + institute, Map.of("name", "Small Academy")).status);
        assertEquals(200, login("head", password, "INSTITUTE").status);
        assertEquals(400, call(boss, "PUT", "/api/institutes/1", Map.of("name", "TradeRakshak", "active", false)).status);
    }

    private Answer upload(String token, String kind, String name, String text) throws Exception {
        var res = mvc.perform(multipart("/api/institute/" + kind + "/bulk").file(new MockMultipartFile("file", name, "text/csv", text.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
            .header("Authorization", "Bearer " + token)).andReturn().getResponse();
        return new Answer(res.getStatus(), json.readTree(res.getContentAsString()));
    }

    @Test
    void aFileIsSavedRowByRow() throws Exception {
        String inst = token("institute", "INSTITUTE");
        Answer a = upload(inst, "students", "s.csv", "\uFEFFName,Email,Mobile,Username,Facilitator_email\r\nMeena,meena@p.local,9800000001,,facilitator@p.local\r\n"
            + "\"Rao, K\",rao@p.local,,k.rao,\r\nNo Email,,,,\r\nTwin,meena@p.local,,,\r\nWrong,wrong@p.local,,,othertrainer@p.local\r\n\r\n");
        assertEquals(200, a.status, a.message());
        assertEquals(2, a.data().path("created").asInt());
        assertEquals(3, a.data().path("refused").asInt());
        JsonNode meena = a.data().path("rows").get(0);
        assertEquals(200, login(meena.path("username").asText(), meena.path("password").asText(), "INSTITUTE").status);
        assertEquals(4, a.data().path("rows").get(2).path("row").asInt());
        assertTrue(a.data().path("rows").get(4).path("error").asText().contains("othertrainer@p.local"));
        assertTrue(users.findByEmail("wrong@p.local").isEmpty(), "a refused row leaves nothing behind");
        assertEquals(id("facilitator@p.local"), jdbc.queryForObject("SELECT facilitator_id FROM student_facilitator_mapping WHERE student_id=?", Long.class, id("meena@p.local")));
        assertEquals(400, upload(inst, "students", "s.exe", "x").status);
        assertEquals(400, upload(inst, "students", "s.xlsx", "not excel").status);
        assertEquals(400, upload(inst, "students", "s.csv", "a,b\n1,2").status);
    }

    @Test
    void mappingStaysInsideTheInstitute() throws Exception {
        String inst = token("institute", "INSTITUTE"), fac = token("facilitator", "INSTITUTE"), two = token("other", "INSTITUTE");
        List<Long> ids = new ArrayList<>();
        for (String n : List.of("map1", "map2", "map3")) ids.add(create(inst, "students", n).data().path("id").asLong());
        long f = id("facilitator@p.local"), g = create(inst, "facilitators", "second.f").data().path("id").asLong();
        assertFalse(call(fac, "GET", "/api/facilitator/students?search=map", null).data().toString().contains("map1"));

        assertEquals(3, call(inst, "PUT", "/api/institute/mapping", Map.of("studentIds", ids, "facilitatorId", f)).data().asInt());
        assertEquals(0, call(inst, "PUT", "/api/institute/mapping", Map.of("studentIds", ids, "facilitatorId", f)).data().asInt(), "nothing changes twice");
        assertEquals(3, call(fac, "GET", "/api/facilitator/students?search=map", null).data().path("total").asInt());
        assertEquals(1, call(inst, "PUT", "/api/institute/mapping", Map.of("studentIds", List.of(ids.get(0)), "facilitatorId", g)).data().asInt());
        assertEquals(1, call(inst, "PUT", "/api/institute/mapping", Map.of("studentIds", List.of(ids.get(1)))).data().asInt());
        assertEquals(1, call(fac, "GET", "/api/facilitator/students?search=map", null).data().path("total").asInt());
        assertTrue(call(inst, "GET", "/api/institute/mapping?facilitator=none&search=map", null).data().toString().contains("map2"));

        JsonNode h = call(inst, "GET", "/api/institute/mapping/history?search=map1", null).data();
        assertEquals(2, h.path("total").asInt());
        assertEquals("second.f", h.path("rows").get(0).path("to_name").asText());
        assertEquals("facilitator", h.path("rows").get(0).path("from_name").asText());

        long foreign = id("othertrainer@p.local");
        assertEquals(400, call(inst, "PUT", "/api/institute/mapping", Map.of("studentIds", List.of(ids.get(2)), "facilitatorId", foreign)).status);
        assertEquals(400, call(two, "PUT", "/api/institute/mapping", Map.of("studentIds", List.of(ids.get(2)), "facilitatorId", foreign)).status);
        // Nor when other code writes the table directly.
        assertThrows(org.springframework.dao.DataAccessException.class, () -> jdbc.update("UPDATE student_facilitator_mapping SET facilitator_id=? WHERE student_id=?", foreign, ids.get(2)));
        assertEquals(403, call(fac, "PUT", "/api/institute/mapping", Map.of("studentIds", ids, "facilitatorId", f)).status);

        // The facilitator sees the sign-ins of assigned students only.
        login("map3", "x", "INSTITUTE");
        login("map1", "x", "INSTITUTE");
        String seen = call(fac, "GET", "/api/login-activity", null).data().toString();
        assertTrue(seen.contains("map3@p.local"));
        assertFalse(seen.contains("map1@p.local"));

        // Moving to another institute ends the mapping.
        jdbc.update("UPDATE users SET institution_id=3 WHERE id=?", ids.get(2));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM student_facilitator_mapping WHERE student_id=?", Integer.class, ids.get(2)));
    }

    @Test
    void ruleFilesAreForAdministrators() throws Exception {
        assertEquals(java.util.Set.of("chunk-rules.js"), screenFiles.files());
        assertEquals(404, mvc.perform(request(HttpMethod.GET, "/chunk-rules.js")).andReturn().getResponse().getStatus());
        assertEquals(404, mvc.perform(request(HttpMethod.GET, "/chunk-RULES.js.br")).andReturn().getResponse().getStatus());
        for (String[] who : new String[][]{{"retail", "RETAIL"}, {"institute", "INSTITUTE"}}) {
            var me = mvc.perform(request(HttpMethod.GET, "/api/access/me").header("Authorization", "Bearer " + token(who[0], who[1]))).andReturn().getResponse();
            assertNull(me.getCookie("tr_screens"), who[0]);
        }
        String admin = token("admin", "ADMIN");
        var pass = mvc.perform(request(HttpMethod.GET, "/api/access/me").header("Authorization", "Bearer " + admin)).andReturn().getResponse().getCookie("tr_screens");
        assertNotNull(pass);
        assertTrue(pass.isHttpOnly());
        // The file exists only in this test, so behind the guard the answer is still "not found", but no longer the guard's.
        var got = mvc.perform(request(HttpMethod.GET, "/chunk-rules.js").cookie(pass)).andReturn().getResponse();
        assertTrue(String.valueOf(got.getHeader("Cache-Control")).startsWith("private"), got.getHeader("Cache-Control"));
        // A login token is no pass, and the pass is no login.
        assertEquals(404, mvc.perform(request(HttpMethod.GET, "/chunk-rules.js").cookie(new jakarta.servlet.http.Cookie("tr_screens", admin))).andReturn().getResponse().getStatus());
        assertNotEquals(200, call(pass.getValue(), "GET", "/api/access/me", null).status);
    }

    @Test
    void othersStayOutAlsoWhileOnlyWatching() throws Exception {
        String boss = token("admin", "ADMIN"), student = token("student", "INSTITUTE"), fac = token("facilitator", "INSTITUTE");
        User admin = users.findByEmail("superadmin@traderakshak.local").orElseThrow();
        permissions.setMode(admin, "LOG");
        try {
            long victim = id("facilitator@p.local");
            assertEquals(403, call(student, "POST", "/api/institute/facilitators/" + victim + "/reset-password", null).status);
            assertEquals(403, create(student, "students", "sneaked").status);
            assertEquals(403, call(fac, "GET", "/api/institute/students", null).status);
            assertEquals(403, call(student, "GET", "/api/qualified-stocks", null).status);
            assertEquals(403, call(student, "GET", "/api/institutes", null).status);
            assertEquals(200, call(boss, "GET", "/api/institutes", null).status);
        } finally { permissions.setMode(admin, "ENFORCE"); }
    }

    @Test
    void othersStayOut() throws Exception {
        for (String t : List.of(token("retail", "RETAIL"), token("student", "INSTITUTE"), token("facilitator", "INSTITUTE")))
            for (String p : List.of("/api/institute/students", "/api/institute/facilitators", "/api/institute/mapping", "/api/institutes"))
                assertEquals(403, call(t, "GET", p, null).status, p);
        assertEquals(403, call(token("institute", "INSTITUTE"), "GET", "/api/institutes", null).status);
        assertEquals(400, call(token("admin", "ADMIN"), "GET", "/api/institute/students", null).status, "TradeRakshak itself has no students");
    }
}
