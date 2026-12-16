package com.traderakshak.service;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** V94 up, its rules, down and up again, in a database of its own that is dropped at the end. */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class StrategyBuilderMigrationIT {

    private static final String HOST = "jdbc:postgresql://localhost:5432/", DB = "traderakshak_sb_migration_test";
    private static final List<String> TABLES = List.of("backtest_run", "backtest_trade", "optimization_job", "paper_session",
        "paper_trade", "strategy", "strategy_version");

    private JdbcTemplate jdbc;
    private Flyway flyway;
    private Map<String, String> before;

    private static JdbcTemplate on(String db) { return new JdbcTemplate(new DriverManagerDataSource(HOST + db, "postgres", "123456")); }

    private static void dropDb() { on("postgres").execute("DROP DATABASE IF EXISTS " + DB + " WITH (FORCE)"); }

    /** Every table with its columns, so "nothing else changed" can be checked by comparing. */
    private Map<String, String> shape() {
        Map<String, String> m = new TreeMap<>();
        jdbc.query("SELECT table_name, string_agg(column_name || ' ' || data_type || ' ' || is_nullable || ' ' || COALESCE(column_default, ''), ', ' ORDER BY ordinal_position) "
            + "FROM information_schema.columns WHERE table_schema='public' GROUP BY table_name", r -> { m.put(r.getString(1), r.getString(2)); });
        return m;
    }

    @BeforeAll
    void create() {
        dropDb();
        on("postgres").execute("CREATE DATABASE " + DB);
        jdbc = on(DB);
        var config = Flyway.configure().dataSource(HOST + DB, "postgres", "123456").locations("classpath:db/migration/postgresql").outOfOrder(true);
        config.target("88?").load().migrate();                                // "?": fine where V88 is not merged yet
        before = shape();
        flyway = config.target("94").load();
    }

    @AfterAll
    void drop() { dropDb(); }

    private void user(long id) { jdbc.update("INSERT INTO users(id,tr_user_id,email,name) VALUES (?,?,?,?) ON CONFLICT DO NOTHING", id, "SBT" + id, "sbt" + id + "@example.test", "T"); }
    private void strategy(String id, long user, String name) { jdbc.update("INSERT INTO strategy(id,user_id,name) VALUES (?,?,?)", id, user, name); }
    private void version(String id, String strategy, int no) {
        jdbc.update("INSERT INTO strategy_version(id,strategy_id,version_no,definition_json,meta_json) VALUES (?,?,?,'{\"b\":1,\"a\":2}','{}')", id, strategy, no);
    }
    private void run(String id, long user, String version) {
        jdbc.update("INSERT INTO backtest_run(id,user_id,strategy_version_id,settings_json,date_from,date_to,timeframe,data_source,data_snapshot_id) "
            + "VALUES (?,?,?,'{}','2026-01-01','2026-06-30','1D','t','t')", id, user, version);
    }
    private void refused(String what, org.junit.jupiter.api.function.Executable x) {
        assertThrows(org.springframework.dao.DataAccessException.class, x, what);
    }
    private long count(String table) { return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class); }

    @Test @Order(1)
    void upOnlyAdds() {
        flyway.migrate();
        Map<String, String> after = shape();
        assertTrue(after.keySet().containsAll(TABLES));
        after.keySet().removeAll(TABLES);
        assertEquals(before, after);
    }

    @Test @Order(2)
    void theTablesHoldTheirRules() {
        user(901); user(902);
        strategy("S1", 901, "Momentum"); version("V1", "S1", 1);
        jdbc.update("UPDATE strategy SET current_version_id='V1' WHERE id='S1'");

        refused("same name twice for one person", () -> strategy("S2", 901, "MOMENTUM"));
        strategy("S3", 902, "Momentum");                                     // someone else may
        jdbc.update("UPDATE strategy SET status='ARCHIVED' WHERE id='S1'");
        strategy("S4", 901, "Momentum");                                     // an archived one gives it up
        refused("bringing it back beside the new one", () -> jdbc.update("UPDATE strategy SET status='SAVED' WHERE id='S1'"));

        refused("changing a version", () -> jdbc.update("UPDATE strategy_version SET change_note='x' WHERE id='V1'"));
        assertEquals("{\"b\":1,\"a\":2}", jdbc.queryForObject("SELECT definition_json::text FROM strategy_version WHERE id='V1'", String.class));

        run("R1", 901, "V1");
        String trade = "INSERT INTO backtest_trade(run_id,trade_no,symbol,direction,signal_ts,entry_ts,entry_price,exit_ts,exit_price,qty,exit_reason,"
            + "holding_bars,holding_days,gross_pnl,charges,slippage,net_pnl,return_pct,entry_values_json,exit_values_json) "
            + "VALUES ('R1',?,'TCS','LONG',?::timestamp,'2026-02-03',100,'2026-02-09',110,5,'TARGET',4,6,50,1,1,48,9.6,'{}','{}')";
        jdbc.update(trade, 1, "2026-02-02");
        refused("a trade before its signal", () -> jdbc.update(trade, 2, "2026-02-04"));
        refused("two trades with one number", () -> jdbc.update(trade, 1, "2026-02-02"));

        String job = "INSERT INTO optimization_job(id,user_id,strategy_version_id,param_grid_json,split_json,settings_json,date_from,date_to,combinations,"
            + "data_source,data_snapshot_id) VALUES (?,?,'V1','[]','{}','{}','2026-01-01','2026-06-30',5,'t','t')";
        jdbc.update(job, "O1", 901);
        refused("a second optimisation while one is open", () -> jdbc.update(job, "O2", 901));
        jdbc.update(job, "O3", 902);
        jdbc.update("UPDATE optimization_job SET status='COMPLETED' WHERE id='O1'");
        jdbc.update(job, "O2", 901);

        String paper = "INSERT INTO paper_session(id,user_id,strategy_version_id,backtest_run_id,settings_json,symbols,feed_source,start_date) "
            + "VALUES (?,901,'V1','R1','{}','{TCS}','REPLAY','2026-06-01')";
        jdbc.update(paper, "P1");
        refused("one version paper traded twice at once", () -> jdbc.update(paper, "P2"));
        jdbc.update("UPDATE paper_session SET status='STOPPED' WHERE id='P1'");
        jdbc.update(paper, "P2");
    }

    @Test @Order(3)
    void deletingARunTakesItsTradesAndLeavesThePaperSession() {
        jdbc.update("DELETE FROM backtest_run WHERE id='R1'");
        assertEquals(0, count("backtest_trade"));
        assertEquals(2, count("paper_session"));
        assertNull(jdbc.queryForObject("SELECT backtest_run_id FROM paper_session WHERE id='P2'", String.class));
    }

    @Test @Order(4)
    void removingAPersonStillWorks() {
        assertEquals(1, jdbc.update("DELETE FROM users WHERE id=902"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM strategy WHERE user_id=902", Long.class));
    }

    @Test @Order(5)
    void downRefusesWhileStrategiesExistThenPutsEverythingBack() throws Exception {
        String down = Files.readString(Path.of("src/main/resources/db/rollback/postgresql/V94__strategy_builder_v2_down.sql"));
        refused("strategies would be lost", () -> jdbc.execute(down));
        jdbc.execute("SELECT 1");
        assertTrue(count("strategy") > 0, "a refused undo must change nothing");

        jdbc.execute("SET sb.delete_strategies = 'yes'; " + down);
        assertEquals(before, shape());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM pg_proc WHERE proname='strategy_version_is_final'", Long.class));

        flyway.migrate();
        assertTrue(shape().keySet().containsAll(TABLES));
        assertEquals(0, count("strategy"));
    }
}
