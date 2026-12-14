package com.traderakshak.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.entity.User;
import com.traderakshak.repository.UserRepository;
import com.traderakshak.service.AppConfigService;
import com.traderakshak.service.QualifiedStocksRecorder;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * Phase 0 of the access-control plan, end to end: who can reach what, on the real filter chain and
 * controllers. Builds its own database from every migration and drops it afterwards, so it also
 * proves a brand-new install comes up with one private admin password and no usable sample login.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@TestPropertySource(properties = {"spring.datasource.password=123456", "sync.enabled=false", "server.ssl.enabled=false",
    "volbreakout.entry930.enabled=false", "spring.flyway.enabled=true"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class LockdownIT {

    private static final String DB = "traderakshak_lockdown_test";
    private static final String HOST = "jdbc:postgresql://localhost:5432/";
    private static Path dir;

    private static void admin(String... sql) throws Exception {
        try (Connection c = DriverManager.getConnection(HOST + "postgres", "postgres", "123456"); Statement s = c.createStatement()) {
            for (String q : sql) s.execute(q);
        }
    }

    @DynamicPropertySource
    static void ownDatabase(DynamicPropertyRegistry r) throws Exception {
        admin("DROP DATABASE IF EXISTS " + DB + " WITH (FORCE)", "CREATE DATABASE " + DB);
        dir = Files.createTempDirectory("tr-lockdown");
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
    @Autowired AppConfigService config;
    @Autowired BrokerSecretUpgrade upgrade;
    @Autowired SecretCipher cipher;
    @Autowired QualifiedStocksRecorder recorder;
    @Autowired ObjectMapper json;
    @Autowired com.traderakshak.config.DataInitializer initializer;

    User superAdmin, platform, instA, paidA, paidB;

    @BeforeAll
    void people() {
        // Phase 1's permission check only watches here, so these tests prove the older rules hold alone.
        jdbc.update("UPDATE acl_mode SET mode='LOG'");
        jdbc.update("UPDATE users SET must_change_password=FALSE");
        superAdmin = users.findByEmail("superadmin@traderakshak.local").orElseThrow();
        platform = person("platform", "platform_admin", 1L);
        instA = person("inst.a", "institution_admin", 1L);
        paidA = person("paid.a", "paid_subscriber", 1L);
        paidB = person("paid.b", "paid_subscriber", 2L);
    }

    private User person(String name, String type, long institute) {
        return users.save(User.builder().trUserId("T-" + name).institutionId(institute).name(name).email(name + "@test.local")
            .password(encoder.encode("Correct#" + name)).role(type).userType(type).level("level_2").plan("Pro").segments("ALL")
            .status("active").createdAt("2026-12-13 10:00:00").updatedAt("2026-12-13 10:00:00").build());
    }

    private int call(User who, HttpMethod m, String path, String body) throws Exception {
        var req = request(m, path).contentType(MediaType.APPLICATION_JSON).content(body == null ? "{}" : body);
        if (who != null) req.with(user(who));
        return mvc.perform(req).andReturn().getResponse().getStatus();
    }

    private String body(User who, String path) throws Exception {
        return mvc.perform(get(path).with(user(who))).andReturn().getResponse().getContentAsString();
    }

    private JsonNode login(String email, String password) throws Exception {
        return json.readTree(mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(
            json.writeValueAsString(java.util.Map.of("email", email, "password", password, "consent", true))))
            .andReturn().getResponse().getContentAsString());
    }

    @Test
    void aNewInstallHasOneAdminWithAPrivatePassword() throws Exception {
        String file = Files.readString(dir.resolve("FIRST-LOGIN.txt"));
        String password = file.lines().filter(l -> l.startsWith("Password:")).findFirst().orElseThrow().substring(9).trim();
        assertTrue(login("superadmin@traderakshak.local", password).path("success").asBoolean());
        assertFalse(login("superadmin@traderakshak.local", "Admin@123").path("success").asBoolean());
        for (String sample : new String[]{"admin@algo.local", "academy@sta.demo"})
            assertFalse(login(sample, "Admin@123").path("success").asBoolean(), sample);
    }

    @Test
    void sampleLoginsAreSwitchedOffButNeverTheOnlySuperAdmin() {
        var init = org.springframework.test.util.AopTestUtils.getTargetObject(initializer);
        String mine = superAdmin.getPassword();
        jdbc.update("UPDATE users SET password=?, status='active' WHERE email='subscriber@demo.local'", encoder.encode("User@123"));
        jdbc.update("UPDATE users SET password=?, status='active' WHERE email='trainer@demo.local'", encoder.encode("changed-by-owner"));
        jdbc.update("UPDATE users SET password=? WHERE id=?", encoder.encode("Admin@123"), superAdmin.getId());
        ReflectionTestUtils.invokeMethod(init, "deactivateDemoAccounts");
        assertEquals("active", users.findById(superAdmin.getId()).orElseThrow().getStatus(), "the owner is never locked out");
        assertEquals("inactive", jdbc.queryForObject("SELECT status FROM users WHERE email='subscriber@demo.local'", String.class));
        assertEquals("active", jdbc.queryForObject("SELECT status FROM users WHERE email='trainer@demo.local'", String.class));
        jdbc.update("UPDATE users SET password=? WHERE id=?", mine, superAdmin.getId());
    }

    @Test
    void registrationIsClosedUntilOpened() throws Exception {
        String req = "{\"name\":\"New\",\"email\":\"new@test.local\",\"password\":\"Passw0rd!x\",\"pan\":\"ABCDE1234F\",\"consent\":true}";
        assertFalse(json.readTree(mvc.perform(get("/api/auth/options")).andReturn().getResponse().getContentAsString())
            .path("data").path("selfRegistration").asBoolean(true));
        assertEquals("REG-000", json.readTree(mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(req))
            .andReturn().getResponse().getContentAsString()).path("error").asText());
        config.setValue("auth.self_registration", "true", "USER_ACCESS", "BOOLEAN", 1L);
        config.refreshCache();
        assertTrue(json.readTree(mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(req))
            .andReturn().getResponse().getContentAsString()).path("success").asBoolean());
        User u = users.findByEmail("new@test.local").orElseThrow();
        assertEquals("free_trial", u.getRole());
        assertEquals("free_trial", u.getUserType());
        config.setValue("auth.self_registration", "false", "USER_ACCESS", "BOOLEAN", 1L);
        config.refreshCache();
    }

    @Test
    void fiveWrongPasswordsLockTheAccount() throws Exception {
        person("locked", "paid_subscriber", 1L);
        for (int i = 0; i < 5; i++) login("locked@test.local", "wrong-" + i);
        assertFalse(login("locked@test.local", "Correct#locked").path("success").asBoolean());
        jdbc.update("UPDATE users SET lockout_until='2020-01-01 00:00:00' WHERE email='locked@test.local'");
        assertTrue(login("locked@test.local", "Correct#locked").path("success").asBoolean());
    }

    @Test
    void onlyTheRightTokenOpensTheApi() throws Exception {
        JsonNode d = login("paid.a@test.local", "Correct#paid.a").path("data");
        assertEquals(200, mvc.perform(get("/api/users/me").header("Authorization", "Bearer " + d.path("token").asText()))
            .andReturn().getResponse().getStatus());
        assertEquals(401, mvc.perform(get("/api/users/me").header("Authorization", "Bearer " + d.path("refreshToken").asText()))
            .andReturn().getResponse().getStatus());
        assertEquals(401, call(null, HttpMethod.GET, "/api/users/me", null));
    }

    @Test
    void platformSwitchesNeedAnOperator() throws Exception {
        String[][] closed = {
            {"GET", "/api/data"}, {"GET", "/api/data/backend-tables"}, {"GET", "/api/data/backend-tables/users/download"},
            {"POST", "/api/data/backend-tables/permissions/clean"}, {"POST", "/api/data/database/backup"}, {"POST", "/api/data/database/remove"},
            {"GET", "/api/api/admin/config/settings"}, {"GET", "/api/admin/config/settings"}, {"PUT", "/api/api/admin/config/settings/x"},
            {"DELETE", "/api/api/indicators/cache"}, {"POST", "/api/api/indicators/settings"},
            {"GET", "/api/api/admin/project-health"}, {"GET", "/api/actuator/metrics"},
            {"POST", "/api/sync/run"}, {"POST", "/api/live-prices/restart"}, {"POST", "/api/trading/volbreakout/settings"},
            {"POST", "/api/trading/volbreakout/mode"}, {"POST", "/api/trading/auto/strategies/settings"},
            {"POST", "/api/tracker/volbreakout/finalize"}, {"POST", "/api/tracker/dead-symbols/deactivate"},
            {"POST", "/api/tracker/market-cap/refresh"}, {"PUT", "/api/tracker/config"}, {"PUT", "/api/tracker/automation/config"},
            {"POST", "/api/events"}, {"DELETE", "/api/events/1"}, {"POST", "/api/events/sources"},
            {"GET", "/api/admin/subscriptions/users"}, {"GET", "/api/admin/features"},
            {"POST", "/api/strategy-builder/admin/marketplace/1/approve"},
            {"GET", "/api/enterprise/compliance/audit-log"}, {"GET", "/api/enterprise/reports/subscription-report"}};
        StringBuilder open = new StringBuilder();
        for (String[] c : closed) for (User u : new User[]{paidA, instA}) {
            int s = call(u, HttpMethod.valueOf(c[0]), c[1], null);
            if (s != 403) open.append(u.getUserType()).append(' ').append(c[0]).append(' ').append(c[1]).append(" -> ").append(s).append('\n');
        }
        assertEquals("", open.toString());
        assertEquals(403, call(platform, HttpMethod.POST, "/api/data/database/remove", null));
        assertEquals(403, call(paidA, HttpMethod.GET, "/api/admin/management/users/dashboard", null));
        assertEquals(403, call(paidA, HttpMethod.GET, "/api/enterprise/reports/user-report", null));
        String report = body(instA, "/api/enterprise/reports/user-report");
        assertTrue(report.contains("paid.a@test.local") && !report.contains("paid.b@test.local"), "own institute only");
        for (String ok : new String[]{"/api/data/backend-tables", "/api/admin/config/settings", "/api/admin/management/users/dashboard", "/api/user-hierarchy/users"})
            for (User u : new User[]{superAdmin, platform}) assertEquals(200, call(u, HttpMethod.GET, ok, null), u.getEmail() + " " + ok);
        assertEquals(200, call(instA, HttpMethod.GET, "/api/admin/management/users/dashboard", null));
        assertEquals(200, call(paidA, HttpMethod.GET, "/api/events", null));
        assertNotEquals(401, call(null, HttpMethod.GET, "/api/actuator/health", null));
    }

    @Test
    void secretTablesAreNotInTheTableBrowser() throws Exception {
        String list = body(superAdmin, "/api/data/backend-tables");
        for (String t : new String[]{"users", "broker_credentials", "password_reset_tokens", "role_permissions", "qualified_stocks"}) {
            assertFalse(list.contains("\"tableName\":\"" + t + "\""), t);
            assertNotEquals(200, call(superAdmin, HttpMethod.GET, "/api/data/backend-tables/" + t + "/download", null), t);
            assertNotEquals(200, call(superAdmin, HttpMethod.POST, "/api/data/backend-tables/" + t + "/clean", null), t);
        }
        assertTrue(list.contains("\"tableName\":\"stock_master\""));
        jdbc.update("INSERT INTO event_sources(source_name,source_type,api_url,api_key,status) VALUES ('Probe','api','http://x','SECRET-KEY-1','active')");
        assertFalse(body(paidA, "/api/events").contains("SECRET-KEY-1"));
        assertFalse(body(paidA, "/api/events/sources").contains("SECRET-KEY-1"));
        assertTrue(body(superAdmin, "/api/events/sources").contains("SECRET-KEY-1"));
    }

    @Test
    void anInstituteAdminCannotReachAnotherInstituteOrClimb() throws Exception {
        // "Not yours" and "does not exist" get the same answer, so account numbers cannot be probed.
        String off = "{\"status\":\"inactive\"}", on = "{\"status\":\"active\"}";
        assertEquals(400, call(instA, HttpMethod.PUT, "/api/admin/management/users/" + paidB.getId() + "/status", off));
        assertEquals(400, call(instA, HttpMethod.PUT, "/api/admin/management/users/999999/status", off));
        assertEquals(400, call(instA, HttpMethod.PUT, "/api/admin/management/users/" + superAdmin.getId() + "/status", off));
        assertEquals(400, call(instA, HttpMethod.POST, "/api/admin/management/users/" + superAdmin.getId() + "/reset-password", "{\"password\":\"Hacked#12345\"}"));
        assertEquals(200, call(instA, HttpMethod.PUT, "/api/admin/management/users/" + paidA.getId() + "/status", off));
        assertEquals(200, call(instA, HttpMethod.PUT, "/api/admin/management/users/" + paidA.getId() + "/status", on));
        assertEquals("active", jdbc.queryForObject("SELECT status FROM users WHERE id=?", String.class, paidB.getId()));
        call(instA, HttpMethod.POST, "/api/admin/management/users",
            "{\"id\":" + instA.getId() + ",\"name\":\"inst.a\",\"email\":\"inst.a@test.local\",\"role\":\"super_admin\"}");
        call(instA, HttpMethod.POST, "/api/admin/management/users",
            "{\"name\":\"evil\",\"email\":\"evil@test.local\",\"password\":\"Passw0rd!x\",\"role\":\"super_admin\"}");
        call(instA, HttpMethod.POST, "/api/user-hierarchy/users/" + paidA.getId() + "/change-type", "{\"userType\":\"super_admin\"}");
        call(paidA, HttpMethod.POST, "/api/user-hierarchy/users/" + paidA.getId() + "/change-type", "{\"userType\":\"super_admin\"}");
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE 'super_admin' IN (role,user_type)", Integer.class));
        assertNotEquals(200, call(paidA, HttpMethod.POST, "/api/user-hierarchy/users/" + paidB.getId() + "/suspend", "{}"));
        assertFalse(body(instA, "/api/admin/management/users/dashboard").contains("paid.b@test.local"));
        // The only super admin cannot switch themselves off.
        assertNotEquals(200, call(superAdmin, HttpMethod.PUT, "/api/admin/management/users/" + superAdmin.getId() + "/status", off));
        assertEquals("active", jdbc.queryForObject("SELECT status FROM users WHERE id=?", String.class, superAdmin.getId()));
    }

    @Test
    void aTypedPasswordIsNotWrittenToTheAudit() throws Exception {
        assertEquals(200, call(superAdmin, HttpMethod.POST, "/api/admin/management/users",
            "{\"name\":\"Audit Me\",\"email\":\"audit@test.local\",\"password\":\"VerySecret#987\",\"role\":\"paid_subscriber\"}"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE detail::text LIKE '%VerySecret#987%'", Integer.class));
        assertTrue(login("audit@test.local", "VerySecret#987").path("success").asBoolean());
    }

    @Test
    void oneUserCannotOpenAnothersRecords() throws Exception {
        Long s = jdbc.queryForObject("INSERT INTO strategies(user_id,name,status,is_public) VALUES (?,'Private','active',0) RETURNING id", Long.class, paidA.getId());
        for (String p : new String[]{"/api/strategy-builder/strategies/" + s, "/api/strategy-builder/strategies/" + s + "/versions",
            "/api/strategy-builder/strategies/" + s + "/backtests", "/api/ranking/history/" + s}) {
            assertEquals(403, call(paidB, HttpMethod.GET, p, null), p);
            assertNotEquals(403, call(paidA, HttpMethod.GET, p, null), p);
        }
        assertEquals(403, call(paidB, HttpMethod.DELETE, "/api/strategy-builder/strategies/" + s, null));
        assertEquals(403, call(paidB, HttpMethod.DELETE, "/api/strategies/" + s, null));
        assertEquals(403, call(paidB, HttpMethod.DELETE, "/api/strategies/999999", null), "a number that does not exist looks the same");
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM strategies WHERE id=? AND status='active'", Integer.class, s));
    }

    @Test
    void theMarketplaceFilterIsNotSql() throws Exception {
        String evil = "x' UNION SELECT id,password,email,'a','b','c','d','e','f','g' FROM users--";
        var res = mvc.perform(get("/api/strategy-builder/marketplace").param("category", evil).with(user(paidA))).andReturn().getResponse();
        assertFalse(res.getContentAsString().contains("$2a$"));
        assertEquals(200, res.getStatus());
    }

    @Test
    void oldBrokerSecretsAreEncryptedInPlace() {
        String old = Base64.getEncoder().encodeToString("pin-4321".getBytes());
        Long id = jdbc.queryForObject("INSERT INTO broker_credentials(user_id,broker_name,broker_label,dhan_pin_enc) VALUES (?,'test','test',?) RETURNING id",
            Long.class, paidA.getId(), old);
        assertEquals(1, upgrade.upgrade());
        String now = jdbc.queryForObject("SELECT dhan_pin_enc FROM broker_credentials WHERE id=?", String.class, id);
        assertTrue(now.startsWith("enc1:"));
        assertEquals("pin-4321", cipher.decrypt(now));
        assertEquals(0, upgrade.upgrade(), "nothing left to do the second time");
        jdbc.update("DELETE FROM broker_credentials WHERE id=?", id);
    }

    // ── The 3:15 PM record ───────────────────────────────────────────────────

    private int run(LocalDate day, long list) {
        Object o = ReflectionTestUtils.invokeMethod(recorder, "rsiList", list, day);
        Integer n = ReflectionTestUtils.invokeMethod(recorder, "save", day, list, o);
        return n == null ? -1 : n;
    }

    private void frozen(LocalDate day, String strategy, int rank, String symbol, String asOf, String at) {
        jdbc.update("INSERT INTO volbreakout_shortlist(user_id,institution_id,trade_date,rank,symbol,sector,close_price,base_price,previous_close,"
            + "day_volume,volume_ratio,rsi14,qualifying_count,finalized_at,price_as_of,strategy_key) VALUES (1,1,?,?,?,'IT',102.5,101,100,5000,1.8,55,9,?,?,?)",
            day.toString(), rank, symbol, at, asOf, strategy);
    }

    @Test
    void theDayIsRecordedOnceAndNeverChanges() {
        LocalDate day = LocalDate.of(2026, 12, 14);
        for (int i = 1; i <= 5; i++) frozen(day, "STOCH", i, "STK" + i, day.toString(), day + " 15:15:08");
        assertEquals(5, run(day, 1));
        assertEquals(0, run(day, 1), "a second run adds nothing");
        assertEquals(5, jdbc.queryForObject("SELECT COUNT(*) FROM qualified_stocks WHERE qualified_date='2026-12-14' AND logic_id=1", Integer.class));
        assertEquals("DONE|5|9", jdbc.queryForObject("SELECT status||'|'||stored_count||'|'||qualified_total FROM qualified_runs WHERE run_date='2026-12-14' AND list_id=1", String.class));
        assertEquals("2026-12-14 15:15:08|2.5|LIVE|55.0", jdbc.queryForObject("SELECT to_char(qualified_at AT TIME ZONE 'Asia/Kolkata','YYYY-MM-DD HH24:MI:SS')"
            + "||'|'||change_pct||'|'||origin||'|'||(admin_detail->>'rsi14') FROM qualified_stocks WHERE symbol='STK1'", String.class));
        for (String sql : new String[]{"UPDATE qualified_stocks SET price=1", "DELETE FROM qualified_stocks", "DELETE FROM qualified_runs",
            "UPDATE qualified_runs SET status='FAILED' WHERE list_id=1 AND run_date='2026-12-14'"})
            assertThrows(org.springframework.dao.DataAccessException.class, () -> jdbc.update(sql), sql);
    }

    @Test
    void aFailedScanIsMarkedAndCanStillSucceedLater() {
        LocalDate day = LocalDate.of(2026, 12, 15);
        frozen(day, "VOLUME", 1, "OLDP", "2026-12-14", day + " 15:15:08");
        assertEquals(0, run(day, 2), "prices of another day are not a qualified stock");
        assertEquals("FAILED", jdbc.queryForObject("SELECT status FROM qualified_runs WHERE run_date='2026-12-15' AND list_id=2", String.class));
        jdbc.update("DELETE FROM volbreakout_shortlist WHERE trade_date='2026-12-15'");
        frozen(day, "VOLUME", 1, "REBUILT", day.toString(), "2026-12-16 09:04:00");
        ReflectionTestUtils.invokeMethod(recorder, "recordRebuiltLists", LocalDate.of(2026, 12, 16));
        assertEquals("LATE", jdbc.queryForObject("SELECT status FROM qualified_runs WHERE run_date='2026-12-15' AND list_id=2", String.class));
        assertEquals("REBUILT|LATE", jdbc.queryForObject("SELECT symbol||'|'||origin FROM qualified_stocks WHERE qualified_date='2026-12-15'", String.class));
    }

    @Test
    void fnoAndTheWholeDay() {
        LocalDate day = LocalDate.of(2026, 12, 17);
        jdbc.update("INSERT INTO fno_stoch_sell_runs(signal_date,timeframe,first_check_at,last_check_at,universe_count,evaluated_count) "
            + "VALUES ('2026-12-17','60','2026-12-17 09:16','2026-12-17 15:16',216,210)");
        ReflectionTestUtils.invokeMethod(recorder, "recordDay", day.atTime(15, 16));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM qualified_runs WHERE run_date='2026-12-17' AND list_id=4", Integer.class), "the 15:15 candle is not read yet");
        for (String[] x : new String[][]{{"EARLY", "11:17"}, {"LAST", "15:17"}, {"AFTER", "15:31"}})
            jdbc.update("INSERT INTO fno_stoch_sell_signals(signal_date,timeframe,symbol,signal_at,price,prev_close,volume,avg_volume_20,prev_volume,volume_ratio,"
                + "stoch_k,stoch_d,stoch_k_prev,stoch_d_prev,candle_start,candle_end,candle_source) VALUES ('2026-12-17','60',?,CAST(? AS timestamp),98,100,2,1,1,2,"
                + "85,86,87,86,'2026-12-17 10:15','2026-12-17 11:15','x')", x[0], "2026-12-17 " + x[1]);
        jdbc.update("UPDATE fno_stoch_sell_runs SET last_check_at='2026-12-17 15:18:05' WHERE signal_date='2026-12-17'");
        ReflectionTestUtils.invokeMethod(recorder, "recordDay", day.atTime(15, 19));
        assertEquals("DONE|2", jdbc.queryForObject("SELECT status||'|'||stored_count FROM qualified_runs WHERE run_date='2026-12-17' AND list_id=4", String.class));
        assertEquals("EARLY,LAST|-2", jdbc.queryForObject("SELECT string_agg(symbol,',' ORDER BY symbol)||'|'||MIN(change_pct)::int FROM qualified_stocks "
            + "WHERE qualified_date='2026-12-17' AND logic_id=4", String.class), "a signal after the cut is not one of 3:15 PM");
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM qualified_runs WHERE run_date='2026-12-17' AND list_id IN (1,2)", Integer.class), "still waiting");
        ReflectionTestUtils.invokeMethod(recorder, "recordDay", day.atTime(15, 45));
        assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM qualified_runs WHERE run_date='2026-12-17' AND status='FAILED'", Integer.class),
            "lists whose scan never ran are failed, not empty");

        // A day worked out later from stored candles is kept as late; one where nothing was found is a finished day.
        jdbc.update("INSERT INTO fno_stoch_sell_runs(signal_date,timeframe,first_check_at,last_check_at,universe_count,evaluated_count,rebuilt) "
            + "VALUES ('2026-12-18','60','2026-12-20 10:00','2026-12-20 10:00',216,210,true)");
        ReflectionTestUtils.invokeMethod(recorder, "recordRebuiltLists", LocalDate.of(2026, 12, 21));
        assertEquals("LATE|0", jdbc.queryForObject("SELECT status||'|'||stored_count FROM qualified_runs WHERE run_date='2026-12-18' AND list_id=4", String.class));
    }
}
