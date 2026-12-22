package com.traderakshak.service.attention;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Findings reach attention_alert_result. Until 22 Dec 2026 the session date was sent as text to a DATE
 * column, PostgreSQL refused every insert, the refusal was logged as a WARN, and no reader was ever
 * alerted. Runs in a database of its own built from every migration, dropped and rebuilt each run.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@TestPropertySource(properties = {"spring.datasource.password=123456", "sync.enabled=false", "server.ssl.enabled=false",
    "volbreakout.entry930.enabled=false", "spring.flyway.enabled=true", "mh.daily.enabled=false"})
class AttentionResultWriteIT {
    private static final String DB = "traderakshak_attention_write_test";
    private static final String HOST = "jdbc:postgresql://localhost:5432/";

    @DynamicPropertySource
    static void ownDatabase(DynamicPropertyRegistry r) throws Exception {
        try (Connection c = DriverManager.getConnection(HOST + "postgres", "postgres", "123456"); Statement s = c.createStatement()) {
            s.execute("DROP DATABASE IF EXISTS " + DB + " WITH (FORCE)");
            s.execute("CREATE DATABASE " + DB);
        }
        Path dir = Files.createTempDirectory("tr-attention");
        r.add("spring.datasource.url", () -> HOST + DB);
        r.add("app.storage.data-dir", dir::toString);
        r.add("app.storage.backup-dir", () -> dir.resolve("backups").toString());
        r.add("app.security.key-dir", () -> dir.resolve("keys").toString());
    }

    @Autowired AttentionAlertService alerts;
    @Autowired JdbcTemplate jdbc;

    @Test
    void aFindingIsStoredAndARerunUpdatesItInsteadOfAddingASecond() {
        long user = jdbc.queryForObject("SELECT min(id) FROM users", Long.class);
        LocalDate session = LocalDate.of(2026, 12, 21);
        Object[] row = { user, "SEIL", "RETURN_TARGET_MISSED", 1, -9.75, "-9.75% over 22 sessions", java.sql.Date.valueOf(session), "WARNING", "CLEAN" };
        assertEquals(1, alerts.write(List.<Object[]>of(row)));
        row[4] = -10.0; row[5] = "-10.00% over 22 sessions";
        alerts.write(List.<Object[]>of(row));
        List<Map<String, Object>> stored = jdbc.queryForList("SELECT value_text, session_date::text AS d FROM attention_alert_result WHERE user_id=?", user);
        assertEquals(1, stored.size());
        assertEquals("-10.00% over 22 sessions", stored.get(0).get("value_text"));
        assertEquals("2026-12-21", stored.get(0).get("d"));
    }

    /** A stock below target on two days was listed twice; acknowledging the newer must not bring the older back. */
    @Test
    @SuppressWarnings("unchecked")
    void aReaderSeesOnlyTheNewestFindingOfAStock() {
        com.traderakshak.entity.User u = new com.traderakshak.entity.User();
        u.setId(jdbc.queryForObject("SELECT min(id) FROM users", Long.class));
        u.setRole(jdbc.queryForObject("SELECT role FROM users WHERE id=?", String.class, u.getId()));
        jdbc.update("DELETE FROM attention_alert_result WHERE user_id=?", u.getId());
        for (int day : new int[]{21, 22})
            alerts.write(List.<Object[]>of(new Object[]{ u.getId(), "FRACTAL", "RETURN_TARGET_MISSED", 1, -1.0 * day, "day " + day,
                java.sql.Date.valueOf(LocalDate.of(2026, 12, day)), "WARNING", "CLEAN" }));
        List<Map<String, Object>> items = (List<Map<String, Object>>) alerts.mine(u).get("items");
        assertEquals(1, items.size());
        assertEquals("day 22", items.get(0).get("value_text"));
        alerts.acknowledge(u, ((Number) items.get(0).get("id")).longValue());
        assertTrue(((List<?>) alerts.mine(u).get("items")).isEmpty());
        jdbc.update("DELETE FROM attention_alert_result WHERE user_id=?", u.getId());
    }
}
