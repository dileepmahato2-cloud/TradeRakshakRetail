import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationState;
import org.flywaydb.core.api.output.MigrateResult;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

/**
 * Applies this build's migrations to a COPY of a database and says exactly what happened.
 *
 * <p>Run as a single source file - no build step, no new dependency. Its classpath is the three
 * jars the fat jar already carries (flyway-core, flyway-database-postgresql, the PostgreSQL
 * driver), unpacked by REHEARSE-MIGRATION.ps1. Nothing here is part of the application.
 *
 * <p><b>It drives Flyway only.</b> It does not start Spring, so no scheduled job, no broker call
 * and no Telegram post can happen while a copy of real data is open - which is the whole reason
 * this is not simply "boot the jar against the copy".
 *
 * <p>The settings below are PRODUCTION'S, not the laptop's. The difference that matters is
 * baselineOnMigrate: the development default is true, which against a populated database with no
 * history stamps whatever it finds as the baseline and marks every earlier migration as skipped.
 * Production sets it false so Flyway stops and says so. Rehearsing with the laptop's value would
 * rehearse a different thing from the one being deployed.
 *
 *   java -cp "<libs>/*" Rehearse.java <jdbcUrl> <user> <password> <migrationsDir>
 *
 * Exit: 0 everything applied, 2 Flyway refused or a migration failed, 3 could not connect,
 * 4 arguments wrong.
 */
public final class Rehearse {

    public static void main(String[] args) {
        if (args.length < 4) {
            System.err.println("usage: Rehearse <jdbcUrl> <user> <password> <migrationsDir>");
            System.exit(4);
        }
        String url = args[0], user = args[1], pass = args[2], dir = args[3];

        String before = versionOf(url, user, pass);
        if (before == null) System.exit(3);
        System.out.println("START_VERSION=" + before);

        Flyway flyway;
        try {
            flyway = Flyway.configure()
                .dataSource(url, user, pass)
                .locations("filesystem:" + dir)
                .baselineOnMigrate(false)      // production's value; see the note above
                .validateOnMigrate(true)
                .outOfOrder(true)              // lets a database already past V62 apply it late
                .cleanDisabled(true)           // `clean` drops every object; never from here
                .load();
        } catch (Exception e) {
            System.err.println("FLYWAY_CONFIG_FAILED=" + e.getMessage());
            System.exit(2);
            return;
        }

        // What Flyway thinks is outstanding, before touching anything.
        int pending = 0;
        try {
            for (MigrationInfo i : flyway.info().pending()) {
                System.out.println("PENDING=" + i.getVersion() + "|" + i.getDescription());
                pending++;
            }
        } catch (Exception e) {
            // validate() is what usually objects here, and its message is the useful part.
            System.err.println("FLYWAY_REFUSED=" + firstLine(e));
            System.exit(2);
        }
        System.out.println("PENDING_COUNT=" + pending);

        long started = System.currentTimeMillis();
        try {
            MigrateResult r = flyway.migrate();
            for (var m : r.migrations) System.out.println("APPLIED=" + m.version + "|" + m.description);
            System.out.println("APPLIED_COUNT=" + r.migrationsExecuted);
            System.out.println("TARGET_VERSION=" + (r.targetSchemaVersion == null ? "(none)" : r.targetSchemaVersion));
        } catch (Exception e) {
            System.err.println("MIGRATION_FAILED=" + firstLine(e));
            // The history row tells you which one and how far it got.
            report(url, user, pass);
            System.exit(2);
            return;
        }
        System.out.println("ELAPSED_SECONDS=" + (System.currentTimeMillis() - started) / 1000);

        report(url, user, pass);

        // A row left behind as not successful means a migration died part-way; Flyway will refuse
        // to start next time until it is repaired, so this must not be reported as a clean run.
        int failed = count(url, user, pass, "SELECT count(*) FROM flyway_schema_history WHERE success = false");
        System.out.println("FAILED_ROWS=" + failed);
        if (failed > 0) System.exit(2);

        for (MigrationInfo i : flyway.info().all()) {
            if (i.getState() == MigrationState.PENDING || i.getState() == MigrationState.IGNORED) {
                System.out.println("STILL_OUTSTANDING=" + i.getVersion() + "|" + i.getState());
            }
        }
        System.out.println("END_VERSION=" + versionOf(url, user, pass));
        System.out.println("OK");
    }

    /** The version the history table ends at, or "(empty)" when there is no history yet. */
    private static String versionOf(String url, String user, String pass) {
        try (Connection c = DriverManager.getConnection(url, user, pass);
             Statement st = c.createStatement()) {
            try (ResultSet rs = st.executeQuery(
                    "SELECT version FROM flyway_schema_history WHERE success = true AND version IS NOT NULL "
                        + "ORDER BY installed_rank DESC LIMIT 1")) {
                return rs.next() ? rs.getString(1) : "(empty)";
            } catch (Exception noTable) {
                return "(no history table)";
            }
        } catch (Exception e) {
            System.err.println("CONNECT_FAILED=" + firstLine(e));
            return null;
        }
    }

    private static int count(String url, String user, String pass, String sql) {
        try (Connection c = DriverManager.getConnection(url, user, pass);
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : 0;
        } catch (Exception e) {
            return -1;
        }
    }

    /** A few numbers about what the copy now holds, so an empty success is visible as empty. */
    private static void report(String url, String user, String pass) {
        System.out.println("HISTORY_ROWS=" + count(url, user, pass, "SELECT count(*) FROM flyway_schema_history"));
        System.out.println("TABLES=" + count(url, user, pass,
            "SELECT count(*) FROM information_schema.tables WHERE table_schema = 'public'"));
        System.out.println("INDEXES=" + count(url, user, pass,
            "SELECT count(*) FROM pg_indexes WHERE schemaname = 'public'"));
        System.out.println("USERS=" + count(url, user, pass, "SELECT count(*) FROM users"));
        System.out.println("CANDLES=" + count(url, user, pass, "SELECT count(*) FROM broker_market_candles"));
        System.out.println("MENU_ITEMS=" + count(url, user, pass, "SELECT count(*) FROM acl_menu_items"));
    }

    private static String firstLine(Exception e) {
        String m = e.getMessage() == null ? e.toString() : e.getMessage();
        // Flyway's messages run to several paragraphs; the first two lines carry the cause.
        String[] lines = m.split("\\R");
        return lines.length > 1 ? lines[0] + " / " + lines[1] : lines[0];
    }

    private Rehearse() {}
}
