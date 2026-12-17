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
        r.add("app.storage.backup-dir", () -> dir.resolve("backups").toString());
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
    @Autowired com.traderakshak.service.KillSwitchService killSwitch;
    @Autowired com.traderakshak.service.support.NotificationCenterService notices;
    @Autowired com.traderakshak.service.support.NotificationDeliveryService delivery;
    @Autowired com.traderakshak.service.MarketBackupService backups;
    @Autowired com.traderakshak.service.AppConfigService config;
    @Autowired com.traderakshak.service.OptionDailyTradeService optionDaily;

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
        List<String> all = List.of("Home", "Market Intelligence", "Qualified Stocks", "Stock Upload", "Trading", "Paper Portfolio", "Trade Journal", "Profit & Loss", "Data Warehouse", "Events Calendar", "Broker", "Reports", "F&O Volume", "Option Strike Price", "Auto Buy & Sell", "Strategy Builder", "Strategy Tester", "User Hierarchy", "Accounts", "Employee Templates", "Institute Ceiling", "Market Data Hub", "Unusual Alerts", "System Issue Desk", "Feedback Desk", "Data Lag", "Kill Switch", "White Label", "Distribution", "Users", "Institutes", "Permissions", "Login Activity", "Audit Log", "Indicator Engine", "Profile", "Issues", "Feedback");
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
    @Test
    void theKillSwitchStopsRealOrdersAndOnlyTheSuperAdminStopsOthers() throws Exception {
        String ks = "/api/trading/kill-switch";
        // Anyone may stop their own real orders; a target they send for someone else is ignored.
        assertEquals(200, call(retail, "POST", ks, "{\"scope\":\"USER\",\"target\":\"" + student.getId() + "\",\"reason\":\"mine\"}").getStatus());
        assertTrue(killSwitch.blockedFor(retail.getId(), "DHAN", 1L).isPresent());
        assertTrue(killSwitch.blockedFor(student.getId(), "DHAN", 1L).isEmpty());
        assertFalse(data(retail, ks).path("mine").isNull());

        // Stopping others needs kill_switch.edit: an Admin may look, not switch; a trader may do neither.
        assertEquals(403, call(admin, "POST", ks, "{\"scope\":\"ALL\",\"reason\":\"x\"}").getStatus());
        assertEquals(403, call(retail, "POST", ks, "{\"scope\":\"ALL\",\"reason\":\"x\"}").getStatus());
        assertTrue(data(admin, ks).path("canView").asBoolean());
        assertFalse(data(admin, ks).path("canEdit").asBoolean());
        assertFalse(data(retail, ks).path("canView").asBoolean());
        assertTrue(data(retail, ks).path("live").isMissingNode());

        // The Super Admin stops one broker; other brokers carry on. A second identical switch and a blank reason are refused.
        assertEquals(400, call(superAdmin, "POST", ks, "{\"scope\":\"ALL\",\"reason\":\" \"}").getStatus());
        assertEquals(200, call(superAdmin, "POST", ks, "{\"scope\":\"BROKER\",\"target\":\"DHAN\",\"reason\":\"outage\"}").getStatus());
        assertEquals(400, call(superAdmin, "POST", ks, "{\"scope\":\"BROKER\",\"target\":\"DHAN\",\"reason\":\"again\"}").getStatus());
        assertTrue(killSwitch.blockedFor(student.getId(), "dhan", 5L).isPresent());
        assertTrue(killSwitch.blockedFor(student.getId(), "FYERS", 5L).isEmpty());

        // Only the Super Admin switches it off; the trader switches their own back on. Both rows stay as history.
        long broker = jdbc.queryForObject("SELECT id FROM trading_kill_switch WHERE scope='BROKER' AND cleared_at IS NULL", Long.class);
        long mine = jdbc.queryForObject("SELECT id FROM trading_kill_switch WHERE scope='USER' AND cleared_at IS NULL", Long.class);
        assertEquals(403, call(retail, "POST", ks + "/" + broker + "/off", null).getStatus());
        assertEquals(403, call(student, "POST", ks + "/" + mine + "/off", null).getStatus());
        assertEquals(200, call(superAdmin, "POST", ks + "/" + broker + "/off", "{\"note\":\"back\"}").getStatus());
        assertEquals(200, call(retail, "POST", ks + "/" + mine + "/off", null).getStatus());
        assertTrue(killSwitch.blockedFor(retail.getId(), "DHAN", 1L).isEmpty());
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM trading_kill_switch WHERE cleared_at IS NOT NULL", Integer.class));
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE action='KILL_SWITCH_OFF'", Integer.class));
    }
    @Test
    void noticesAreDedupedQueuedByPreferenceAndLoggedForAdminsOnly() throws Exception {
        String nc = "/api/notification-center";
        jdbc.update("DELETE FROM notification_delivery_log WHERE user_id = ?", student.getId().intValue());
        // The same event twice within the window is one notice, and one queued email (Learning is email-off by default).
        notices.notify(student.getId(), "SUPPORT_TEST", "Hello", "Body", "/notification-center");
        notices.notify(student.getId(), "SUPPORT_TEST", "Hello", "Body", "/notification-center");
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM notification_delivery_log WHERE user_id = ? AND channel = 'IN_APP'", Integer.class, student.getId().intValue()));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM notification_delivery_log WHERE user_id = ? AND channel = 'EMAIL' AND status = 'QUEUED'", Integer.class, student.getId().intValue()));
        notices.notify(student.getId(), "LEARNING_TEST", "Class", "Body", "/learning");
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM notification_delivery_log WHERE user_id = ? AND channel = 'EMAIL'", Integer.class, student.getId().intValue()));

        // Preferences: Security stays on whatever is sent; Support email switched off stops the next email.
        String body = "{\"categories\":[{\"code\":\"SECURITY\",\"email\":false},{\"code\":\"SUPPORT\",\"email\":false,\"sms\":true}],"
            + "\"quietEnabled\":true,\"quietFrom\":\"22:00\",\"quietTo\":\"07:00\"}";
        assertEquals(200, call(student, "PUT", nc + "/prefs", body).getStatus());
        JsonNode prefs = data(student, nc + "/prefs");
        for (JsonNode c : prefs.path("categories")) {
            if (c.path("code").asText().equals("SECURITY")) assertTrue(c.path("email").asBoolean());
            if (c.path("code").asText().equals("SUPPORT")) { assertFalse(c.path("email").asBoolean()); assertFalse(c.path("sms").asBoolean()); }
        }
        assertTrue(prefs.path("quietEnabled").asBoolean());
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM notification_pref WHERE user_id = ? AND category = 'SECURITY'", Integer.class, student.getId()));
        notices.notify(student.getId(), "SUPPORT_TEST", "Another", "Body", null);
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM notification_delivery_log WHERE user_id = ? AND channel = 'EMAIL'", Integer.class, student.getId().intValue()));
        notices.notify(student.getId(), "SECURITY_TEST", "Signed in", "Body", null);
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM notification_delivery_log WHERE user_id = ? AND channel = 'EMAIL'", Integer.class, student.getId().intValue()));

        // The inbox filters by category.
        assertEquals(1, data(student, nc + "?category=SECURITY").path("total").asInt());

        // The delivery log is for permitted admins: the Admin role holds it, a student does not.
        assertEquals(403, call(student, "GET", nc + "/delivery", null).getStatus());
        assertFalse(data(student, nc + "/prefs").path("canSeeDelivery").asBoolean());
        assertTrue(data(admin, nc + "/delivery").path("total").asInt() >= 2);

        // With no SMTP server the queue ends as NOT_CONFIGURED, not retried for ever.
        jdbc.update("UPDATE notification_delivery_log SET next_attempt_at = now() WHERE user_id = ? AND status = 'QUEUED'", student.getId().intValue());
        if (delivery.mailSettings() == null) {
            delivery.runQueue();
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM notification_delivery_log WHERE user_id = ? AND status IN ('QUEUED','SENDING')", Integer.class, student.getId().intValue()));
            assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM notification_delivery_log WHERE user_id = ? AND status = 'NOT_CONFIGURED'", Integer.class, student.getId().intValue()));
        }
    }
    @Test
    void backupThenArchiveAndClearThenRestoreNeedsASecondPersonAndLosesNothing() throws Exception {
        String hub = "/api/data-hub";
        jdbc.update("DELETE FROM sector_snapshot");
        for (String sector : List.of("BANK", "IT", "PHARMA"))
            jdbc.update("INSERT INTO sector_snapshot (trade_date, sector, stocks, sector_trend, computed_at) VALUES (DATE '2026-11-02', ?, 10, 'UP \"strong\", steady', now())", sector);
        jdbc.update("INSERT INTO sector_snapshot (trade_date, sector, stocks, computed_at) VALUES (DATE '2026-12-01', 'AUTO', 5, now())");
        // A data admin by grant: the Admin role holds view and create only.
        permissions.saveUser(superAdmin, admin, Map.of("data_hub.delete", true, "data_hub.approve", true));
        String range = "\"table\":\"sector_snapshot\",\"from\":\"2026-11-01\",\"to\":\"2026-11-30\"";

        // A table that is not on the list, and a filter that only candles have, are refused.
        assertEquals(400, call(superAdmin, "POST", hub + "/backups/preview", "{\"table\":\"users\",\"from\":\"2026-01-01\",\"to\":\"2026-01-02\"}").getStatus());
        assertEquals(400, call(superAdmin, "POST", hub + "/backups/preview", "{" + range + ",\"symbol\":\"TCS\"}").getStatus());
        assertTrue(data(superAdmin, hub + "/backups").path("targets").size() >= 6);
        assertEquals(3, json.readTree(call(superAdmin, "POST", hub + "/backups/preview", "{" + range + "}").getContentAsString()).path("data").path("rows").asInt());

        // Archive and clear: the requester cannot approve; a second person can, and the backup is verified before the delete.
        long req = json.readTree(call(superAdmin, "POST", hub + "/archive-clear", "{" + range + ",\"reason\":\"old\"}").getContentAsString()).path("data").path("id").asLong();
        assertEquals(400, call(superAdmin, "POST", hub + "/requests/" + req + "/decide", "{\"approve\":true}").getStatus());
        assertEquals(200, call(admin, "POST", hub + "/requests/" + req + "/decide", "{\"approve\":true}").getStatus());
        assertTrue(backups.drain(60));
        assertEquals("DONE", jdbc.queryForObject("SELECT status FROM data_hub_request WHERE id = ?", String.class, req));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM sector_snapshot", Integer.class));
        Map<String, Object> set = jdbc.queryForMap("SELECT id, status, rows, cleared_at FROM backup_set WHERE request_id = ?", req);
        assertEquals("VERIFIED", set.get("status"));
        assertEquals(3L, ((Number) set.get("rows")).longValue());
        assertNotNull(set.get("cleared_at"));
        long backupId = ((Number) set.get("id")).longValue();

        // Restore: dry run counts, then merge after a second approval; every value comes back as it was.
        JsonNode dry = json.readTree(call(admin, "POST", hub + "/backups/" + backupId + "/restore-preview", "{\"mode\":\"merge\"}").getContentAsString()).path("data");
        assertEquals(3, dry.path("rows_in_backup").asInt());
        assertEquals(0, dry.path("rows_in_database_now").asInt());
        long restore = json.readTree(call(admin, "POST", hub + "/backups/" + backupId + "/restore", "{\"mode\":\"merge\",\"reason\":\"needed\"}").getContentAsString()).path("data").path("id").asLong();
        assertEquals(200, call(superAdmin, "POST", hub + "/requests/" + restore + "/decide", "{\"approve\":true}").getStatus());
        assertTrue(backups.drain(60));
        assertEquals("DONE", jdbc.queryForObject("SELECT status FROM data_hub_request WHERE id = ?", String.class, restore));
        assertEquals(4, jdbc.queryForObject("SELECT count(*) FROM sector_snapshot", Integer.class));
        assertEquals("UP \"strong\", steady", jdbc.queryForObject("SELECT sector_trend FROM sector_snapshot WHERE sector = 'IT'", String.class));
        assertNull(jdbc.queryForObject("SELECT sector_trend FROM sector_snapshot WHERE sector = 'AUTO'", String.class));

        // A manual backup of the whole range verifies, and the download is the plain CSV.
        long manual = json.readTree(call(superAdmin, "POST", hub + "/backups", "{\"table\":\"sector_snapshot\",\"from\":\"2026-01-01\",\"to\":\"2026-12-31\"}").getContentAsString()).path("data").path("id").asLong();
        assertTrue(backups.drain(60));
        assertEquals("VERIFIED", jdbc.queryForObject("SELECT status FROM backup_set WHERE id = ?", String.class, manual));
        var dl = call(superAdmin, "GET", hub + "/backups/" + manual + "/download", null);
        assertEquals(200, dl.getStatus());
        String csv = new String(new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(dl.getContentAsByteArray())).readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(csv.startsWith("trade_date,sector,"), csv);
        assertEquals(5, csv.split("\n").length);
    }
    @Test
    void aReferralCodeAtSignUpBooksTheDistributorsIncomeFromPayments() throws Exception {
        jdbc.update("INSERT INTO distributor_node (user_id, level, referral_code) VALUES (?, 1, 'TRREF99')", staff.getId());
        jdbc.update("INSERT INTO income_rule (product_code, event, level, basis, value, valid_from) VALUES ('PRO', 'SALE', 1, 'PERCENT', 10, DATE '2026-01-01')");
        jdbc.update("INSERT INTO income_rule (product_code, event, level, basis, value, valid_from) VALUES ('PRO', 'RENEWAL', 1, 'PERCENT', 5, DATE '2026-01-01')");
        config.setValue("auth.self_registration", "true", "USER_ACCESS", "BOOLEAN", 1L);
        config.refreshCache();
        String person = "{\"name\":\"Referred\",\"email\":\"referred@p.local\",\"password\":\"Passw0rd!x9\",\"pan\":\"ABCDE1234F\",\"consent\":true,\"referralCode\":\"";
        // A code nobody holds is refused, so the person does not think they were referred.
        assertEquals("REG-005", json.readTree(call(null, "POST", "/api/auth/register", person + "NOSUCH1\"}").getContentAsString()).path("error").asText());
        assertEquals(200, call(null, "POST", "/api/auth/register", person + "trref99\"}").getStatus());
        long customer = jdbc.queryForObject("SELECT id FROM users WHERE email = 'referred@p.local'", Long.class);
        assertEquals("TRREF99", jdbc.queryForObject("SELECT referred_by_code FROM users WHERE id = ?", String.class, customer));

        // The first paid payment is a sale (10% of the amount after discount, before GST); a later one a renewal (5%); none twice.
        var hook = (com.traderakshak.service.distribution.PaymentIncomeHook) org.springframework.test.util.AopTestUtils.getUltimateTargetObject(
            org.springframework.web.context.support.WebApplicationContextUtils.getRequiredWebApplicationContext(
                mvc.getDispatcherServlet().getServletContext()).getBean(com.traderakshak.service.distribution.PaymentIncomeHook.class));
        hook.paid(customer, "Pro", 1000.0, "PAY-900001");
        jdbc.update("INSERT INTO payments (user_id, amount, gst, discount, net_amount, payment_status, created_at) VALUES (?, 1000, 180, 0, 1180, 'success', '2026-12-16')", customer);
        hook.paid(customer, "Pro", 800.0, "TR-INV-TEST-2");
        hook.paid(customer, "Pro", 800.0, "TR-INV-TEST-2");
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT kind, amount::text AS amount, sale_ref FROM income_entry WHERE seller_node_id = "
            + "(SELECT id FROM distributor_node WHERE referral_code = 'TRREF99') ORDER BY id");
        assertEquals(2, rows.size(), rows.toString());
        assertEquals("SALE", rows.get(0).get("kind"));
        assertEquals("100.00", rows.get(0).get("amount"));
        assertEquals("RENEWAL", rows.get(1).get("kind"));
        assertEquals("40.00", rows.get(1).get("amount"));
        // The distributor is told; a customer with no code books nothing.
        assertTrue(jdbc.queryForObject("SELECT count(*) FROM notification_delivery_log WHERE user_id = ? AND notification_type = 'COMMISSION_BOOKED'", Integer.class, staff.getId().intValue()) >= 2);
        hook.paid(student.getId(), "Pro", 1000.0, "PAY-900002");
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM income_entry WHERE sale_ref = 'PAY-900002'", Integer.class));
    }
    @Test
    void brandStaffWorkOnAssignedInstitutesAndInstitutesNeedWhiteLabelSwitchedOn() throws Exception {
        String ed = "/api/brand/editor/";
        jdbc.update("UPDATE institutions SET white_label_allowed = FALSE WHERE id = 2");
        permissions.saveUser(superAdmin, staff, Map.of("white_label.edit", true));
        // Brand staff with no institute assigned open none; the Admin role is not limited until assigned.
        assertEquals(403, call(staff, "GET", ed + "2", null).getStatus());
        assertEquals(0, data(staff, "/api/brand/institutions").size());
        assertEquals(200, call(admin, "GET", ed + "2", null).getStatus());

        // Only a Super Admin assigns institutes.
        String two = "{\"ids\":[2]}";
        assertEquals(403, call(admin, "PUT", "/api/access/users/" + staff.getId() + "/institutes", two).getStatus());
        assertEquals(200, call(superAdmin, "PUT", "/api/access/users/" + staff.getId() + "/institutes", two).getStatus());
        assertEquals(400, call(superAdmin, "PUT", "/api/access/users/" + student.getId() + "/institutes", two).getStatus());
        assertEquals(200, call(staff, "GET", ed + "2", null).getStatus());
        assertEquals(403, call(staff, "GET", ed + "1", null).getStatus());
        assertEquals(List.of("2"), strings(data(staff, "/api/brand/institutions"), "id"));

        // The Institute Admin brands their own institute only once white label is switched on for it; only a Super Admin switches it.
        assertEquals(403, call(institute, "GET", ed + "2", null).getStatus());
        assertEquals(403, call(admin, "PUT", "/api/brand/institutions/2/allowed", "{\"allowed\":true}").getStatus());
        assertEquals(200, call(superAdmin, "PUT", "/api/brand/institutions/2/allowed", "{\"allowed\":true}").getStatus());
        assertEquals(200, call(institute, "GET", ed + "2", null).getStatus());
        assertEquals(403, call(institute, "GET", ed + "1", null).getStatus());
    }

    @Test
    void knownIncidentsAreFollowedDuplicatesMergeAndReportsLeaveOutSamples() throws Exception {
        String sp = "/api/support";
        permissions.saveUser(superAdmin, staff, Map.of("issue_desk.view", true));
        String issue = "{\"module\":\"Dashboard\",\"title\":\"Chart blank\",\"description\":\"The chart does not draw\",\"impact\":\"WORKAROUND\"}";
        var first = call(student, "POST", sp + "/issues", issue);
        assertEquals(200, first.getStatus(), first.getContentAsString());
        String firstRef = json.readTree(first.getContentAsString()).path("data").path("ref_no").asText();
        var second = call(retail, "POST", sp + "/issues", issue);
        long dupId = json.readTree(second.getContentAsString()).path("data").path("id").asLong();

        // A banner anyone sees; a student cannot open one; following it means being told when it is fixed.
        assertEquals(403, call(student, "POST", sp + "/desk/incidents", "{\"title\":\"Charts down\",\"message\":\"We are on it\"}").getStatus());
        var opened = call(staff, "POST", sp + "/desk/incidents", "{\"title\":\"Charts down\",\"message\":\"We are on it\",\"ticketRef\":\"" + firstRef + "\"}");
        assertEquals(200, opened.getStatus(), opened.getContentAsString());
        long incident = json.readTree(opened.getContentAsString()).path("data").path("id").asLong();
        JsonNode banner = data(retail, sp + "/incidents");
        assertEquals(1, banner.size());
        assertEquals(firstRef, banner.get(0).path("ticket_ref").asText());
        assertFalse(banner.get(0).path("following").asBoolean());
        assertEquals(200, call(retail, "POST", sp + "/incidents/" + incident + "/follow", "{\"follow\":true}").getStatus());
        assertTrue(data(retail, sp + "/incidents").get(0).path("following").asBoolean());

        // Merge: the duplicate closes, its raiser is told the number to follow, and the open issue gets a staff note.
        int version = jdbc.queryForObject("SELECT version FROM support_tickets WHERE id = ?", Integer.class, dupId);
        assertEquals(403, call(retail, "POST", sp + "/desk/issue/" + dupId + "/merge", "{\"into\":\"" + firstRef + "\",\"version\":" + version + "}").getStatus());
        assertEquals(409, call(staff, "POST", sp + "/desk/issue/" + dupId + "/merge", "{\"into\":\"" + firstRef + "\",\"version\":" + (version + 7) + "}").getStatus());
        assertEquals(400, call(staff, "POST", sp + "/desk/issue/" + dupId + "/merge", "{\"into\":\"SI-0000-0000\",\"version\":" + version + "}").getStatus());
        var merged = call(staff, "POST", sp + "/desk/issue/" + dupId + "/merge", "{\"into\":\"" + firstRef + "\",\"version\":" + version + "}");
        assertEquals(200, merged.getStatus(), merged.getContentAsString());
        assertEquals("CLOSED", jdbc.queryForObject("SELECT status FROM support_tickets WHERE id = ?", String.class, dupId));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM notification_delivery_log WHERE user_id = ? AND channel = 'IN_APP' AND notification_type = 'ISSUE_MERGED'", Integer.class, retail.getId().intValue()));
        assertEquals(409, call(staff, "POST", sp + "/desk/issue/" + dupId + "/merge", "{\"into\":\"" + firstRef + "\",\"version\":" + (version + 1) + "}").getStatus());

        // Resolving tells the follower once, and the banner goes.
        assertEquals(200, call(staff, "POST", sp + "/desk/incidents/" + incident + "/resolve", "{\"resolution\":\"Charts are back\"}").getStatus());
        assertEquals(0, data(retail, sp + "/incidents").size());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM notification_delivery_log WHERE user_id = ? AND channel = 'IN_APP' AND notification_type = 'SUPPORT_INCIDENT_RESOLVED'", Integer.class, retail.getId().intValue()));
        assertEquals(409, call(staff, "POST", sp + "/desk/incidents/" + incident + "/resolve", "{\"resolution\":\"Again\"}").getStatus());

        // Reports: desks only; a sample is left out; the merge counts as merged, not resolved.
        call(student, "POST", sp + "/issues", issue.replace("}", ",\"sample\":true}"));
        assertEquals(403, call(student, "GET", sp + "/desk/reports", null).getStatus());
        JsonNode rep = data(staff, sp + "/desk/reports?days=30");
        long total = 0; for (JsonNode w : rep.path("issue_volume")) total += w.path("n").asLong();
        assertEquals(jdbc.queryForObject("SELECT count(*) FROM support_tickets WHERE COALESCE(is_sample, FALSE) = FALSE", Long.class), total);
        assertTrue(rep.path("reopen").path("merged").asLong() >= 1);
        assertTrue(rep.path("issue_modules").size() >= 1);
    }

    @Test
    void optionDailyTradesAreSavedOncePerDayFirstTradesMarkedAndFailuresToldToTheSuperAdmin() throws Exception {
        var day1 = java.time.LocalDate.of(2026, 12, 10); var day2 = java.time.LocalDate.of(2026, 12, 11);
        var feb = java.time.LocalDate.of(2027, 2, 23);
        var ce = new com.traderakshak.broker.BrokerModels.ListedOption("PIDILITIND", "CE", 1840, "1", 500, 52.5, 1000.0, 500.0);
        var pe = new com.traderakshak.broker.BrokerModels.ListedOption("PIDILITIND", "PE", 1700, "2", 500, 31.0, 500.0, 500.0);
        jdbc.update("DELETE FROM option_daily_trade");
        optionDaily.save(day1, feb, List.of(ce), "Test");
        // The same day again updates the row: no duplicate.
        optionDaily.save(day1, feb, List.of(new com.traderakshak.broker.BrokerModels.ListedOption("PIDILITIND", "CE", 1840, "1", 500, 55.0, 1500.0, 1000.0)), "Test");
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM option_daily_trade WHERE trade_date = ?", Integer.class, java.sql.Date.valueOf(day1)));
        assertEquals(1000L, jdbc.queryForObject("SELECT volume FROM option_daily_trade WHERE trade_date = ?", Long.class, java.sql.Date.valueOf(day1)));
        assertTrue(jdbc.queryForObject("SELECT first_trade FROM option_daily_trade WHERE trade_date = ?", Boolean.class, java.sql.Date.valueOf(day1)));
        // The next day the CE is no longer a first trade; the PE is.
        optionDaily.save(day2, feb, List.of(ce, pe), "Test");
        assertFalse(jdbc.queryForObject("SELECT first_trade FROM option_daily_trade WHERE trade_date = ? AND option_type = 'CE'", Boolean.class, java.sql.Date.valueOf(day2)));
        assertTrue(jdbc.queryForObject("SELECT first_trade FROM option_daily_trade WHERE trade_date = ? AND option_type = 'PE'", Boolean.class, java.sql.Date.valueOf(day2)));

        // The screen: any saved date can be opened; admins only (the screen is admin-only), and only a Super Admin saves now.
        JsonNode d = data(admin, "/api/option-strikes/daily?date=2026-12-10");
        assertEquals(1, d.path("rows").size());
        assertEquals(55.0, d.path("rows").get(0).path("premium").asDouble(), 0.001);
        assertEquals(2, data(admin, "/api/option-strikes/daily/dates").path("dates").size());
        assertEquals(403, call(retail, "GET", "/api/option-strikes/daily?date=2026-12-10", null).getStatus());
        assertEquals(403, call(admin, "POST", "/api/option-strikes/daily/run", null).getStatus());

        // A failed capture (here: no F&O stock list) is recorded and the Super Admin is told once that day.
        var bad = java.time.LocalDate.of(2026, 12, 14);
        jdbc.update("DELETE FROM option_daily_run WHERE trade_date = ?", java.sql.Date.valueOf(bad));
        optionDaily.capture(bad, null);
        optionDaily.capture(bad, null);
        assertEquals("FAILED", jdbc.queryForObject("SELECT status FROM option_daily_run WHERE trade_date = ?", String.class, java.sql.Date.valueOf(bad)));
        assertEquals(2, jdbc.queryForObject("SELECT attempts FROM option_daily_run WHERE trade_date = ?", Integer.class, java.sql.Date.valueOf(bad)));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM notification_delivery_log WHERE user_id = ? AND channel = 'IN_APP' AND notification_type = 'DATA_OPTION_DAILY_FAILED'",
            Integer.class, superAdmin.getId().intValue()));
    }
}
