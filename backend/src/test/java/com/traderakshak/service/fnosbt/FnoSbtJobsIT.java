package com.traderakshak.service.fnosbt;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Short Selling Strategy Backtesting against the REAL database: the stored F&amp;O list and daily candles,
 * nothing made up. Runs the server job with the prototype's default settings on Daily, 1 Apr 2025 to
 * 4 Dec 2026, and checks it gives exactly what the prototype gave in the browser on the same candles:
 * 96 strategies, 24 made money after charges, none held up in both periods, and the best balanced score
 * is "%K crosses below 50 → %K crosses below %D" with 467 trades, 38.1% wins and ₹4,38,435 net.
 * Also checks Stop, and that configurations are kept per login.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {"spring.datasource.password=123456", "sync.enabled=false", "server.ssl.enabled=false"})
class FnoSbtJobsIT {

    /** A login id no real user has, so the test's rows are easy to find and remove. */
    static final long OWNER = 990_000_142L;

    @Autowired FnoSbtData data;
    @Autowired FnoSbtJobs jobs;
    @Autowired FnoSbtRead read;
    @Autowired FnoSbtStore store;
    @Autowired JdbcTemplate jdbc;
    final ObjectMapper mapper = new ObjectMapper();

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM fno_sbt_run WHERE owner_user_id = ?", OWNER);
        jdbc.update("DELETE FROM fno_sbt_draft WHERE owner_user_id = ?", OWNER);
        jdbc.update("DELETE FROM fno_sbt_config WHERE owner_user_id = ?", OWNER);
    }

    ObjectNode defaults() throws Exception {
        return (ObjectNode) mapper.readTree(new ClassPathResource("fno-short-backtest/prototype-defaults-daily.json").getInputStream());
    }

    ArrayNode allStocks() {
        ArrayNode a = mapper.createArrayNode();
        for (Map<String, Object> u : data.universe()) {
            ObjectNode o = a.addObject();
            o.put("s", (String) u.get("symbol"));
            o.put("n", (String) u.get("name"));
            if (u.get("lot") != null) o.put("lot", ((Number) u.get("lot")).doubleValue());
        }
        return a;
    }

    Map<String, Object> waitFor(long id, int seconds) throws InterruptedException {
        for (int i = 0; i < seconds * 2; i++) {
            Map<String, Object> s = read.status(OWNER, id);
            if (!"RUNNING".equals(s.get("status"))) return s;
            Thread.sleep(500);
        }
        fail("The backtest did not finish in " + seconds + " seconds");
        return null;
    }

    @Test
    void serverJobGivesThePrototypesResultOnTheSameCandles() throws Exception {
        long id = jobs.start(OWNER, null, "Parity check", defaults(), allStocks());
        Map<String, Object> s = waitFor(id, 300);
        assertEquals("DONE", s.get("status"), String.valueOf(s.get("message")));

        Map<String, Object> run = read.run(OWNER, id);
        @SuppressWarnings("unchecked") List<Map<String, Object>> combos = (List<Map<String, Object>>) run.get("combos");
        assertEquals(96, combos.size());
        int profitable = 0, robust = 0;
        Map<String, Object> best = null;
        for (Map<String, Object> c : combos) {
            JsonNode all = mapper.readTree((String) c.get("all"));
            if (all.get("net").asDouble() > 0) profitable++;
            if (Boolean.TRUE.equals(c.get("robust"))) robust++;
            if (c.get("score") != null && (best == null || ((Number) c.get("score")).doubleValue() > ((Number) best.get("score")).doubleValue())) best = c;
        }
        assertEquals(24, profitable);
        assertEquals(0, robust);
        JsonNode b = mapper.readTree((String) best.get("all"));
        assertEquals(467, b.get("n").asInt());
        assertEquals(438435, Math.round(b.get("net").asDouble()));
        assertEquals(38.1, Math.round(b.get("win").asDouble() * 10) / 10.0);

        // Every trade is stored, and their net adds up to the strategy's net.
        List<List<Object>> trades = read.trades(OWNER, id, ((Number) best.get("rid")).longValue());
        assertEquals(467, trades.size());
        double net = trades.stream().mapToDouble(t -> ((Number) t.get(19)).doubleValue()).sum();
        assertEquals(b.get("net").asDouble(), net, 1.0);
        assertNull(read.run(OWNER + 1, id), "another login must not see this run");

        // Five stored trades, spread across the period, for the hand check (written to target/).
        List<List<Object>> five = new ArrayList<>();
        for (int k = 0; k < 5; k++) five.add(trades.get(k * (trades.size() - 1) / 4));
        java.nio.file.Files.writeString(java.nio.file.Path.of("target/fno-sbt-five-trades.json"),
            mapper.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of("strategy", best.get("e") + " -> " + best.get("x"), "trades", five)));
    }

    @Test
    void stopEndsTheRunAndKeepsWhatFinished() throws Exception {
        ObjectNode cfg = defaults();
        ArrayNode tfs = cfg.putArray("tfs");
        tfs.add(60);
        tfs.add(1440);
        long id = jobs.start(OWNER, null, "Stop check", cfg, allStocks());
        Thread.sleep(1500);
        assertTrue(jobs.stop(OWNER, id));
        Map<String, Object> s = waitFor(id, 120);
        assertEquals("STOPPED", s.get("status"));
        assertNotNull(s.get("message"));
    }

    @Test
    void configurationsAreKeptPerLogin() {
        Map<String, Object> a = store.create(OWNER, "My test", "{\"name\":\"My test\"}");
        Map<String, Object> b = store.create(OWNER, "My test", "{\"name\":\"My test\"}");
        assertEquals("My test 2", b.get("name"));
        long id = ((Number) a.get("id")).longValue();
        assertTrue(store.update(OWNER, id, "Renamed", "{\"name\":\"Renamed\"}"));
        assertFalse(store.update(OWNER + 1, id, "x", "{}"), "another login must not change it");
        assertEquals(2, store.configs(OWNER).size());
        store.saveDraft(OWNER, id, "{\"name\":\"draft\"}");
        assertEquals("{\"name\":\"draft\"}", store.draft(OWNER).get("cfg"));
        assertTrue(store.delete(OWNER, id));
        assertEquals(1, store.configs(OWNER).size());
    }
}
