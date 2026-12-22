package com.traderakshak.service;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Checks the feature switch against the REAL database table, not against values written here.
 *
 * <p>Why this exists. The check used to run {@code SELECT *} and read the result by position, so it
 * depended on the physical column order of {@code feature_configs}. That order had moved:
 * {@code feature_group} sits fourth, where the check expected {@code is_enabled}. Nothing failed,
 * because the table had never held a row and a missing row returns "allowed" before any of those
 * reads. The first row ever stored broke every feature check and with it the menu, which every
 * screen hangs off.
 *
 * <p>A test that writes its own columns could not have caught that: it would only prove two copies
 * of the same wrong belief agree. These assertions read the live table's own column list and types.
 *
 * <p>The database is reached through the environment, so no password is written here. Where the
 * environment names no database the test is skipped rather than passed - a skip says "not checked",
 * which is honest; a pass would not be.
 */
class FeatureConfigSchemaTest {

    private static final String TABLE = "feature_configs";

    @Test
    @DisplayName("every column the check names exists in the real table")
    void thePositionsNameRealColumns() throws Exception {
        try (Connection c = connect()) {
            Map<String, String> actual = columnTypes(c);
            assertFalse(actual.isEmpty(), TABLE + " does not exist in this database; has the migration run?");
            List<String> missing = new ArrayList<>();
            for (String wanted : FeatureConfigService.columns())
                if (!actual.containsKey(wanted)) missing.add(wanted);
            assertTrue(missing.isEmpty(),
                "the check reads " + missing + ", which the real " + TABLE + " does not have. "
              + "Its columns are " + actual.keySet());
        }
    }

    @Test
    @DisplayName("the columns read as numbers really are whole numbers in the table")
    void theNumericReadsLandOnIntegerColumns() throws Exception {
        // Reading a text column as a number is exactly what threw and took the menu with it.
        try (Connection c = connect()) {
            Map<String, String> types = columnTypes(c);
            Assumptions.assumeFalse(types.isEmpty(), TABLE + " is not in this database");
            for (int i : new int[] { FeatureConfigService.C_ENABLED,
                                     FeatureConfigService.C_SCHEDULED,
                                     FeatureConfigService.C_HTTP_STATUS }) {
                String col = FeatureConfigService.columnAt(i);
                String type = types.get(col);
                assertNotNull(type, "'" + col + "' is missing from the real " + TABLE);
                assertTrue(type.contains("int") || type.contains("numeric") || type.contains("smallint"),
                    "'" + col + "' is read as a number but the table stores it as " + type
                  + " - reading it would throw and take the menu with it");
            }
        }
    }

    @Test
    @DisplayName("the columns read as text are not stored as something else")
    void theTextReadsLandOnTextColumns() throws Exception {
        try (Connection c = connect()) {
            Map<String, String> types = columnTypes(c);
            Assumptions.assumeFalse(types.isEmpty(), TABLE + " is not in this database");
            for (int i : new int[] { FeatureConfigService.C_KEY, FeatureConfigService.C_NAME,
                                     FeatureConfigService.C_START, FeatureConfigService.C_END,
                                     FeatureConfigService.C_DAYS, FeatureConfigService.C_TZ,
                                     FeatureConfigService.C_MESSAGE, FeatureConfigService.C_MIN_PLAN,
                                     FeatureConfigService.C_ROLES }) {
                String col = FeatureConfigService.columnAt(i);
                String type = types.get(col);
                assertNotNull(type, "'" + col + "' is missing from the real " + TABLE);
                assertTrue(type.contains("char") || type.contains("text"),
                    "'" + col + "' is read as text but the table stores it as " + type);
            }
        }
    }

    @Test
    @DisplayName("the query the check runs actually runs on this database")
    void theRealQueryRunsAndReturnsTheColumnsAsked() throws Exception {
        try (Connection c = connect()) {
            Map<String, String> types = columnTypes(c);
            Assumptions.assumeFalse(types.isEmpty(), TABLE + " is not in this database");

            // The same column list the service selects, run against the real table. If a column were
            // renamed or dropped this fails here rather than in front of someone with no menu.
            String cols = String.join(", ", FeatureConfigService.columns());
            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT " + cols + " FROM " + TABLE)) {
                assertEquals(FeatureConfigService.columns().length, rs.getMetaData().getColumnCount());

                int rows = 0;
                while (rs.next()) {
                    rows++;
                    // These are the reads that threw. Pulling them as numbers here is the check.
                    rs.getObject(FeatureConfigService.C_ENABLED + 1);
                    assertDoesNotThrow(() -> rs.getInt(FeatureConfigService.C_ENABLED + 1),
                        "is_enabled could not be read as a number");
                    assertDoesNotThrow(() -> rs.getInt(FeatureConfigService.C_SCHEDULED + 1),
                        "schedule_restricted could not be read as a number");
                    assertDoesNotThrow(() -> rs.getInt(FeatureConfigService.C_HTTP_STATUS + 1),
                        "http_status could not be read as a number");
                }
                // An empty table proves nothing: a missing row returns "allowed" before those reads.
                // That emptiness is precisely why the fault went unseen, so it is reported, not passed.
                assertTrue(rows > 0,
                    TABLE + " holds no rows, so this check proves nothing about reading one. "
                  + "The fault it guards against only appeared once a row existed.");
            }
        }
    }

    // ───────────────────────────────────────────────────────── the real database

    /**
     * The database this build is meant to run against, taken from the environment so that no
     * password is written down here. Skipped, never passed, when the environment names none.
     */
    private static Connection connect() throws Exception {
        String url  = System.getenv("DATABASE_URL");
        String user = System.getenv("POSTGRES_USER");
        String pass = System.getenv("POSTGRES_PASSWORD");
        Assumptions.assumeTrue(url != null && !url.isBlank(),
            "No DATABASE_URL in the environment, so the real schema was not checked. "
          + "Set DATABASE_URL, POSTGRES_USER and POSTGRES_PASSWORD to run this.");
        try {
            return user == null ? DriverManager.getConnection(url)
                                : DriverManager.getConnection(url, user, pass);
        } catch (Exception e) {
            Assumptions.abort("Could not reach " + url.replaceAll("//[^@]*@", "//") 
                + " (" + e.getClass().getSimpleName() + "), so the real schema was not checked.");
            throw e;
        }
    }

    private static Map<String, String> columnTypes(Connection c) throws Exception {
        Map<String, String> out = new LinkedHashMap<>();
        try (var ps = c.prepareStatement(
            "SELECT column_name, data_type FROM information_schema.columns "
          + "WHERE table_name = ? ORDER BY ordinal_position")) {
            ps.setString(1, TABLE);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.put(rs.getString(1), rs.getString(2));
            }
        }
        return out;
    }
}
