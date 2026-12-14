package com.traderakshak.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.entity.User;
import com.traderakshak.repository.UserRepository;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.doReturn;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * The Qualified Stocks screen and its files, with the example from the plan: 7, 8 and 9 December hold
 * 4, 5 and 6 stocks. Own database, built up to V84 first so that V85 finds a history to copy.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@TestPropertySource(properties = {"spring.datasource.password=123456", "sync.enabled=false", "server.ssl.enabled=false",
    "volbreakout.entry930.enabled=false", "spring.flyway.enabled=true"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class QualifiedStocksIT {

    private static final String DB = "traderakshak_qualified_test";
    private static final String HOST = "jdbc:postgresql://localhost:5432/";
    private static final String RANGE = "range=custom&from=2026-12-07&to=2026-12-09";

    private static void admin(String db, String... sql) throws Exception {
        try (Connection c = DriverManager.getConnection(HOST + db, "postgres", "123456"); Statement s = c.createStatement()) {
            for (String q : sql) s.execute(q);
        }
    }

    @DynamicPropertySource
    static void ownDatabase(DynamicPropertyRegistry r) throws Exception {
        admin("postgres", "DROP DATABASE IF EXISTS " + DB + " WITH (FORCE)", "CREATE DATABASE " + DB);
        var ds = new DriverManagerDataSource(HOST + DB, "postgres", "123456");
        Flyway.configure().dataSource(ds).locations("classpath:db/migration/postgresql").outOfOrder(true).target("84").load().migrate();
        // Two stored RSI 45 days; the second carries prices of another day and must be left out.
        admin(DB, "INSERT INTO volbreakout_shortlist(user_id,institution_id,trade_date,rank,symbol,sector,close_price,previous_close,day_volume,base_price,rsi14,"
            + "qualifying_count,finalized_at,price_as_of,strategy_key) VALUES "
            + "(1,1,'2026-11-30',1,'OLDONE','Steel',110,100,5000,90,55.5,9,'2026-11-30 15:15:20','2026-11-30','STOCH'),"
            + "(1,1,'2026-11-30',2,'OLDTWO','Steel',95,100,6000,90,50,9,'2026-11-30 15:15:20','2026-11-30','STOCH'),"
            + "(1,1,'2026-12-01',1,'STALE','Steel',110,100,5000,90,55.5,9,'2026-12-01 15:15:20','2026-11-30','STOCH'),"
            + "(2,1,'2026-11-30',1,'OTHERS','Steel',110,100,5000,90,55.5,9,'2026-11-30 15:15:20','2026-11-30','STOCH')");
        Path dir = Files.createTempDirectory("tr-qualified");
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
    @SpyBean QualifiedStocksService service;
    @SpyBean MarketCalendarService calendar;

    User boss, retail, other, student, institute;

    @BeforeAll
    void data() {
        jdbc.update("UPDATE users SET must_change_password=FALSE");
        jdbc.update("UPDATE acl_mode SET mode='ENFORCE'");
        boss = users.findByEmail("superadmin@traderakshak.local").orElseThrow();
        retail = person("retail", "paid_subscriber", 1L);
        other = person("other", "paid_subscriber", 1L);
        student = person("student", "paid_subscriber", 2L);
        institute = person("institute", "institution_admin", 2L);
        day("2026-12-07", 2, 1, 1, 0);
        day("2026-12-08", 2, 2, 1, 0);
        day("2026-12-09", 3, 2, 1, 2);
        jdbc.update("INSERT INTO scanner_strategies(id,user_id,institution_id,name,definition) VALUES (501,?,1,'My secret idea','{}')", retail.getId());
        jdbc.update("INSERT INTO qualified_stocks(qualified_date,qualified_at,symbol,stock_name,source_type,logic_id,owner_user_id,institution_id,price,origin) "
            + "VALUES ('2026-12-04',TIMESTAMPTZ '2026-12-04 15:15+05:30','MINE','=HYPERLINK(1)','USER_LOGIC',501,?,1,10,'LIVE')", retail.getId());
    }

    @BeforeEach
    void clock() { at("2026-12-09T18:00:00"); }

    private void at(String t) { doReturn(LocalDateTime.parse(t)).when(service).now(); }

    private User person(String name, String type, long institution) {
        return users.save(User.builder().trUserId("Q-" + name).institutionId(institution).name(name).email(name + "@p.local").password("x")
            .role(type).userType(type).status("active").createdAt("2026-12-14 10:00:00").updatedAt("2026-12-14 10:00:00").build());
    }

    /** How many stocks each of the four lists holds on a day. */
    private void day(String date, int... counts) {
        for (int l = 1; l <= 4; l++) {
            jdbc.update("INSERT INTO qualified_runs(run_date,list_id,status,stored_count) VALUES (CAST(? AS date),?,'DONE',?)", date, l, counts[l - 1]);
            for (int i = 1; i <= counts[l - 1]; i++)
                jdbc.update("INSERT INTO qualified_stocks(qualified_date,qualified_at,symbol,stock_name,sector,source_type,logic_id,rank_no,price,prev_close,change_pct,volume,"
                    + "signal_label,admin_detail,origin) VALUES (CAST(? AS date),CAST(? AS timestamptz),?,?,'Banks','SYSTEM',?,?,?,100,?,123456,?,CAST(? AS jsonb),'LIVE')",
                    date, date + " 15:15:00+05:30", "L" + l + "S" + i, "Company, \"" + i + "\"", l, i, 100.0 + i, (double) i, l == 4 ? "SELL" : "BUY", "{\"rsi14\":51.25,\"base_price\":99}");
        }
    }

    private MockHttpServletResponse call(User who, String method, String path, String body) throws Exception {
        return mvc.perform(request(HttpMethod.valueOf(method), path).with(user(who)).contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse();
    }

    private JsonNode data(User who, String path) throws Exception {
        var r = call(who, "GET", path, "{}");
        assertEquals(200, r.getStatus(), r.getContentAsString());
        return json.readTree(r.getContentAsString()).path("data");
    }

    @Test
    void theDaysAddUpOnScreenAndInBothFiles() throws Exception {
        JsonNode sum = data(retail, "/api/qualified-stocks/summary?" + RANGE), rows = data(retail, "/api/qualified-stocks?" + RANGE);
        List<String> counts = new ArrayList<>();
        sum.path("days").forEach(d -> counts.add(d.path("label").asText() + "=" + d.path("count").asLong()));
        assertEquals(List.of("09-Dec-2026=6", "08-Dec-2026=5", "07-Dec-2026=4"), counts);
        assertEquals(15, sum.path("total").asInt());
        assertEquals(15, rows.path("total").asInt());
        assertEquals(15, rows.path("rows").size());
        assertEquals("03:15 PM", rows.path("rows").get(0).path("time").asText());

        var csv = call(retail, "GET", "/api/qualified-stocks/export?format=csv&" + RANGE, "{}");
        assertTrue(csv.getHeader("Content-Disposition").contains("qualified_stocks_07-Dec-2026_to_09-Dec-2026.csv"));
        String text = csv.getContentAsString(StandardCharsets.UTF_8);
        assertEquals(16, text.split("\r\n").length);
        assertTrue(text.contains("\"Company, \"\"1\"\"\""));

        var file = call(retail, "GET", "/api/qualified-stocks/export?" + RANGE, "{}");
        try (var book = new XSSFWorkbook(new ByteArrayInputStream(file.getContentAsByteArray()))) {
            var sheet = book.getSheet("Qualified Stocks");
            assertEquals(15, sheet.getLastRowNum());
            assertNotNull(sheet.getCTWorksheet().getAutoFilter());
            assertEquals(1, sheet.getPaneInformation().getHorizontalSplitPosition());
            assertEquals(CellType.NUMERIC, sheet.getRow(1).getCell(0).getCellType());
            var s = book.getSheet("Date-wise Summary");
            assertEquals(15, s.getRow(4).getCell(2).getNumericCellValue());
            assertEquals("Total", s.getRow(4).getCell(0).getStringCellValue());
        }
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE action='QUALIFIED_STOCKS_DOWNLOAD' AND actor_id=? AND detail->>'rows'='15'", Integer.class, retail.getId()));
    }

    @Test
    void othersNeverSeeTheRuleOrTheHiddenList() throws Exception {
        String all = data(retail, "/api/qualified-stocks?" + RANGE) + " " + data(retail, "/api/qualified-stocks/summary?" + RANGE)
            + call(retail, "GET", "/api/qualified-stocks/export?format=csv&" + RANGE, "{}").getContentAsString();
        for (String s : List.of("RSI", "rsi", "Stochastic", "base_price", "Base price", "F&O", "L4S1", "prev_close", "institute", "owner", "51.25", "qualified_total")) assertFalse(all.contains(s), s);
        assertTrue(all.contains("Swing List 1"));
        assertEquals(0, data(retail, "/api/qualified-stocks?list=L4&" + RANGE).path("total").asInt());
        assertEquals(15, data(retail, "/api/qualified-stocks?sort=rsi14&owner=1&source=USER_LOGIC&" + RANGE).path("total").asInt(), "choices of administrators do nothing here");

        assertEquals(17, data(boss, "/api/qualified-stocks?" + RANGE).path("total").asInt());
        JsonNode l4 = data(boss, "/api/qualified-stocks?list=L4&" + RANGE);
        assertEquals("F&O Volume Sell", l4.path("rows").get(0).path("list").asText());
        assertEquals(51.25, l4.path("rows").get(0).path("rsi14").asDouble());

        // Switched on by the Super Admin, under a name of their choice.
        assertEquals(403, call(retail, "PUT", "/api/qualified-stocks/lists/4", "{\"publicName\":\"x\",\"visible\":true}").getStatus());
        assertEquals(200, call(boss, "PUT", "/api/qualified-stocks/lists/4", "{\"publicName\":\"Watch B\",\"visible\":true}").getStatus());
        assertTrue(data(retail, "/api/qualified-stocks?list=L4&" + RANGE).toString().contains("Watch B"));
        assertEquals(200, call(boss, "PUT", "/api/qualified-stocks/lists/4", "{\"publicName\":\"F&O List\",\"visible\":false}").getStatus());
    }

    @Test
    void aUsersOwnLogicIsTheirsAlone() throws Exception {
        String day = "range=custom&from=2026-12-04";
        assertEquals(1, data(retail, "/api/qualified-stocks?" + day).path("total").asInt());
        assertEquals("My secret idea", data(retail, "/api/qualified-stocks?list=U501&" + day).path("rows").get(0).path("list").asText());
        assertEquals(0, data(other, "/api/qualified-stocks?" + day).path("total").asInt());
        assertEquals(0, data(other, "/api/qualified-stocks?list=U501&" + day).path("total").asInt());
        assertFalse(data(other, "/api/qualified-stocks/summary?" + day).toString().contains("secret"));
        JsonNode row = data(boss, "/api/qualified-stocks?source=USER_LOGIC&role=RETAIL&owner=" + retail.getId() + "&" + day).path("rows").get(0);
        assertEquals("retail", row.path("owner").asText());

        // A name that looks like a formula stays text in both files.
        assertTrue(call(retail, "GET", "/api/qualified-stocks/export?format=csv&" + day, "{}").getContentAsString().contains(",'=HYPERLINK(1),"));
        try (var book = new XSSFWorkbook(new ByteArrayInputStream(call(retail, "GET", "/api/qualified-stocks/export?" + day, "{}").getContentAsByteArray()))) {
            for (Row r : book.getSheetAt(0)) for (Cell c : r) assertNotEquals(CellType.FORMULA, c.getCellType());
        }
    }

    @Test
    void aDayWithoutStocksSaysWhy() throws Exception {
        assertEquals("HOLIDAY", state(retail, "range=custom&from=2026-12-06"));
        assertEquals("FUTURE", state(retail, "range=custom&from=2026-12-20"));
        assertEquals("BEFORE", state(retail, "range=custom&from=2026-10-05"));
        assertEquals("FAILED", state(retail, "range=custom&from=2026-12-02"), "the list was being kept, but not that day");
        at("2026-12-10T11:00:00");
        assertEquals("2026-12-09", data(retail, "/api/qualified-stocks/summary?range=latest").path("from").asText(), "before 3:15 PM: the last finished day");
        at("2026-12-10T15:15:00");
        assertEquals("PENDING", state(retail, "range=latest"));
        assertEquals("PENDING", state(retail, "range=today"));
        assertEquals("OK", state(retail, "range=yesterday"));
        at("2026-12-10T19:00:00");
        assertEquals("FAILED", state(retail, "range=today"));
        at("2026-12-12T11:00:00");                                            // Saturday: the last trading day
        assertEquals("2026-12-11", data(retail, "/api/qualified-stocks/summary?range=latest").path("from").asText());
        assertEquals(400, call(retail, "GET", "/api/qualified-stocks?range=custom&from=2026-12-09&to=2026-12-07", "{}").getStatus());
        assertEquals(400, call(retail, "GET", "/api/qualified-stocks?range=custom", "{}").getStatus());
    }

    private String state(User who, String q) throws Exception { return data(who, "/api/qualified-stocks/summary?" + q).path("days").get(0).path("state").asText(); }

    @Test
    void sortingAndSearchingCoverTheWholeRange() throws Exception {
        JsonNode rows = data(boss, "/api/qualified-stocks?sort=price&dir=desc&" + RANGE).path("rows");
        assertEquals("2026-12-09", rows.get(0).path("date").asText());
        assertEquals(103, rows.get(0).path("price").asDouble());
        assertEquals(3, data(boss, "/api/qualified-stocks?search=l1s1&" + RANGE).path("total").asInt());
        assertEquals(0, data(boss, "/api/qualified-stocks?search=%25%25&" + RANGE).path("total").asInt(), "a percent sign is only a percent sign");
        assertEquals(200, call(boss, "GET", "/api/qualified-stocks?sort=price;drop&dir=x&" + RANGE, "{}").getStatus());
    }

    @Test
    void storedHistoryWasCopiedOnce() throws Exception {
        assertEquals(List.of("OLDONE", "OLDTWO"), jdbc.queryForList("SELECT symbol FROM qualified_stocks WHERE origin='BACKFILL' ORDER BY symbol", String.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM qualified_runs WHERE run_date='2026-11-30' AND list_id=1 AND status='DONE' AND qualified_total=9", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM qualified_runs WHERE run_date='2026-12-01'", Integer.class));
        assertEquals(10.0, jdbc.queryForObject("SELECT change_pct FROM qualified_stocks WHERE symbol='OLDONE'", Double.class));
    }

    @Test
    void onlyThoseAllowedGetIn() throws Exception {
        for (User u : List.of(student, institute)) {
            assertEquals(403, call(u, "GET", "/api/qualified-stocks", "{}").getStatus());
            assertEquals(403, call(u, "GET", "/api/qualified-stocks/export", "{}").getStatus());
        }
    }
}
