package com.traderakshak.service.strategybuilder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.traderakshak.entity.User;
import com.traderakshak.repository.UserRepository;
import com.traderakshak.service.AppConfigService;
import com.traderakshak.service.DhanHistoricalBackfillService.DailyCandlesChangedEvent;
import com.traderakshak.service.MarketCalendarService;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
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
import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * The Strategy Builder end to end: real filter chain, real tables, the real engine in a Node process. In
 * a database of its own, with made-up candles, dropped afterwards. Needs Node 20 or newer on the PATH.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@TestPropertySource(properties = {"spring.datasource.password=123456", "sync.enabled=false", "server.ssl.enabled=false",
    "volbreakout.entry930.enabled=false", "spring.flyway.enabled=true"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class StrategyBuilderIT {

    private static final String DB = "traderakshak_sb_test", HOST = "jdbc:postgresql://localhost:5432/";
    private static final int DAYS = 300;

    private static void admin(String... sql) throws Exception {
        try (Connection c = DriverManager.getConnection(HOST + "postgres", "postgres", "123456"); Statement s = c.createStatement()) { for (String q : sql) s.execute(q); }
    }

    @DynamicPropertySource
    static void ownDatabase(DynamicPropertyRegistry r) throws Exception {
        admin("DROP DATABASE IF EXISTS " + DB + " WITH (FORCE)", "CREATE DATABASE " + DB);
        Path dir = Files.createTempDirectory("tr-sb");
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
    @Autowired AppConfigService settings;
    @Autowired MarketCalendarService calendar;
    @Autowired SbMarketData market;
    @Autowired SbPaper paper;
    @Autowired SbWorker worker;
    @Autowired com.traderakshak.security.PermissionService permissions;

    User asha, ravi;
    List<LocalDate> days;
    ObjectNode fixture;
    String strategy, run;

    @BeforeAll
    void set() throws Exception {
        jdbc.update("UPDATE users SET must_change_password=FALSE");
        asha = person("asha", "admin");
        ravi = person("ravi", "admin");
        fixture = (ObjectNode) json.readTree(Files.readString(Path.of("src/test/resources/strategy-builder/default.json")));

        LocalDate end = calendar.lastSettledTradingDay();
        days = new ArrayList<>(calendar.tradingDays(end.minusDays(DAYS * 2L), end));
        days = days.subList(days.size() - DAYS, days.size());
        List<Object[]> rows = new ArrayList<>();
        for (int s = 0; s < 14; s++) {
            String symbol = s == 12 ? "SPLITCO" : s == 13 ? "THINCO" : "TEST" + (char) ('A' + s);
            Random rnd = new Random(s);
            double close = 100 + 40 * s;
            for (int i = 0; i < DAYS; i++) {
                double f = s == 12 && i >= DAYS - 60 ? 5 : 1;                            // SPLITCO: one share became five
                double open = close * (1 + rnd.nextGaussian() * 0.004), next = close * (1 + 0.0006 + rnd.nextGaussian() * 0.016);
                if (s != 13 || i % 2 == 0) rows.add(new Object[]{symbol, days.get(i).toString(), days.get(i) + " 00:00:00", open / f,
                    Math.max(open, next) * 1.006 / f, Math.min(open, next) * 0.994 / f, next / f, (double) (100_000 + rnd.nextInt(90_000))});
                close = next;
            }
            jdbc.update("INSERT INTO stock_index_membership(symbol,index_key,index_name,is_active) VALUES (?,'NIFTY_50','NIFTY 50',1)", symbol);
        }
        jdbc.batchUpdate("INSERT INTO broker_market_candles(broker_name,exchange,exchange_segment,candle_mode,interval_key,broker_security_id,symbol,trade_date,candle_time,open,high,low,close,volume) "
            + "VALUES ('test','NSE','NSE_EQ','DAILY',0,?,?,?,?,?,?,?,?,?)", rows.stream().map(r -> { Object[] x = new Object[9]; x[0] = r[0]; System.arraycopy(r, 0, x, 1, 8); return x; }).toList());
        market.onDailyCandlesChanged(new DailyCandlesChangedEvent(1L, "completed"));
    }

    private User person(String name, String type) {
        return users.save(User.builder().trUserId("SB-" + name).institutionId(1L).name(name).email(name + "@sb.local").password(encoder.encode("Correct#" + name)).role(type).userType(type)
            .level("level_2").plan("Pro").segments("ALL").status("active").createdAt("2026-12-13 10:00:00").updatedAt("2026-12-13 10:00:00").build());
    }

    private MockHttpServletResponse call(User who, String method, String path, Object body) throws Exception {
        return mvc.perform(request(HttpMethod.valueOf(method), "/api/sb" + path).with(user(who)).contentType(MediaType.APPLICATION_JSON)
            .content(body == null ? "" : json.writeValueAsString(body))).andReturn().getResponse();
    }

    private JsonNode ok(User who, String method, String path, Object body) throws Exception {
        var r = call(who, method, path, body);
        assertEquals(200, r.getStatus(), method + " " + path + " -> " + r.getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
        return json.readTree(r.getContentAsString(java.nio.charset.StandardCharsets.UTF_8)).path("data");
    }

    private JsonNode refused(int status, User who, String method, String path, Object body) throws Exception {
        var r = call(who, method, path, body);
        assertEquals(status, r.getStatus(), method + " " + path + " -> " + r.getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
        return json.readTree(r.getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    }

    private ObjectNode meta(String name) { ObjectNode m = json.createObjectNode().put("name", name).put("description", ""); m.putArray("tags").add("Swing"); return m; }

    private ObjectNode strategyBody(String name, JsonNode definition, boolean draft) {
        ObjectNode b = json.createObjectNode().put("asDraft", draft);
        b.set("meta", meta(name));
        b.set("definition", definition);
        return b;
    }

    private ObjectNode definition() { return fixture.get("definition").deepCopy(); }
    private ObjectNode settings(String range) { return ((ObjectNode) fixture.get("settings").deepCopy()).put("range", range); }
    private ObjectNode runBody(String id, ObjectNode s) { ObjectNode b = json.createObjectNode().put("strategyId", id); b.set("settings", s); return b; }

    private JsonNode finished(User who, String path) throws Exception {
        for (int i = 0; i < 240; i++) {
            JsonNode x = ok(who, "GET", path, null);
            if (!Set.of("QUEUED", "RUNNING").contains(x.path("status").asText())) return x;
            Thread.sleep(250);
        }
        return fail("not finished: " + path);
    }

    // ── The switch ───────────────────────────────────────────────────────────

    @Test @Order(1)
    void switchedOffThereIsNothingHere() throws Exception {
        refused(404, asha, "GET", "/strategies", null);
        refused(404, asha, "POST", "/backtests", json.createObjectNode());
        settings.setValue("feature.strategy_builder_v2", "true", "FEATURE_TOGGLE", "BOOLEAN", 1L);
        settings.refreshCache();
        assertEquals(0, ok(asha, "GET", "/strategies", null).size());
    }

    @Test @Order(2)
    void theCatalogueAndTheConfigurationComeFromTheServer() throws Exception {
        assertTrue(ok(asha, "GET", "/catalog/indicators", null).size() > 35);
        JsonNode c = ok(asha, "GET", "/config", null);
        assertEquals(days.get(0).toString(), c.path("data").path("start").asText());
        assertEquals(days.get(DAYS - 1).toString(), c.path("data").path("end").asText());
        assertEquals(2, c.path("limits").path("concurrentBacktests").asInt());
        for (JsonNode u : c.path("universes")) assertEquals(u.path("id").asText().equals("NIFTY50") ? 14 : 0, u.path("symbols").asInt());
        assertEquals("TESTC", ok(asha, "GET", "/data/symbols?q=testc", null).get(0).path("symbol").asText());
        assertEquals(0, ok(asha, "GET", "/data/symbols?q=%25", null).size(), "% is a character, not a wildcard");
    }

    // ── Strategies ───────────────────────────────────────────────────────────

    @Test @Order(3)
    void savingMakesVersionsOnlyWhenSomethingChanged() throws Exception {
        JsonNode s = ok(asha, "POST", "/strategies", strategyBody("Momentum one", definition(), false));
        strategy = s.path("id").asText();
        assertEquals("SAVED", s.path("status").asText());
        assertEquals(1, s.path("currentVersionNo").asInt());
        assertFalse(ok(asha, "PUT", "/strategies/" + strategy, strategyBody("Momentum one", definition(), false)).path("created").asBoolean());

        ObjectNode d = definition();
        ((ObjectNode) d.get("exit")).put("maxHoldBars", 7);
        JsonNode v2 = ok(asha, "PUT", "/strategies/" + strategy, strategyBody("Momentum one", d, false).put("changeNote", "seven days"));
        assertEquals(2, v2.path("version").path("versionNo").asInt());
        assertEquals(d, v2.path("version").path("definition"), "what was saved comes back unchanged");

        JsonNode both = ok(asha, "GET", "/strategies/" + strategy + "/versions?compare=v1,v2", null);
        assertEquals(2, both.size());
        JsonNode v3 = ok(asha, "POST", "/strategies/" + strategy + "/versions/" + both.get(1).path("id").asText() + "/restore", null);
        assertEquals(3, v3.path("versionNo").asInt());
        assertEquals(definition(), v3.path("definition"));
        assertTrue(ok(asha, "GET", "/strategies/" + strategy + "/tunables", null).path("tunables").size() > 3);
        assertTrue(ok(asha, "PUT", "/strategies/" + strategy + "/watched", Map.of("watched", true)).path("watched").asBoolean());

        // Duplicate: a new strategy with every condition of the current version; the original is untouched.
        JsonNode copy = ok(asha, "POST", "/strategies/" + strategy + "/duplicate", null);
        String copyId = copy.path("id").asText();
        assertNotEquals(strategy, copyId);
        assertEquals("Copy of Momentum one", copy.path("name").asText());
        JsonNode reopened = ok(asha, "GET", "/strategies/" + copyId, null);
        assertEquals(definition(), reopened.path("version").path("definition"), "the copy reopens with nothing lost");
        assertEquals(3, ok(asha, "GET", "/strategies/" + strategy, null).path("strategy").path("currentVersionNo").asInt());
        ok(asha, "PUT", "/strategies/" + copyId + "/archived", Map.of("archived", true));
        ok(asha, "DELETE", "/strategies/" + copyId, null);
    }

    @Test @Order(4)
    void aBadStrategySavesOnlyAsADraft() throws Exception {
        ObjectNode bad = definition();
        ((ObjectNode) bad.get("exit")).putNull("stopLoss").putNull("maxHoldBars");
        JsonNode no = refused(422, asha, "POST", "/strategies", strategyBody("No exit", bad, false));
        assertTrue(no.path("details").toString().contains("V05"));
        assertTrue(ok(asha, "POST", "/strategies/validate", strategyBody("No exit", bad, false)).toString().contains("V05"));
        JsonNode draft = ok(asha, "POST", "/strategies", strategyBody("No exit", bad, true));
        assertEquals("DRAFT", draft.path("status").asText());
        assertTrue(refused(409, asha, "POST", "/strategies", strategyBody("NO EXIT", definition(), false)).path("message").asText().contains("already have"));

        // Autosave takes a name that is not usable yet without losing the work.
        JsonNode auto = ok(asha, "PUT", "/strategies/" + draft.path("id").asText() + "/draft", strategyBody("Momentum one", definition(), true));
        assertEquals("No exit", auto.path("name").asText());
        assertEquals(definition(), auto.path("draft"));

        ObjectNode fno = definition();
        ((ObjectNode) fno.get("setup")).put("segment", "NSE_FO").put("universe", "FNO");
        assertTrue(refused(422, asha, "POST", "/strategies", strategyBody("Futures", fno, false)).path("details").toString().contains("V27"));
        refused(400, asha, "POST", "/strategies", Map.of("meta", meta("Nothing"), "definition", Map.of("a", 1)));
        ok(asha, "DELETE", "/strategies/" + draft.path("id").asText(), null);
        refused(404, asha, "GET", "/strategies/" + draft.path("id").asText(), null);
        refused(409, asha, "DELETE", "/strategies/" + strategy, null);
    }

    @Test @Order(5)
    void nobodyReachesAnotherPersonsStrategy() throws Exception {
        assertEquals(0, ok(ravi, "GET", "/strategies", null).size());
        ok(ravi, "POST", "/strategies", strategyBody("Momentum one", definition(), false));       // the same name is fine for someone else
        for (String p : List.of("", "/versions", "/tunables")) refused(404, ravi, "GET", "/strategies/" + strategy + p, null);
        refused(404, ravi, "PUT", "/strategies/" + strategy, strategyBody("Mine now", definition(), false));
        refused(404, ravi, "PUT", "/strategies/" + strategy + "/draft", strategyBody("Mine now", definition(), true));
        refused(404, ravi, "PUT", "/strategies/" + strategy + "/archived", Map.of("archived", true));
        refused(404, ravi, "POST", "/strategies/" + strategy + "/duplicate", null);
        refused(404, ravi, "POST", "/backtests", runBody(strategy, settings("3M")));
        refused(404, ravi, "DELETE", "/strategies/" + strategy, null);
        assertEquals("Momentum one", ok(asha, "GET", "/strategies/" + strategy, null).path("strategy").path("name").asText());
    }

    // ── Backtests on stored prices ───────────────────────────────────────────

    @Test @Order(6)
    void coverageLeavesOutThinStocksAndUnexplainedJumps() throws Exception {
        ObjectNode b = json.createObjectNode();
        b.set("definition", definition());
        b.set("settings", settings("6M"));
        JsonNode c = ok(asha, "POST", "/data/coverage", b);
        assertTrue(c.path("runnable").asBoolean(), c.toString());
        Map<String, Boolean> in = new HashMap<>();
        c.path("symbols").forEach(s -> in.put(s.path("symbol").asText(), s.path("included").asBoolean()));
        assertTrue(in.get("TESTA"));
        assertFalse(in.get("THINCO"), "half its candles are missing");
        assertFalse(in.get("SPLITCO"), "a 1:5 fall with no split on record");
        assertTrue(c.path("messages").toString().contains("V10") && c.path("messages").toString().contains("V28") && c.path("messages").toString().contains("V31"));

        // As traded, it is used and the report says what that can do.
        b.set("settings", settings("6M").put("adjusted", false));
        JsonNode raw = ok(asha, "POST", "/data/coverage", b);
        assertTrue(raw.path("messages").toString().contains("as traded"));

        // Once the split is recorded the earlier prices are divided by five, and the stock is back.
        jdbc.update("INSERT INTO broker_corporate_actions(broker_name,exchange,symbol,action_type,ex_date,ratio_text) VALUES ('manual','NSE','SPLITCO','Stock Split',?::date,'10:2')", days.get(DAYS - 60).toString());
        b.set("settings", settings("6M"));
        JsonNode after = ok(asha, "POST", "/data/coverage", b);
        assertFalse(after.path("messages").toString().contains("V28"), after.path("messages").toString());
        var series = market.load(List.of("SPLITCO"), days.get(0), days.get(DAYS - 1), true).get("SPLITCO");
        for (int i = 1; i < series.size(); i++) assertTrue(Math.abs(series.bar.get(i)[0] / series.bar.get(i - 1)[3] - 1) < 0.1, "no jump left on " + series.date.get(i));

        b.set("settings", settings("3Y"));
        JsonNode far = ok(asha, "POST", "/data/coverage", b);
        assertFalse(far.path("runnable").asBoolean());
        assertTrue(far.path("messages").toString().contains("Stored prices run from"));
    }

    @Test @Order(7)
    void aBacktestRunsOnTheServerAndRepeatsExactly() throws Exception {
        JsonNode queued = ok(asha, "POST", "/backtests", runBody(strategy, settings("6M")));
        assertTrue(Set.of("QUEUED", "RUNNING").contains(queued.path("status").asText()));
        run = queued.path("id").asText();
        JsonNode done = finished(asha, "/backtests/" + run);
        assertEquals("COMPLETED", done.path("status").asText(), done.path("error").asText());
        assertEquals(3, done.path("versionNo").asInt());
        JsonNode trades = done.path("trades");
        assertTrue(trades.size() > 5);
        assertEquals(trades.size(), done.path("metrics").path("trades").asInt());
        double net = 0;
        for (JsonNode t : trades) {
            net += t.path("netPnl").asDouble();
            assertTrue(t.path("signalTs").asLong() < t.path("entryTs").asLong(), "filled after the signal's candle");
            LocalDate entry = LocalDate.ofEpochDay(t.path("entryTs").asLong() / 86_400_000);
            assertTrue(days.contains(entry));
            Map<String, Object> bar = jdbc.queryForMap("SELECT high, low FROM broker_market_candles WHERE symbol=? AND trade_date=?", t.path("symbol").asText(), entry.toString());
            double scale = t.path("symbol").asText().equals("SPLITCO") && entry.isBefore(days.get(DAYS - 60)) ? 5 : 1, price = t.path("entryPrice").asDouble() * scale;
            assertTrue(price <= ((Number) bar.get("high")).doubleValue() * 1.002 && price >= ((Number) bar.get("low")).doubleValue() * 0.998, "bought at a price that traded that day");
        }
        assertEquals(done.path("metrics").path("netPnl").asDouble(), net, 0.5);

        String again = ok(asha, "POST", "/backtests", runBody(strategy, settings("6M"))).path("id").asText();
        JsonNode second = finished(asha, "/backtests/" + again);
        assertEquals(trades.toString(), second.path("trades").toString());
        assertEquals(done.path("snapshotId"), second.path("snapshotId"));
        assertEquals("BACKTESTED", ok(asha, "GET", "/strategies", null).get(0).path("status").asText());
    }

    @Test @Order(8)
    void theLedgerFiltersPagesAndDownloads() throws Exception {
        JsonNode all = ok(asha, "GET", "/backtests/" + run + "/trades?size=3", null);
        assertEquals(3, all.path("trades").size());
        JsonNode wins = ok(asha, "GET", "/backtests/" + run + "/trades?result=win&size=5000", null), losses = ok(asha, "GET", "/backtests/" + run + "/trades?result=loss&size=5000", null);
        assertEquals(all.path("total").asInt(), wins.path("total").asInt() + losses.path("total").asInt());
        wins.path("trades").forEach(t -> assertTrue(t.path("netPnl").asDouble() > 0));
        var csv = call(asha, "GET", "/backtests/" + run + "/trades?format=csv", null);
        assertTrue(csv.getContentType().startsWith("text/csv"));
        assertEquals(all.path("total").asInt() + 1, csv.getContentAsString().trim().split("\r\n").length);
        for (String p : List.of("", "/trades", "/trades?format=csv")) refused(404, ravi, "GET", "/backtests/" + run + p, null);
        refused(404, ravi, "POST", "/backtests/" + run + "/cancel", null);
        refused(404, ravi, "DELETE", "/backtests/" + run, null);
    }

    @Test @Order(9)
    void limitsHoldAndOldRunsGo() throws Exception {
        JsonNode bad = refused(422, asha, "POST", "/backtests", runBody(strategy, settings("6M").put("capital", 5)));
        assertTrue(bad.path("details").toString().contains("V20"));
        refused(422, asha, "POST", "/backtests", runBody(strategy, settings("5Y")));

        // Two waiting already: the third is refused. Held in the queue by hand, so nothing races.
        String version = ok(asha, "GET", "/strategies/" + strategy, null).path("version").path("id").asText();
        for (String id : List.of("RHELD1", "RHELD2")) jdbc.update("INSERT INTO backtest_run(id,user_id,strategy_version_id,settings_json,date_from,date_to,timeframe,data_source,data_snapshot_id,status,attempts) "
            + "VALUES (?,?,?,'{}','2026-01-01','2026-06-30','1D','t','t','RUNNING',1)", id, asha.getId(), version);
        assertTrue(refused(429, asha, "POST", "/backtests", runBody(strategy, settings("3M"))).path("message").asText().contains("at a time"));
        refused(409, asha, "DELETE", "/backtests/RHELD1", null);

        // A restart: one more try for a first attempt, and a clear end for a second.
        jdbc.update("UPDATE backtest_run SET attempts=2 WHERE id='RHELD2'");
        worker.recover();
        assertEquals("FAILED", jdbc.queryForObject("SELECT status FROM backtest_run WHERE id='RHELD2'", String.class));
        assertTrue(Set.of("QUEUED", "RUNNING", "FAILED").contains(jdbc.queryForObject("SELECT status FROM backtest_run WHERE id='RHELD1'", String.class)));
        jdbc.update("DELETE FROM backtest_run WHERE id LIKE 'RHELD%'");

        settings.setValue("sb.limit.stored_runs", "2", "STRATEGY_BUILDER", "INTEGER", 1L);
        settings.refreshCache();
        String last = ok(asha, "POST", "/backtests", runBody(strategy, settings("3M"))).path("id").asText();
        finished(asha, "/backtests/" + last);
        JsonNode kept = ok(asha, "GET", "/backtests", null);
        assertEquals(2, kept.size());
        refused(404, asha, "GET", "/backtests/" + run, null);
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM backtest_trade WHERE run_id=?", Integer.class, run));
        settings.setValue("sb.limit.stored_runs", "25", "STRATEGY_BUILDER", "INTEGER", 1L);
        settings.refreshCache();
        run = last;
    }

    // ── Optimisation ─────────────────────────────────────────────────────────

    private ObjectNode optimize(JsonNode key, double from, double to, double step) {
        ObjectNode b = runBody(strategy, settings("6M"));
        ObjectNode c = b.putObject("config").put("mode", "split").put("splitPct", 70).put("windows", 3).put("rankBy", "score").put("minTrades", 5);
        c.putArray("ranges").addObject().put("key", key.asText()).put("from", from).put("to", to).put("step", step);
        return b;
    }

    @Test @Order(10)
    void anOptimisationRunsAndOneCombinationBecomesANewStrategy() throws Exception {
        JsonNode key = json.getNodeFactory().textNode("exit.stopLoss.value");
        assertEquals("SB-422", refused(422, asha, "POST", "/optimizations", optimize(key, 5, 1, 1)).path("errorCode").asText());
        JsonNode started = ok(asha, "POST", "/optimizations", optimize(key, 1, 3, 1));
        String id = started.path("id").asText();
        assertEquals(1, started.path("tunables").size());
        JsonNode done = finished(asha, "/optimizations/" + id);
        assertEquals("COMPLETED", done.path("status").asText(), done.path("error").asText());
        assertEquals(3, done.path("result").path("combos").size());
        assertEquals(0, ok(asha, "GET", "/optimizations", null).get(0).path("result").path("combos").size(), "the list leaves the table out");

        JsonNode variant = ok(asha, "POST", "/optimizations/" + id + "/variants", Map.of("values", Map.of("exit.stopLoss.value", 3)));
        assertEquals("Momentum one – optimised", variant.path("name").asText());
        assertEquals(3, ok(asha, "GET", "/strategies/" + variant.path("id").asText(), null).path("version").path("definition").path("exit").path("stopLoss").path("value").asInt());
        assertEquals(2, ok(asha, "GET", "/strategies/" + strategy, null).path("version").path("definition").path("exit").path("stopLoss").path("value").asInt());
        refused(400, asha, "POST", "/optimizations/" + id + "/variants", Map.of("values", Map.of("exit.target.value", 3)));
        refused(404, ravi, "GET", "/optimizations/" + id, null);
        refused(404, ravi, "POST", "/optimizations/" + id + "/variants", Map.of("values", Map.of("exit.stopLoss.value", 3)));
        ok(asha, "DELETE", "/optimizations/" + id, null);
    }

    @Test @Order(11)
    void aRunningJobCanBeCancelled() throws Exception {
        String id = ok(asha, "POST", "/optimizations", optimize(json.getNodeFactory().textNode("exit.stopLoss.value"), 1, 13, 0.5)).path("id").asText();
        refused(429, asha, "POST", "/optimizations", optimize(json.getNodeFactory().textNode("exit.stopLoss.value"), 1, 3, 1));
        ok(asha, "POST", "/optimizations/" + id + "/cancel", null);
        String status = finished(asha, "/optimizations/" + id).path("status").asText();
        assertTrue(Set.of("CANCELLED", "COMPLETED").contains(status), status);       // it may have been quicker than the cancel
        JsonNode a = ok(asha, "GET", "/activity?since=2020-01-01T00:00:00Z", null);
        assertTrue(a.path("jobs").toString().contains(id) && a.path("runs").size() >= 2);
        assertEquals(0, ok(ravi, "GET", "/activity?since=2020-01-01T00:00:00Z", null).path("jobs").size());
    }

    // ── Paper trading ────────────────────────────────────────────────────────

    @Test @Order(12)
    void paperTradingFollowsNewCandlesAndStopsOnAStaleFeed() throws Exception {
        String version = ok(asha, "GET", "/strategies/" + strategy, null).path("version").path("id").asText();
        refused(404, ravi, "POST", "/paper/" + version + "/start", null);
        JsonNode s = ok(asha, "POST", "/paper/" + version + "/start", null);
        String id = s.path("id").asText();
        assertEquals("waiting", s.path("feed").path("state").asText());
        assertTrue(LocalDate.parse(s.path("startDate").asText()).isAfter(days.get(DAYS - 1)), "it starts with a session still to come");
        assertTrue(s.path("expectation").path("metrics").path("trades").asInt() > 0);
        assertEquals("PAPER", ok(asha, "GET", "/strategies/" + strategy, null).path("strategy").path("status").asText());
        refused(409, asha, "POST", "/paper/" + version + "/start", null);
        refused(409, asha, "PUT", "/strategies/" + strategy + "/archived", Map.of("archived", true));
        refused(404, ravi, "GET", "/paper/sessions/" + id, null);

        // As if it had been started 40 sessions ago and 40 candles had arrived since.
        LocalDate start = days.get(DAYS - 40);
        jdbc.update("UPDATE paper_session SET start_date=?, last_candle=? WHERE id=?", java.sql.Date.valueOf(start), days.get(DAYS - 41).atStartOfDay(), id);
        paper.advanceAll(() -> false);
        JsonNode now = ok(asha, "GET", "/paper/sessions/" + id, null);
        assertEquals("live", now.path("feed").path("state").asText(), now.path("feed").toString());
        assertEquals(40, now.path("candlesProcessed").asInt());
        assertEquals(40, now.path("equity").size());
        assertTrue(now.path("signals").size() > 0 && now.path("trades").size() > 0);
        now.path("trades").forEach(t -> assertNotEquals("END_OF_TEST", t.path("exitReason").asText(), "open positions stay open"));

        // The same candles again change nothing, and a recorded trade is never rewritten.
        String before = now.path("trades").toString();
        jdbc.update("UPDATE paper_session SET last_candle=? WHERE id=?", days.get(DAYS - 2).atStartOfDay(), id);
        paper.advanceAll(() -> false);
        assertEquals(before, ok(asha, "GET", "/paper/sessions/" + id, null).path("trades").toString());

        // Four sessions close and no candle comes.
        for (int i = 1; i <= 4; i++) jdbc.update("DELETE FROM broker_market_candles WHERE trade_date=?", days.get(DAYS - i).toString());
        market.onDailyCandlesChanged(new DailyCandlesChangedEvent(2L, "completed"));
        jdbc.update("UPDATE paper_session SET last_candle=? WHERE id=?", days.get(DAYS - 5).atStartOfDay(), id);
        paper.advanceAll(() -> false);
        JsonNode stale = ok(asha, "GET", "/paper/sessions/" + id, null);
        assertEquals("PAUSED", stale.path("status").asText());
        assertEquals("stale", stale.path("feed").path("state").asText());
        assertTrue(refused(409, asha, "POST", "/paper/sessions/" + id + "/resume", null).path("message").asText().contains("behind"));

        refused(409, asha, "DELETE", "/paper/sessions/" + id, null);
        assertEquals("STOPPED", ok(asha, "POST", "/paper/" + version + "/stop", null).path("status").asText());
        assertEquals("BACKTESTED", ok(asha, "GET", "/strategies/" + strategy, null).path("strategy").path("status").asText());
        assertEquals(1, ok(asha, "GET", "/paper/sessions", null).size());
        refused(404, ravi, "DELETE", "/paper/sessions/" + id, null);
        ok(asha, "DELETE", "/paper/sessions/" + id, null);
    }

    @Test @Order(13)
    void aStockThatJumpsDuringPaperTradingStopsThere() {
        var s = new SbMarketData.Series();
        for (int i = 0; i < 6; i++) { s.date.add(LocalDate.of(2026, 1, 5).plusDays(i)); double p = i < 4 ? 100 : 50; s.bar.add(new double[]{p, p, p, p, 10}); }
        SbMarketData.adjust(s, List.of(), true);
        Map<String, SbMarketData.Series> prices = new TreeMap<>(Map.of("X", s));
        assertEquals(List.of("X"), SbPaper.cutAtJumps(prices));
        assertEquals(4, prices.get("X").size());
    }

    // ── Without an engine, and without permission ────────────────────────────

    @Test @Order(14)
    void withoutNodeDraftsStillSave() throws Exception {
        settings.setValue("sb.engine.node_path", "no-such-program", "STRATEGY_BUILDER", "STRING", 1L);
        settings.refreshCache();
        try {
            assertTrue(refused(503, asha, "POST", "/strategies", strategyBody("Needs a check", definition(), false)).path("message").asText().contains("Node.js"));
            ok(asha, "POST", "/strategies", strategyBody("Only a draft", definition(), true));
        } finally {
            settings.setValue("sb.engine.node_path", "node", "STRATEGY_BUILDER", "STRING", 1L);
            settings.refreshCache();
        }
    }

    @Test @Order(15)
    void aLoginWithoutThePermissionIsRefused() throws Exception {
        User retail = person("retail", "paid_subscriber");
        if (permissions.me(retail).get("permissions").toString().contains("my_logic.view")) return;        // an administrator opened it to them
        assertEquals(403, call(retail, "GET", "/strategies", null).getStatus());
        assertEquals(403, call(retail, "POST", "/backtests", Map.of()).getStatus());
    }
}
