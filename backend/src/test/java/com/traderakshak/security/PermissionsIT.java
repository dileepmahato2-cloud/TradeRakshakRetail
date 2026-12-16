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
import org.springframework.mock.web.MockHttpServletResponse;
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
import java.util.*;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * Phase 1: every role against every server address, on the real filter chain and controllers.
 * Builds its own database from all migrations and drops it afterwards.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@TestPropertySource(properties = {"spring.datasource.password=123456", "sync.enabled=false", "server.ssl.enabled=false",
    "volbreakout.entry930.enabled=false", "spring.flyway.enabled=true"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PermissionsIT {

    private static final String DB = "traderakshak_permissions_test";
    private static final String HOST = "jdbc:postgresql://localhost:5432/";

    private static void admin(String... sql) throws Exception {
        try (Connection c = DriverManager.getConnection(HOST + "postgres", "postgres", "123456"); Statement s = c.createStatement()) {
            for (String q : sql) s.execute(q);
        }
    }

    @DynamicPropertySource
    static void ownDatabase(DynamicPropertyRegistry r) throws Exception {
        admin("DROP DATABASE IF EXISTS " + DB + " WITH (FORCE)", "CREATE DATABASE " + DB);
        Path dir = Files.createTempDirectory("tr-permissions");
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
    @Autowired PermissionService permissions;

    User superAdmin, admin, retail, institute, facilitator, student, staff;

    @BeforeAll
    void people() {
        // The first password is in a file, so the first login has to change it; LoginIT checks that.
        jdbc.update("UPDATE users SET must_change_password=FALSE");
        superAdmin = users.findByEmail("superadmin@traderakshak.local").orElseThrow();
        admin = person("admin", "admin", 1L);
        retail = person("retail", "paid_subscriber", 1L);
        institute = person("institute", "institution_admin", 2L);
        facilitator = person("facilitator", "trainer", 2L);
        student = person("student", "paid_subscriber", 2L);
        staff = person("staff", "support_executive", 1L);
    }

    private User person(String name, String type, long institution) {
        return users.save(User.builder().trUserId("P-" + name).institutionId(institution).name(name).email(name + "@p.local")
            .password(encoder.encode("Correct#" + name)).role(type).userType(type).level("level_2").plan("Pro").segments("ALL")
            .status("active").createdAt("2026-12-13 10:00:00").updatedAt("2026-12-13 10:00:00").build());
    }

    private MockHttpServletResponse call(User who, String method, String path, String body) throws Exception {
        var req = request(HttpMethod.valueOf(method), path).contentType(MediaType.APPLICATION_JSON).content(body == null ? "{}" : body);
        if (who != null) req.with(user(who));
        return mvc.perform(req).andReturn().getResponse();
    }

    private JsonNode data(User who, String path) throws Exception {
        var res = call(who, "GET", path, null);
        assertEquals(200, res.getStatus(), who.getName() + " " + path);
        return json.readTree(res.getContentAsString()).path("data");
    }

    private void mode(String m) throws Exception {
        assertEquals(200, call(superAdmin, "PUT", "/api/access/mode", "{\"mode\":\"" + m + "\"}").getStatus());
    }

    private static List<String> strings(JsonNode list, String field) {
        return StreamSupport.stream(list.spliterator(), false).map(n -> field == null ? n.asText() : n.path(field).asText()).toList();
    }

    private List<String> menu(User u) throws Exception {
        List<String> out = new ArrayList<>();
        for (JsonNode s : data(u, "/api/access/me").path("menu")) out.addAll(strings(s.path("items"), "label"));
        return out;
    }

    @Test
    void theDatabaseWorksOutEachRole() {
        Map<User, String> want = new LinkedHashMap<>();
        want.put(superAdmin, "SUPER_ADMIN"); want.put(admin, "ADMIN"); want.put(retail, "RETAIL"); want.put(institute, "INSTITUTE");
        want.put(facilitator, "FACILITATOR"); want.put(student, "STUDENT"); want.put(staff, "STAFF");
        want.forEach((u, role) -> assertEquals(role, u.getRoleCode(), u.getName()));
        // Moving a login to an institute changes its role at once.
        User u = person("mover", "free_trial", 1L);
        assertEquals("RETAIL", u.getRoleCode());
        u.setInstitutionId(2L);
        assertEquals("STUDENT", users.save(u).getRoleCode());
        assertEquals("STUDENT", users.findById(u.getId()).orElseThrow().getRoleCode());
    }

    /** The check that matters: each role is refused every address it has no permission for. */
    @Test
    void everyRoleIsRefusedWhatItWasNotGiven() throws Exception {
        assertEquals("ENFORCE", data(superAdmin, "/api/access/catalogue").path("mode").asText(), "a new install starts protected");
        EndpointRules rules = new EndpointRules();
        StringBuilder open = new StringBuilder();
        int refused = 0;
        for (var e : EndpointRulesTest.endpoints()) {
            var rule = rules.find(e.method(), e.address()).orElseThrow();
            if (rule.open()) continue;
            String path = e.address().replaceAll("\\{[^}]+}", "1");
            for (User u : new User[]{retail, institute, facilitator, student, staff}) {
                if (permissions.allows(u, rule)) continue;
                refused++;
                int status = call(u, e.method(), path, null).getStatus();
                // An upload address only exists for a file form; anything else fails before a controller is chosen.
                if (status == 500 && e.method().equals("POST"))
                    status = mvc.perform(multipart(path).file("file", new byte[]{1}).with(user(u))).andReturn().getResponse().getStatus();
                if (status != 403) open.append(u.getName()).append(' ').append(e).append(" -> ").append(status).append('\n');
            }
        }
        assertEquals("", open.toString());
        assertTrue(refused > 1500, "only " + refused + " were tried");
    }

    @Test
    void everyRoleCanUseItsOwnScreens() throws Exception {
        Map<User, String[]> own = Map.of(
            retail, new String[]{"/api/trading/dashboard", "/api/trading/demo-account", "/api/trading/positions/open", "/api/trading/pnl/dashboard",
                "/api/trading/audit-trail", "/api/journal/v2", "/api/journal/v2/open", "/api/journal/v2/equity-curve", "/api/journal/v2/symbols",
                "/api/journal/v2/export", "/api/events", "/api/broker/my", "/api/broker/providers", "/api/broker/preferences",
                "/api/enterprise/reports/dashboard", "/api/profile", "/api/issues", "/api/feedback", "/api/sync/status", "/api/live-prices/status"},
            student, new String[]{"/api/trading/dashboard", "/api/journal/v2", "/api/trading/pnl/dashboard", "/api/events", "/api/profile"},
            institute, new String[]{"/api/institute/facilitators", "/api/institute/students", "/api/institute/mapping", "/api/institute/mapping/history", "/api/login-activity",
                "/api/enterprise/reports/dashboard", "/api/enterprise/reports/user-report", "/api/profile", "/api/issues"},
            facilitator, new String[]{"/api/facilitator/students", "/api/login-activity", "/api/profile", "/api/issues", "/api/feedback"},
            staff, new String[]{"/api/profile"},
            admin, new String[]{"/api/data/backend-tables", "/api/admin/config/settings", "/api/admin/management/users/dashboard", "/api/tracker/config",
                "/api/access/catalogue", "/api/access/users", "/api/access/refusals"});
        for (var e : own.entrySet()) for (String p : e.getValue()) assertEquals(200, call(e.getKey(), "GET", p, null).getStatus(), e.getKey().getName() + " " + p);
    }

    @Test
    void theSidebarFollowsTheRole() throws Exception {
        assertEquals(List.of("Home", "Qualified Stocks", "Trading", "Paper Portfolio", "FII / DII", "Trade Journal", "Profit & Loss", "Events Calendar", "Broker", "Broker Connections", "Reports", "Notifications", "My Requests", "Profile", "Two-factor", "Issues", "Feedback"), menu(retail));
        assertEquals(List.of("Home", "Trading", "Paper Portfolio", "Trade Journal", "Profit & Loss", "Events Calendar", "Notifications", "My Requests", "Profile", "Two-factor", "Issues", "Feedback", "My Learning"), menu(student));
        assertEquals(List.of("Home", "Reports", "Facilitators", "Students", "Mapping", "Login Activity", "Notifications", "My Requests", "Profile", "Two-factor", "Issues", "Feedback", "Brand", "Courses & Batches", "My Learning", "Fee Records"), menu(institute));
        assertEquals(List.of("Home", "My Students", "Login Activity", "Notifications", "My Requests", "Profile", "Two-factor", "Issues", "Feedback", "Courses & Batches", "My Learning"), menu(facilitator));
        assertEquals(List.of("FII / DII", "Notifications", "My Requests", "Profile", "Two-factor"), menu(staff));
        List<String> all = List.of("Home", "Market Intelligence", "Qualified Stocks", "Stock Upload", "Trading", "Paper Portfolio", "Trade Journal", "Profit & Loss", "Data Warehouse", "Events Calendar", "Broker", "Reports", "F&O Volume Sell", "Option Strike Price", "Auto Buy & Sell", "Strategy Builder", "Strategy Tester", "User Hierarchy", "Accounts", "Employee Templates", "Institute Ceiling", "Market Data Hub", "Unusual Alerts", "System Issue Desk", "Feedback Desk", "Data Lag", "White Label", "Distribution", "Users", "Institutes", "Permissions", "Login Activity", "Audit Log", "Indicator Engine", "Profile", "Issues", "Feedback");
        assertEquals(all, menu(superAdmin));
        assertEquals(all, menu(admin));
        assertEquals("/home", data(admin, "/api/access/me").path("home").asText());
        assertEquals("/home", data(retail, "/api/access/me").path("home").asText());
        assertEquals("/fii-dii", data(staff, "/api/access/me").path("home").asText());
        // Sync with Broker needs a broker connection, which a student does not have.
        JsonNode journal = StreamSupport.stream(data(student, "/api/access/me").path("menu").spliterator(), false)
            .flatMap(g -> StreamSupport.stream(g.path("items").spliterator(), false))
            .filter(i -> "Trade Journal".equals(i.path("label").asText())).findFirst().orElseThrow();
        assertEquals(List.of("All Trade Details", "Open Manual Positions", "Record Trade"), strings(journal.path("children"), "label"));
    }

    @Test
    void changingARoleTakesEffectAtOnceAndAnyScreenCanBeGiven() throws Exception {
        List<String> before = strings(data(facilitator, "/api/access/me").path("permissions"), null);
        assertEquals(403, call(facilitator, "GET", "/api/events", null).getStatus());
        List<String> more = new ArrayList<>(before);
        more.add("events.view");
        more.add("journal.export");                     // without journal.view: dropped
        String role = "/api/access/roles/FACILITATOR";
        assertEquals(200, call(superAdmin, "PUT", role, json.writeValueAsString(Map.of("allowed", more))).getStatus());
        assertEquals(200, call(facilitator, "GET", "/api/events", null).getStatus());
        assertTrue(menu(facilitator).contains("Events Calendar"));
        assertFalse(strings(data(facilitator, "/api/access/me").path("permissions"), null).contains("journal.export"));

        // Since 2026-12-16 an administrator screen can be given to any role; changing permissions cannot.
        assertEquals(400, call(superAdmin, "PUT", role, "{\"allowed\":[\"permissions.view\",\"permissions.edit\"]}").getStatus());
        assertEquals(400, call(superAdmin, "PUT", role, "{\"allowed\":[\"no.such\"]}").getStatus());
        assertEquals(400, call(superAdmin, "PUT", role, "{}").getStatus(), "a missing list is not an empty one");
        assertEquals(400, call(superAdmin, "PUT", "/api/access/roles/SUPER_ADMIN", "{\"allowed\":[]}").getStatus());
        // An Admin gives and removes access too, but never on the Super Admin or Admin roles, and never the mode.
        List<String> withWarehouse = new ArrayList<>(before);
        withWarehouse.add("data_warehouse.view");
        assertEquals(200, call(admin, "PUT", role, json.writeValueAsString(Map.of("allowed", withWarehouse))).getStatus());
        assertTrue(permissions.can(facilitator, "data_warehouse.view"));
        assertEquals(400, call(admin, "PUT", "/api/access/roles/ADMIN", "{\"allowed\":[\"permissions.view\"]}").getStatus());
        assertEquals(403, call(admin, "PUT", "/api/access/mode", "{\"mode\":\"LOG\"}").getStatus());
        assertEquals(200, call(superAdmin, "PUT", "/api/access/mode", "{\"mode\":\"ENFORCE\"}").getStatus());
        // A login that cannot change permissions cannot give anything.
        assertEquals(403, call(facilitator, "PUT", role, "{\"allowed\":[]}").getStatus());

        assertEquals(200, call(superAdmin, "PUT", role, json.writeValueAsString(Map.of("allowed", before))).getStatus());
        assertEquals(403, call(facilitator, "GET", "/api/events", null).getStatus());
        assertTrue(jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE action='ROLE_PERMISSIONS'", Integer.class) >= 2);
    }

    @Test
    void oneLoginCanBeGivenOrRefusedMoreThanItsRole() throws Exception {
        User a = person("special", "paid_subscriber", 1L), b = person("ordinary", "paid_subscriber", 1L);
        String path = "/api/access/users/" + a.getId();
        assertEquals(200, call(superAdmin, "PUT", path, "{\"overrides\":{\"my_logic.view\":true,\"events.view\":false}}").getStatus());
        assertEquals(200, call(a, "GET", "/api/scanner/strategies", null).getStatus());
        assertEquals(403, call(a, "GET", "/api/events", null).getStatus());
        assertEquals(403, call(b, "GET", "/api/scanner/strategies", null).getStatus());
        assertEquals(200, call(b, "GET", "/api/events", null).getStatus());
        assertEquals(400, call(superAdmin, "PUT", path, "{\"overrides\":{\"permissions.edit\":true}}").getStatus());
        assertEquals(200, call(superAdmin, "PUT", path, "{\"overrides\":{\"my_logic.view\":true,\"events.view\":false,\"fno_signals.view\":true}}").getStatus());
        assertTrue(permissions.can(a, "fno_signals.view"), "an administrator screen can be given to one login");
        assertTrue(data(a, "/api/access/me").path("permissions").toString().contains("fno_signals.view"));
        assertEquals(400, call(admin, "PUT", "/api/access/users/" + superAdmin.getId(), "{\"overrides\":{}}").getStatus());
        assertEquals(400, call(admin, "PUT", "/api/access/users/" + admin.getId(), "{\"overrides\":{}}").getStatus());
        assertEquals(200, call(admin, "PUT", path, "{\"overrides\":{\"my_logic.view\":true,\"events.view\":false}}").getStatus(), "an Admin may change other logins");
        assertEquals(400, call(superAdmin, "PUT", "/api/access/users/" + superAdmin.getId(), "{\"overrides\":{\"events.view\":false}}").getStatus());
        JsonNode d = data(superAdmin, path);
        assertTrue(d.path("overrides").path("my_logic.view").asBoolean());
        assertFalse(strings(d.path("fromRole"), null).contains("my_logic.view"));
        assertEquals(200, call(superAdmin, "PUT", path, "{\"overrides\":{}}").getStatus());
        assertEquals(200, call(a, "GET", "/api/events", null).getStatus());
        assertEquals(403, call(a, "GET", "/api/scanner/strategies", null).getStatus());
        jdbc.update("INSERT INTO acl_user_permissions(user_id,permission_code,allowed) VALUES (?,'events.view',false)", b.getId());
        jdbc.update("DELETE FROM users WHERE id=?", b.getId());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM acl_user_permissions WHERE user_id=?", Integer.class, b.getId()));
    }

    @Test
    void watchingWritesDownButDoesNotRefuse() throws Exception {
        assertEquals(403, call(retail, "GET", "/api/watchlists", null).getStatus());
        mode("LOG");
        try {
            assertEquals(200, call(retail, "GET", "/api/watchlists", null).getStatus());
            assertEquals(403, call(retail, "GET", "/api/data/backend-tables", null).getStatus(), "the Phase 0 rules hold in both modes");
            assertEquals(403, call(retail, "GET", "/api/access/users", null).getStatus());
            String list = call(superAdmin, "GET", "/api/access/refusals", null).getContentAsString();
            assertEquals("f|t", jdbc.queryForObject("SELECT string_agg(left(blocked::text,1),'|' ORDER BY blocked) FROM acl_refusals "
                + "WHERE role_code='RETAIL' AND endpoint='/api/watchlists' AND method='GET'", String.class));
            assertTrue(list.contains("retail@p.local") && list.contains("other_tools.view"));
        } finally {
            mode("ENFORCE");
        }
        assertEquals(403, call(retail, "GET", "/api/watchlists", null).getStatus());
    }

    @Test
    void realOrdersAreForAdministratorsOnly() throws Exception {
        String real = "{\"confirmed\":true,\"mode\":\"REAL\",\"side\":\"BUY\",\"symbol\":\"TCS\",\"quantity\":1}";
        assertEquals(403, call(retail, "POST", "/api/trading/order/submit", real).getStatus());
        assertEquals(403, call(retail, "POST", "/api/trading/order/submit", real.replace("REAL", " real ")).getStatus());
        // An administrator gets as far as the next check: no broker was named.
        assertEquals(400, call(admin, "POST", "/api/trading/order/submit", real).getStatus());
        JsonNode d = data(retail, "/api/trading/dashboard");
        assertFalse(d.path("realOrders").asBoolean(true) || d.path("automation").asBoolean(true));
        assertEquals(0, d.path("top10").size());
        assertTrue(data(admin, "/api/trading/dashboard").path("automation").asBoolean());
    }

    @Test
    void reportsShowOnlyWhatBelongsToTheLogin() throws Exception {
        JsonNode own = data(retail, "/api/enterprise/reports/dashboard"), inst = data(institute, "/api/enterprise/reports/dashboard");
        assertEquals("own", own.path("scope").asText());
        assertTrue(own.path("totalUsers").isMissingNode() && own.path("totalRevenue").isMissingNode());
        assertEquals("institute", inst.path("scope").asText());
        assertTrue(inst.path("totalRevenue").isMissingNode());
        assertEquals(jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE institution_id=2", Long.class), inst.path("totalUsers").asLong());
        assertEquals("platform", data(admin, "/api/enterprise/reports/dashboard").path("scope").asText());
        assertEquals(403, call(retail, "GET", "/api/enterprise/reports/user-report", null).getStatus());
    }

    @Test
    void theLastSuperAdminCannotBeRemovedEvenInTheDatabase() {
        for (String sql : new String[]{"UPDATE users SET status='inactive' WHERE id=?", "UPDATE users SET user_type='admin' WHERE id=?", "DELETE FROM users WHERE id=?"})
            assertThrows(DataAccessException.class, () -> jdbc.update(sql, superAdmin.getId()), sql);
        User second = person("second", "super_admin", 1L);
        assertEquals(1, jdbc.update("UPDATE users SET status='inactive' WHERE id=?", second.getId()));
        assertThrows(DataAccessException.class, () -> jdbc.update("UPDATE users SET status='inactive' WHERE id=?", superAdmin.getId()));
    }

    @Test
    void aDistributorSignsInAndSeesOnlyTheirOwnIncome() throws Exception {
        User d = person("distributor", "distributor", 1L);
        var res = call(null, "POST", "/api/auth/login", "{\"email\":\"distributor@p.local\",\"password\":\"Correct#distributor\",\"consent\":true}");
        assertFalse(res.getContentAsString().contains("AUTH-010"), res.getContentAsString());
        assertEquals(200, call(d, "GET", "/api/distribution/me", null).getStatus());
        assertEquals(403, call(d, "GET", "/api/distribution/admin/overview", null).getStatus());
    }

    @Test
    void thePermissionTablesAreNotInTheTableBrowser() throws Exception {
        assertFalse(call(superAdmin, "GET", "/api/data/backend-tables", null).getContentAsString().contains("acl_"));
        assertNotEquals(200, call(admin, "POST", "/api/data/backend-tables/acl_mode/clean", null).getStatus());
    }
}
