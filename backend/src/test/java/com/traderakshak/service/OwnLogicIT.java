package com.traderakshak.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.entity.User;
import com.traderakshak.repository.UserRepository;
import com.traderakshak.util.DateUtil;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/** Phase 5: a person's own logic is kept at 3:15 PM, for that person. Own database, dropped afterwards. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@TestPropertySource(properties = {"spring.datasource.password=123456", "sync.enabled=false", "server.ssl.enabled=false",
    "volbreakout.entry930.enabled=false", "spring.flyway.enabled=true"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OwnLogicIT {

    private static final String DB = "traderakshak_ownlogic_test";
    private static final String HOST = "jdbc:postgresql://localhost:5432/";
    private static final String ABOVE_100 = "{\"type\":\"group\",\"join\":\"AND\",\"items\":[{\"type\":\"condition\",\"left\":{\"kind\":\"price\",\"field\":\"close\",\"tf\":\"D\",\"offset\":0},"
        + "\"op\":\">\",\"right\":{\"kind\":\"number\",\"value\":100}}]}";

    private static void admin(String db, String... sql) throws Exception {
        try (Connection c = DriverManager.getConnection(HOST + db, "postgres", "123456"); Statement s = c.createStatement()) { for (String q : sql) s.execute(q); }
    }

    @DynamicPropertySource
    static void ownDatabase(DynamicPropertyRegistry r) throws Exception {
        admin("postgres", "DROP DATABASE IF EXISTS " + DB + " WITH (FORCE)", "CREATE DATABASE " + DB);
        Path dir = Files.createTempDirectory("tr-ownlogic");
        r.add("spring.datasource.url", () -> HOST + DB);
        r.add("app.storage.data-dir", dir::toString);
        r.add("app.security.key-dir", () -> dir.resolve("keys").toString());
    }

    @AfterAll
    void dropIt() throws Exception { admin("postgres", "DROP DATABASE IF EXISTS " + DB + " WITH (FORCE)"); }

    @Autowired MockMvc mvc;
    @Autowired UserRepository users;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired OwnLogicRecorder recorder;
    @Autowired com.traderakshak.security.PermissionService permissions;

    private final LocalDate today = DateUtil.todayDate();
    private User one, two;

    private User person(String name) {
        return users.saveAndFlush(User.builder().trUserId("TR-" + name).institutionId(1L).name(name).email(name + "@o.local").password("x")
            .role("paid_subscriber").userType("paid_subscriber").status("active").build());
    }

    @BeforeAll
    void data() {
        jdbc.update("UPDATE users SET must_change_password=FALSE");
        jdbc.update("UPDATE acl_mode SET mode='ENFORCE'");
        one = users.findById(person("one").getId()).orElseThrow();
        two = users.findById(person("two").getId()).orElseThrow();
        for (User u : new User[]{one, two}) for (String p : new String[]{"view", "create", "edit", "delete"})
            jdbc.update("INSERT INTO acl_user_permissions(user_id,permission_code,allowed) VALUES (?,?,TRUE)", u.getId(), "my_logic." + p);
    }

    private MockHttpServletResponse call(User who, String method, String path, Object body) throws Exception {
        var r = request(HttpMethod.valueOf(method), path).with(user(who));
        if (body != null) r.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        return mvc.perform(r).andReturn().getResponse();
    }

    private long save(User who, String name) throws Exception {
        var r = call(who, "POST", "/api/scanner/strategies", Map.of("name", name, "universe", "ALL_CASH", "definition", json.readTree(ABOVE_100)));
        assertEquals(200, r.getStatus(), r.getContentAsString());
        return json.readTree(r.getContentAsString()).path("data").path("id").asLong();
    }

    private void price(String symbol, LocalDate day, double close) {
        jdbc.update("INSERT INTO broker_market_candles(broker_name,broker_security_id,symbol,exchange_segment,candle_mode,trade_date,candle_time,open,high,low,close,volume) VALUES ('TEST',?,?,'NSE_EQ','DAILY',?,?,?,?,?,?,1000)",
            symbol, symbol, day.toString(), day + " 15:30", close, close, close, close);
    }

    @Test
    void keptForItsOwnerOnly() throws Exception {
        long id = save(one, "My breakout"), idle = save(one, "Not kept"), theirs = save(two, "Theirs");
        assertEquals(404, call(two, "PUT", "/api/scanner/strategies/" + id + "/track", Map.of("on", true)).getStatus());
        assertEquals(404, call(two, "GET", "/api/scanner/strategies/" + id, null).getStatus());
        assertEquals(200, call(one, "PUT", "/api/scanner/strategies/" + id + "/track", Map.of("on", true)).getStatus());

        // No prices of today: marked as not kept, not as "nothing matched".
        recorder.recordDay(today.atTime(15, 16));
        assertEquals("FAILED", jdbc.queryForObject("SELECT status FROM scanner_tracking_runs WHERE strategy_id=?", String.class, id));

        for (String s : new String[]{"HIGH", "HIGHER", "LOW"}) price(s, today.minusDays(1), 50);
        price("HIGH", today, 150);
        price("HIGHER", today, 160);
        price("LOW", today, 60);
        price("OLDHIGH", today.minusDays(1), 900);
        recorder.recordDay(today.atTime(15, 17));
        assertEquals("DONE", jdbc.queryForObject("SELECT status FROM scanner_tracking_runs WHERE strategy_id=?", String.class, id));
        assertEquals("HIGH,HIGHER", jdbc.queryForObject("SELECT string_agg(symbol,',' ORDER BY symbol) FROM qualified_stocks WHERE owner_user_id=?", String.class, one.getId()));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM qualified_stocks WHERE logic_id IN (?,?)", Integer.class, idle, theirs));
        recorder.recordDay(today.atTime(15, 18));
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM qualified_stocks", Integer.class), "a kept day is final");

        String mine = call(one, "GET", "/api/qualified-stocks?range=today", null).getContentAsString();
        assertTrue(mine.contains("HIGHER") && mine.contains("My breakout"));
        assertFalse(call(two, "GET", "/api/qualified-stocks?range=today", null).getContentAsString().contains("HIGHER"));
        assertFalse(call(two, "GET", "/api/qualified-stocks?range=today&list=U" + id, null).getContentAsString().contains("HIGHER"));

        // Deleted: gone from the builder, its kept days keep their name.
        assertEquals(200, call(one, "DELETE", "/api/scanner/strategies/" + id, null).getStatus());
        assertEquals(404, call(one, "GET", "/api/scanner/strategies/" + id, null).getStatus());
        assertFalse(call(one, "GET", "/api/scanner/strategies", null).getContentAsString().contains("My breakout"));
        assertTrue(call(one, "GET", "/api/qualified-stocks?range=today", null).getContentAsString().contains("My breakout"));
        assertEquals(200, call(one, "DELETE", "/api/scanner/strategies/" + idle, null).getStatus());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM scanner_strategies WHERE id=?", Integer.class, idle));

        // Whoever may no longer use My Logic is not scanned for.
        assertEquals(200, call(two, "PUT", "/api/scanner/strategies/" + theirs + "/track", Map.of("on", true)).getStatus());
        User boss = users.findByEmail("superadmin@traderakshak.local").orElseThrow();
        permissions.saveUser(boss, two, Map.of("my_logic.view", false));
        recorder.recordDay(today.atTime(15, 19));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM scanner_tracking_runs WHERE strategy_id=?", Integer.class, theirs));
        permissions.saveUser(boss, two, Map.of("my_logic.view", true));
        recorder.recordDay(today.atTime(15, 20));
        assertEquals(2, jdbc.queryForObject("SELECT stored_count FROM scanner_tracking_runs WHERE strategy_id=?", Integer.class, theirs));
    }

    @Test
    void tenAtMost() throws Exception {
        User three = users.findById(person("three").getId()).orElseThrow();
        long last = 0;
        for (int i = 0; i < 11; i++) last = jdbc.queryForObject("INSERT INTO scanner_strategies(user_id,institution_id,name,definition,track_daily) VALUES (?,1,?,'{}',?) RETURNING id",
            Long.class, three.getId(), "s" + i, i < 10);
        long eleventh = last;
        var refused = assertThrows(com.traderakshak.exception.TradeRakshakException.class, () -> scanner.track(three.getId(), eleventh, true));
        assertTrue(refused.getMessage().contains("10"));
        jdbc.update("UPDATE scanner_strategies SET track_daily=FALSE WHERE user_id=? AND name='s0'", three.getId());
        assertTrue(scanner.track(three.getId(), eleventh, true));
        jdbc.update("DELETE FROM scanner_strategies WHERE user_id=?", three.getId());
    }

    @Autowired com.traderakshak.service.scanner.ScannerService scanner;
}
