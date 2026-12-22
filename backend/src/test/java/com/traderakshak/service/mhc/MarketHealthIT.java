package com.traderakshak.service.mhc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.traderakshak.entity.User;
import com.traderakshak.repository.UserRepository;
import com.traderakshak.security.PermissionService;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * Prompt 4 on the real filter chain, in a database of its own built from every migration (dropped after):
 * access per role, Super-Admin-only grants, action labels, index registration, the 70% CHECK, Stock Outlook
 * states, and the loaders against a fake NSE server (200, 404, 403, a web page, a timeout). Never the real site.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@TestPropertySource(properties = {"spring.datasource.password=123456", "sync.enabled=false", "server.ssl.enabled=false",
    "volbreakout.entry930.enabled=false", "spring.flyway.enabled=true", "mh.daily.enabled=false"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MarketHealthIT {

    private static final String DB = "traderakshak_market_health_test";
    private static final String HOST = "jdbc:postgresql://localhost:5432/";

    private static final String REAL_LIST = "Company Name,Industry,Symbol,Series,ISIN Code\n"
        + "360 ONE WAM Ltd.,Financial Services,360ONE,EQ,INE466L01038\n"
        + "ABB India Ltd.,Capital Goods,ABB,EQ,INE117A01022\n"
        + "Dummy Inox Green Ltd.,Construction,DUMMYINXGN,EQ,DUM510W01014\n"
        + "Reliance Industries Ltd.,Oil Gas & Consumable Fuels,RELIANCE,EQ,INE002A01018\n";

    private static void admin(String... sql) throws Exception {
        try (Connection c = DriverManager.getConnection(HOST + "postgres", "postgres", "123456"); Statement s = c.createStatement()) {
            for (String q : sql) s.execute(q);
        }
    }

    @DynamicPropertySource
    static void ownDatabase(DynamicPropertyRegistry r) throws Exception {
        admin("DROP DATABASE IF EXISTS " + DB + " WITH (FORCE)", "CREATE DATABASE " + DB);
        Path dir = Files.createTempDirectory("tr-market-health");
        r.add("spring.datasource.url", () -> HOST + DB);
        r.add("app.storage.data-dir", dir::toString);
        r.add("app.storage.backup-dir", () -> dir.resolve("backups").toString());
        r.add("app.security.key-dir", () -> dir.resolve("keys").toString());
    }

    @Autowired MockMvc mvc;
    @Autowired UserRepository users;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired ObjectMapper json;
    @Autowired PermissionService permissions;
    @Autowired MarketDataLoader loader;
    @Autowired IndexRegistryService registry;
    @Autowired LevelsService levels;
    @Autowired MarketUploadService uploads;
    @Autowired IndustryFetchService industryFetch;

    User superAdmin, admin, retail, student;
    HttpServer nse;
    final Map<String, int[]> served = new HashMap<>();

    @BeforeAll
    void setUp() throws Exception {
        jdbc.update("UPDATE users SET must_change_password=FALSE");
        superAdmin = users.findByEmail("superadmin@traderakshak.local").orElseThrow();
        admin = person("mh-admin", "admin", 1L);
        retail = person("mh-retail", "paid_subscriber", 1L);
        student = person("mh-student", "paid_subscriber", 2L);
        nse = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        nse.createContext("/", ex -> {
            String p = ex.getRequestURI().getPath();
            served.computeIfAbsent(p, k -> new int[1])[0]++;
            byte[] body;
            int status;
            if (p.equals("/")) { status = 200; body = "home".getBytes(); }
            else if (p.contains("05012005")) { status = 200; body = ("SYMBOL, SERIES, DATE1, PREV_CLOSE, OPEN_PRICE, HIGH_PRICE, LOW_PRICE, LAST_PRICE, CLOSE_PRICE, AVG_PRICE, TTL_TRD_QNTY, TURNOVER_LACS, NO_OF_TRADES, DELIV_QTY, DELIV_PER\n"
                + "AAA, EQ, 05-Jan-2005, 10, 10, 11, 9, 10.5, 10.5, 10.2, 1000, 0.1, 10, 500, 50.00\n"
                + "BBB, BE, 05-Jan-2005, 20, 20, 21, 19, 20.5, 20.5, 20.2, 2000, 0.4, 20, 2000, 100.00\n"
                + "CCC, N1, 05-Jan-2005, 1000, 1000, 1000, 1000, 1000, 1000, 1000, 1, 0.01, 1, -, -\n").getBytes(); }
            // Real rows of NSE's list of 22 Dec 2026, its DUMMY placeholder included.
            else if (p.equals("/totalmarket.csv")) { status = 200; body = REAL_LIST.getBytes(StandardCharsets.UTF_8); }
            else if (p.equals("/refused.csv")) { status = 403; body = "Forbidden".getBytes(); }
            else if (p.contains("06012005")) { status = 404; body = new byte[0]; }
            else if (p.contains("07012005")) { status = 403; body = "Forbidden".getBytes(); }
            else if (p.contains("10012005")) { status = 200; body = "<!DOCTYPE html><html><body>Please wait</body></html>".getBytes(); }
            else if (p.contains("11012005")) {
                try { Thread.sleep(30_000); } catch (InterruptedException ignored) {}
                status = 200; body = new byte[0];
            } else { status = 404; body = new byte[0]; }
            ex.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
            if (body.length > 0) ex.getResponseBody().write(body);
            ex.close();
        });
        nse.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
        nse.start();
        ReflectionTestUtils.setField(loader, "base", "http://127.0.0.1:" + nse.getAddress().getPort());
        ReflectionTestUtils.setField(loader, "minGapMs", 0L);
    }

    @AfterAll
    void tearDown() throws Exception {
        if (nse != null) nse.stop(0);
        admin("DROP DATABASE IF EXISTS " + DB + " WITH (FORCE)");
    }

    private User person(String name, String type, long institution) {
        return users.save(User.builder().trUserId("P-" + name).institutionId(institution).name(name).email(name + "@p.local")
            .password(encoder.encode("Correct#" + name)).role(type).userType(type).level("level_2").plan("Pro").segments("ALL")
            .status("active").createdAt("2026-12-22 10:00:00").updatedAt("2026-12-22 10:00:00").build());
    }

    private MockHttpServletResponse call(User who, String method, String path, String body) throws Exception {
        var req = request(HttpMethod.valueOf(method), path).contentType(MediaType.APPLICATION_JSON).content(body == null ? "{}" : body);
        if (who != null) req.with(user(who));
        return mvc.perform(req).andReturn().getResponse();
    }

    private JsonNode data(User who, String path) throws Exception {
        var res = call(who, "GET", path, null);
        assertEquals(200, res.getStatus(), who.getName() + " " + path + " " + res.getContentAsString(StandardCharsets.UTF_8));
        return json.readTree(res.getContentAsString(StandardCharsets.UTF_8)).path("data");
    }

    // ── Access ───────────────────────────────────────────────────────────────────────────────

    @Test
    void homeSectorsAndLevelsFollowTheMarketHealthPermission() throws Exception {
        for (User u : List.of(superAdmin, admin, retail, student)) {
            boolean may = permissions.can(u, "tracker.view");
            for (String p : List.of("/api/v1/health-score/current", "/api/v1/levels/instruments", "/api/v1/sectors/outlook"))
                assertEquals(may ? 200 : 403, call(u, "GET", p, null).getStatus(), u.getName() + " " + p);
            boolean outlook = may || permissions.can(u, "stock_upload.view");
            assertEquals(outlook ? 200 : 403, call(u, "GET", "/api/v1/sectors/stock-outlook?symbols=RELIANCE", null).getStatus(), u.getName());
        }
        assertTrue(permissions.can(superAdmin, "tracker.view") && permissions.can(admin, "tracker.view"));
        int out = call(null, "GET", "/api/v1/health-score/current", null).getStatus();
        assertTrue(out == 401 || out == 403, "signed-out is refused: " + out);
    }

    @Test
    void stockPicksNeedTheGrantEvenForAdmins() throws Exception {
        assertEquals(200, call(superAdmin, "GET", "/api/stock-picks", null).getStatus());
        assertEquals(403, call(admin, "GET", "/api/stock-picks", null).getStatus());
        assertEquals(403, call(retail, "GET", "/api/stock-picks", null).getStatus());
        assertEquals(403, call(retail, "GET", "/api/v1/sectors/strategy-fit", null).getStatus());
        // An Admin cannot hand it out, even holding permissions.edit.
        permissions.saveUser(superAdmin, admin, Map.of("permissions.edit", true));
        assertTrue(permissions.mayGrant(admin));
        Exception e = assertThrows(Exception.class, () -> permissions.saveUser(admin, retail, Map.of("stock_picks.view", true)));
        assertTrue(String.valueOf(e.getMessage()).contains("stock_picks.view"), e.getMessage());
        // The Super Admin can, and the grant opens it.
        permissions.saveUser(superAdmin, retail, Map.of("stock_picks.view", true));
        assertEquals(200, call(retail, "GET", "/api/stock-picks", null).getStatus());
        assertTrue(jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE action='USER_PERMISSIONS' AND target_id=?", Integer.class, retail.getId()) > 0,
            "the grant is in the audit log");
        permissions.saveUser(superAdmin, retail, Map.of());
        assertEquals(403, call(retail, "GET", "/api/stock-picks", null).getStatus());
    }

    @Test
    void marketDataIsForAdministrators() throws Exception {
        assertEquals(200, call(superAdmin, "GET", "/api/admin/market-data/coverage", null).getStatus());
        assertEquals(200, call(admin, "GET", "/api/admin/market-data/coverage", null).getStatus());
        assertEquals(403, call(retail, "GET", "/api/admin/market-data/coverage", null).getStatus());
        assertEquals(403, call(student, "POST", "/api/admin/sectors/recalculate", null).getStatus());
        assertEquals(403, call(retail, "PUT", "/api/admin/levels/instruments/NIFTY50/hidden", "{\"hidden\":true}").getStatus());
    }

    @Test
    void industriesComeFromNsesListAndKeepAnUploadedOne() throws Exception {
        String base = "http://127.0.0.1:" + nse.getAddress().getPort();
        String path = "/api/admin/uploads/industry-classification/fetch";
        LocalDate from = LocalDate.of(2025, 4, 1);
        try {
            jdbc.update("DELETE FROM industry_classification");
            jdbc.update("INSERT INTO industry_classification(symbol,effective_from,industry,uploaded_by) VALUES ('RELIANCE',?,'Petroleum Products',?)", from, superAdmin.getId());
            assertEquals(403, call(retail, "POST", path, null).getStatus());

            industryFetch.listUrl = base + "/totalmarket.csv";
            assertEquals(200, call(superAdmin, "POST", path + "?onlyMissing=true&effectiveFrom=2025-04-01", null).getStatus());
            JsonNode st = finishedFetch(path);
            assertEquals("COMPLETED", st.path("outcome").asText(), st.toString());
            assertEquals(3, st.path("total").asInt());
            assertEquals(2, st.path("saved").asInt());
            assertEquals(List.of("360ONE|2025-04-01|Financial Services", "ABB|2025-04-01|Capital Goods", "RELIANCE|2025-04-01|Petroleum Products"),
                jdbc.queryForList("SELECT symbol||'|'||effective_from||'|'||industry FROM industry_classification ORDER BY symbol", String.class));

            industryFetch.listUrl = base + "/refused.csv";
            call(superAdmin, "POST", path + "?onlyMissing=false", null);
            st = finishedFetch(path);
            assertEquals("FAILED", st.path("outcome").asText());
            assertFalse(st.path("message").asText().isBlank());
            assertEquals(3, jdbc.queryForObject("SELECT count(*) FROM industry_classification", Integer.class));

            assertNotEquals(200, call(superAdmin, "POST", path + "?effectiveFrom=2999-01-01", null).getStatus());
        } finally {
            industryFetch.listUrl = IndustryFetchService.LIST_URL;
            jdbc.update("DELETE FROM industry_classification");
        }
    }

    private JsonNode finishedFetch(String path) throws Exception {
        for (int i = 0; i < 150; i++) {
            JsonNode st = data(superAdmin, path);
            if (!st.path("running").asBoolean()) return st;
            Thread.sleep(200);
        }
        return fail("the industry fetch did not finish");
    }

    @Test
    void actionLabelsOnlyForAdminsAndGrantedUsers() throws Exception {
        permissions.saveUser(superAdmin, retail, Map.of("tracker.view", true));
        jdbc.update("DELETE FROM sector_signal_daily");
        jdbc.update("INSERT INTO sector_signal_daily(trade_date,sector,liquid_stocks,strength,momentum,score_week,score_month,rank_week,rank_month,stage) "
            + "VALUES ('2026-12-18','Pharmaceuticals & Biotechnology',12,6.4,1.2,92.05,93.5,1,1,'LEADING')");
        JsonNode a = data(admin, "/api/v1/sectors/outlook").path("sectors").get(0);
        assertEquals("Confirmed (strongest: ranked 1-10)", a.path("action").asText());
        assertEquals(92, a.path("score_week_shown").asInt());
        assertEquals(94, a.path("score_month_shown").asInt());
        JsonNode r = data(retail, "/api/v1/sectors/outlook").path("sectors").get(0);
        assertTrue(r.path("action").isMissingNode(), "never sent to a user without the grant");
        assertEquals("Sector ahead of market, gaining", r.path("neutral").asText());
        permissions.saveUser(superAdmin, retail, Map.of("tracker.view", true, "sector_labels.view", true));
        assertFalse(data(retail, "/api/v1/sectors/outlook").path("sectors").get(0).path("action").isMissingNode());
        permissions.saveUser(superAdmin, retail, Map.of());
        jdbc.update("DELETE FROM sector_signal_daily");
    }

    // ── Stock Outlook ────────────────────────────────────────────────────────────────────────

    @Test
    void stockOutlookStates() throws Exception {
        permissions.saveUser(superAdmin, retail, Map.of("stock_upload.view", true));
        jdbc.update("DELETE FROM sector_signal_daily");
        jdbc.update("DELETE FROM industry_classification");
        JsonNode none = data(retail, "/api/v1/sectors/stock-outlook?symbols=AAA&date=2026-12-18");
        assertEquals("NO_RUN", none.path("status").asText());
        assertEquals("Not ranked", none.path("stocks").get(0).path("text").asText());

        jdbc.update("INSERT INTO sector_signal_daily(trade_date,sector,liquid_stocks,strength,momentum,score_week,score_month,rank_week,rank_month,stage) VALUES "
            + "('2026-12-17','Ind A',8,1,1,90,90,1,1,'LEADING'),('2026-12-17','Ind B',6,-1,-1,10,10,2,2,'LAGGING')");
        jdbc.update("INSERT INTO industry_classification(symbol,effective_from,industry,uploaded_by) VALUES ('AAA','2026-01-01','Ind A',1),('THIN','2026-01-01','Ind C',1)");
        JsonNode o = data(retail, "/api/v1/sectors/stock-outlook?symbols=AAA,THIN,NOIND&date=2026-12-18");
        assertEquals("2026-12-17", o.path("run_date").asText(), "tonight's run not finished: the previous one, and the header says so");
        assertTrue(o.path("previous_run").asBoolean());
        JsonNode aaa = o.path("stocks").get(0), thin = o.path("stocks").get(1), noind = o.path("stocks").get(2);
        assertEquals("Leading \u00b7 #1 of 2", aaa.path("text").asText());
        assertFalse(aaa.path("stock_counted").asBoolean(), "no traded value stored: stock not counted");
        assertTrue(aaa.path("action").isMissingNode());
        assertEquals("Not ranked", thin.path("text").asText());
        assertTrue(thin.path("reason").asText().contains("fewer than 5"));
        assertEquals("Not ranked", noind.path("text").asText());
        assertTrue(noind.path("reason").asText().contains("No NSE Industry"));
        jdbc.update("DELETE FROM sector_signal_daily");
        jdbc.update("DELETE FROM industry_classification");
        permissions.saveUser(superAdmin, retail, Map.of());
    }

    // ── Index registration and levels ────────────────────────────────────────────────────────

    @Test
    void newIndicesAreRegisteredOnceAndBondsHidden() {
        jdbc.update("DELETE FROM sr_levels"); jdbc.update("DELETE FROM index_registry");
        jdbc.update("DELETE FROM index_data WHERE source='MHIT'");
        LocalDate d = LocalDate.of(2026, 10, 1);
        for (int i = 0; i < 30; i++)
            for (String[] ix : new String[][]{{"MHITX", "Nifty Test Thematic"}, {"MHITG", "Nifty 10 yr Benchmark G-Sec"}})
                jdbc.update("INSERT INTO index_data(index_name,symbol,trade_date,open,high,low,close,source) VALUES (?,?,?,100,101,99,100,'MHIT')",
                    ix[1], ix[0], d.plusDays(i).toString());
        jdbc.update("INSERT INTO index_data(index_name,symbol,trade_date,open,high,low,close,source) VALUES ('Nifty Test Thematic','MHITX','2026-11-15',100,NULL,NULL,100,'MHIT')");
        assertTrue(registry.sync() >= 2);
        assertEquals(0, registry.sync(), "registered once");
        assertEquals("THEMATIC", jdbc.queryForObject("SELECT category FROM index_registry WHERE code='MHITX'", String.class));
        assertTrue(jdbc.queryForObject("SELECT hidden FROM index_registry WHERE code='MHITG'", Boolean.class));
        assertEquals("2026-10-01", jdbc.queryForObject("SELECT first_seen::text FROM index_registry WHERE code='MHITX'", String.class));
        Map<String, Object> l = levels.levels("MHITX");
        assertEquals(30, l.get("bars"), "the day with no high or low is skipped");
        assertEquals("TOO_FEW_BARS", l.get("status"), "under 60 days: no levels");
        jdbc.update("DELETE FROM index_data WHERE source='MHIT'");
    }

    /** No index had 250 days, so the pool stayed empty and every index said "not worked out yet" for ever. */
    @Test
    @SuppressWarnings("unchecked")
    void indicesUnderAYearArePooledAndLoadedHistoryIsCounted() {
        jdbc.update("DELETE FROM sr_levels"); jdbc.update("DELETE FROM sr_calibration"); jdbc.update("DELETE FROM index_registry");
        List<Map<String, Object>> kept = jdbc.queryForList("SELECT count(*) AS n FROM index_data WHERE source='MHIP'");
        assertEquals(0L, kept.get(0).get("n"));
        try {
            swing(0, 62);
            registry.sync();
            levels.runAll(true);
            assertEquals("TOO_LITTLE_HISTORY", levels.levels("MHIP0").get("status"), "62 days cannot test a level 30 times");
            swing(62, 200);
            levels.runAll(false);
            levels.runAll(true);   // what a backfill does
            Integer most = jdbc.queryForObject("SELECT max(tests) FROM sr_calibration WHERE scope='NSE_INDEX'", Integer.class);
            assertTrue(most != null && most >= 30, "six indices of 200 days fill the pool, was " + most);
            String st = (String) levels.levels("MHIP0").get("status");
            assertTrue(List.of("OK", "BELOW_STANDARD").contains(st), st);
            // When nothing reaches 70% the nearest levels are shown with their real rate, and none is stored.
            jdbc.update("DELETE FROM sr_levels");
            jdbc.update("UPDATE sr_calibration SET holds = tests / 2");
            Map<String, Object> weak = levels.levels("MHIP0");
            assertEquals("BELOW_STANDARD", weak.get("status"));
            List<Map<String, Object>> all = new ArrayList<>((List<Map<String, Object>>) weak.get("support"));
            all.addAll((List<Map<String, Object>>) weak.get("resistance"));
            assertFalse(all.isEmpty());
            for (Map<String, Object> x : all) {
                assertTrue(((Number) x.get("holdRate")).doubleValue() <= 0.5, "its real rate, not 70%");
                assertTrue(((Number) x.get("tests")).intValue() >= 30);
            }
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM sr_levels", Integer.class));
        } finally {
            jdbc.update("DELETE FROM sr_levels"); jdbc.update("DELETE FROM sr_calibration");
            jdbc.update("DELETE FROM index_data WHERE source='MHIP'"); jdbc.update("DELETE FROM index_registry WHERE code LIKE 'MHIP%'");
        }
    }

    /** Six indices moving between a floor and a ceiling, each on its own cycle. */
    private void swing(int from, int to) {
        LocalDate d = LocalDate.of(2026, 1, 1);
        for (int k = 0; k < 6; k++)
            for (int i = from; i < to; i++) {
                double c = 1000 + 50 * Math.sin(i * 2 * Math.PI / (22 + k));
                jdbc.update("INSERT INTO index_data(index_name,symbol,trade_date,open,high,low,close,source) VALUES (?,?,?,?,?,?,?,'MHIP')",
                    "Nifty Pool Test " + k, "MHIP" + k, d.plusDays(i).toString(), c, c + 5, c - 5, c);
            }
    }

    /** SIKA is not in NSE's list; adding it from a small file must not remove the companies already stored. */
    @Test
    void aSmallClassificationFileAddsAndNeverWipes() throws Exception {
        LocalDate from = LocalDate.of(2004, 1, 1);
        java.util.function.Function<String, byte[]> csv = x -> ("Symbol,ISIN,Company Name,Industry\n" + x).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        try {
            uploads.classification("nse.csv", csv.apply("RELIANCE,INE002A01018,Reliance Industries,Services\n"), from, superAdmin.getId());
            uploads.classification("more.csv", csv.apply("SIKA,INE438E01032,Sika Interplant Systems,Capital Goods\nPRISMOYO,INE561T01021,Oravel Stays,\n"), from, superAdmin.getId());
            uploads.classification("fix.csv", csv.apply("RELIANCE,INE002A01018,Reliance Industries,Oil Gas & Consumable Fuels\n"), from, superAdmin.getId());
            assertEquals(List.of("RELIANCE Oil Gas & Consumable Fuels", "SIKA Capital Goods"), jdbc.queryForList(
                "SELECT symbol || ' ' || industry FROM industry_classification WHERE effective_from=? ORDER BY 1", String.class, from));
        } finally { jdbc.update("DELETE FROM industry_classification WHERE effective_from=?", from); }
    }

    /** The downloaded format uploads back as Excel; another site's industry names are refused and change nothing. */
    @Test
    void theIndustryFormatUploadsBackAndForeignNamesAreRefused() throws Exception {
        LocalDate from = LocalDate.of(2004, 2, 1);
        try {
            byte[] format = uploads.classificationFormat();
            byte[] filled;
            try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(format)); var out = new java.io.ByteArrayOutputStream()) {
                var s = wb.getSheet("Industries");
                assertEquals("Industry", s.getRow(0).getCell(3).getStringCellValue());
                assertEquals(1, s.getDataValidations().size());
                assertEquals("Automobile and Auto Components", wb.getSheet("NSE industry names").getRow(1).getCell(0).getStringCellValue());
                var r = s.createRow(s.getLastRowNum() + 1);
                r.createCell(0).setCellValue("SIKA"); r.createCell(2).setCellValue("Sika Interplant, Systems"); r.createCell(3).setCellValue("capital goods");
                wb.write(out);
                filled = out.toByteArray();
            }
            uploads.classification("industry-format.xlsx", filled, from, superAdmin.getId());
            byte[] foreign = "Symbol,Description,Sector,Industry\nSIKA,Sika,Electronic technology,Aerospace & defense\nHDFCBANK,HDFC Bank,Finance,Major banks\n".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            var e = assertThrows(IllegalArgumentException.class, () -> uploads.classification("All stocks.csv", foreign, from, superAdmin.getId()));
            assertTrue(e.getMessage().contains("Major banks"), e.getMessage());
            assertEquals(List.of("SIKA Capital Goods Sika Interplant, Systems"), jdbc.queryForList(
                "SELECT symbol || ' ' || industry || ' ' || company_name FROM industry_classification WHERE effective_from=?", String.class, from));
        } finally { jdbc.update("DELETE FROM industry_classification WHERE effective_from=?", from); }
    }

    @Test
    void theDatabaseRefusesAWeakLevel() {
        jdbc.update("INSERT INTO index_registry(code,display_name) VALUES ('MHITW','W') ON CONFLICT DO NOTHING");
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update("INSERT INTO sr_levels(instrument,trade_date,side,rank,price,kind,hold_rate,tests,scope,calibration_version,close,atr) "
            + "VALUES ('MHITW','2026-12-18','SUPPORT',1,100,'SWING',0.69,40,'OWN','2026-12',101,2)"));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update("INSERT INTO sr_levels(instrument,trade_date,side,rank,price,kind,hold_rate,tests,scope,calibration_version,close,atr) "
            + "VALUES ('MHITW','2026-12-18','SUPPORT',1,100,'SWING',0.9,29,'OWN','2026-12',101,2)"));
    }

    // ── Loaders against a fake NSE ───────────────────────────────────────────────────────────

    @Test
    void deliveryFileLoadsOnlyEquitySeries() {
        var r = loader.loadDay("DELIVERY", LocalDate.of(2005, 1, 5), false);
        assertEquals("DONE", r.status(), r.message());
        assertEquals(2, r.rows(), "EQ and BE kept, N1 (debt) left out");
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM broker_delivery_volumes WHERE broker_name='nse' AND trade_date='2005-01-05'", Integer.class));
        assertEquals(40_000.0, jdbc.queryForObject("SELECT traded_value FROM broker_delivery_volumes WHERE broker_name='nse' AND symbol='BBB' AND trade_date='2005-01-05'", Double.class), 1e-6);
        assertTrue(served.keySet().stream().noneMatch(p -> p.contains("nseindia")));
        jdbc.update("DELETE FROM broker_delivery_volumes WHERE broker_name='nse' AND trade_date='2005-01-05'");
    }

    @Test
    void missingRefusedHtmlAndTimeoutAreReported() {
        assertEquals("NO_FILE", loader.loadDay("DELIVERY", LocalDate.of(2005, 1, 6), false).status());
        var refused = loader.loadDay("DELIVERY", LocalDate.of(2005, 1, 7), false);
        assertEquals("FAILED", refused.status());
        assertTrue(refused.message().contains("403"), refused.message());
        var html = loader.loadDay("DELIVERY", LocalDate.of(2005, 1, 10), false);
        assertEquals("FAILED", html.status());
        assertTrue(html.message().contains("web page"), html.message());
        var slow = loader.loadDay("DELIVERY", LocalDate.of(2005, 1, 11), false);
        assertEquals("FAILED", slow.status(), "a timeout is a failure, retried later");
        assertEquals("SKIPPED", loader.loadDay("DELIVERY", LocalDate.of(2005, 1, 8), false).status(), "Saturday");
    }

    @Test
    void urlsFollowTheFormatCutOver() {
        assertTrue(loader.urls("FO_BHAVCOPY", LocalDate.of(2024, 7, 8)).get(0).endsWith("/content/fo/BhavCopy_NSE_FO_0_0_0_20240708_F_0000.csv.zip"));
        assertTrue(loader.urls("FO_BHAVCOPY", LocalDate.of(2024, 7, 5)).get(0).endsWith("/content/historical/DERIVATIVES/2024/JUL/fo05JUL2024bhav.csv.zip"));
        assertTrue(loader.urls("INDEX_CLOSE", LocalDate.of(2026, 12, 18)).get(0).endsWith("/content/indices/ind_close_all_18122026.csv"));
        assertTrue(loader.urls("PARTICIPANT_OI", LocalDate.of(2026, 12, 18)).get(0).endsWith("/content/nsccl/fao_participant_oi_18122026.csv"));
        assertTrue(loader.urls("DELIVERY", LocalDate.of(2026, 12, 18)).get(0).endsWith("/products/content/sec_bhavdata_full_18122026.csv"));
    }
}
