package com.traderakshak.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * What backups exist, how old they are, and whether that is good enough.
 *
 * <p>Read-only by design. This service lists and judges; it does not take backups and it
 * certainly does not restore. The reasons are specific to this installation rather than
 * generic caution:
 *
 * <ul>
 *   <li>Taking a backup already works and is already scheduled - {@code BACKUP-DATABASE.bat}
 *       runs every six hours and writes a verified {@code pg_dump -Fc} archive. Adding a second
 *       path that shells out from a web request would duplicate working machinery and put
 *       command execution behind an HTTP endpoint, on a system whose role-based permissions are
 *       not built yet.</li>
 *   <li>A restore overwrites the database. On a machine that has already lost its data twice,
 *       a button that does that is the most dangerous control in the entire Data Warehouse, and
 *       the brief says a production restore must never run without authorised confirmation. So
 *       the restore screen reports what is restorable and prints the exact commands; a person
 *       runs them. "Restore testing in an isolated environment" is served by
 *       {@code VERIFY-BACKUP.bat}, which restores into a throwaway database and drops it.</li>
 * </ul>
 *
 * <p>What this DOES add is the thing that was missing: an answer to "is there a recent backup,
 * and has anyone proved it restores". Two total data-loss events here happened with nobody
 * able to answer that.
 */
@Service
public class BackupCatalogueService {

    private static final Logger log = LoggerFactory.getLogger(BackupCatalogueService.class);

    /**
     * Where the restorable archives live - deliberately outside the application folder.
     * A backup stored inside the thing it protects is not a backup: on 2026-08-23 a reset
     * deleted the database directory and there was nothing anywhere else on the machine.
     */
    @Value("${backup.dump.dir:E:/TradeRakshak-Backups}")
    private String dumpDir;

    /** The in-app CSV export directory, which is a different thing and is reported separately. */
    @Value("${backup.export.dir:backups}")
    private String exportDir;

    /** The scheduled task runs every 6 hours, so anything older than a day has missed four. */
    @Value("${backup.max.age.hours:24}")
    private long maxAgeHours;

    /** Retention the backup script enforces. Reported so the screen does not have to guess. */
    @Value("${backup.keep.count:20}")
    private int keepCount;

    /**
     * A dump below this is too small to be a real database and is reported as suspect.
     * The script applies the same floor; repeating it here means the screen can flag an
     * archive that was written before the check existed.
     */
    private static final long MIN_CREDIBLE_DUMP_BYTES = 100_000L;

    // ═══════════════════════════════════════════════════════════════════════════
    //  Health judgement - pure, so it is testable without a filesystem
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * How healthy is the backup position?
     *
     * <p>CRITICAL when there is no backup at all, because that is the state both data-loss
     * events happened in. Age is measured against the schedule rather than an arbitrary feeling
     * about freshness: six-hourly backups mean a day-old newest archive has missed four runs,
     * which is a broken schedule and not merely a stale file.
     */
    static String healthFor(int dumpCount, Long newestAgeHours, long newestBytes,
                            long maxAgeHours) {
        if (dumpCount <= 0 || newestAgeHours == null) return "CRITICAL";
        if (newestBytes > 0 && newestBytes < MIN_CREDIBLE_DUMP_BYTES) {
            // An archive too small to be the database is worse than none, because it looks
            // like safety.
            return "CRITICAL";
        }
        if (newestAgeHours > maxAgeHours * 7) return "CRITICAL";
        if (newestAgeHours > maxAgeHours) return "WARNING";
        // A single backup is not a position: the one archive could itself be the bad one.
        if (dumpCount < 2) return "WARNING";
        return "HEALTHY";
    }

    /** Plain words for whoever reads the card, naming the next action rather than the state. */
    static String healthMessageFor(String health, int dumpCount, Long newestAgeHours,
                                   long maxAgeHours) {
        switch (health) {
            case "CRITICAL":
                if (dumpCount <= 0 || newestAgeHours == null) {
                    return "No restorable backup was found. Run BACKUP-DATABASE.bat now - this "
                         + "is the state both previous data-loss events happened in.";
                }
                if (newestAgeHours > maxAgeHours * 7) {
                    return "The newest backup is " + describeAge(newestAgeHours)
                         + " old. The six-hourly schedule has not run for a long time; check "
                         + "the TradeRakshak Database Backup task.";
                }
                return "The newest archive is too small to be a real database. Treat it as "
                     + "unusable and take a fresh backup.";
            case "WARNING":
                if (newestAgeHours != null && newestAgeHours > maxAgeHours) {
                    return "The newest backup is " + describeAge(newestAgeHours)
                         + " old, so the six-hourly schedule has missed runs. Check the "
                         + "scheduled task, then take a backup.";
                }
                return "Only one backup is held. One archive is not a position - if it turns "
                     + "out to be the bad one there is nothing behind it.";
            default:
                return dumpCount + " backups held, newest " + describeAge(newestAgeHours)
                     + " old. Prove one restores with VERIFY-BACKUP.bat.";
        }
    }

    static String describeAge(Long hours) {
        if (hours == null) return "unknown";
        if (hours < 1) return "under an hour";
        if (hours < 48) return hours + " hour" + (hours == 1 ? "" : "s");
        return (hours / 24) + " days";
    }

    // ═══════════════════════════════════════════════════════════════════════════
    //  Inventory
    // ═══════════════════════════════════════════════════════════════════════════

    /**
     * Every restorable archive, newest first, plus the in-app exports listed separately.
     *
     * <p>They are kept apart on purpose. The {@code .dump} files are {@code pg_dump -Fc}
     * archives and are the only thing proven to restore this database; the {@code .zip} files
     * in the application folder are CSV exports taken before destructive operations. Listing
     * them together would invite someone to reach for a CSV export in a recovery, which is not
     * what it is for.
     */
    public Map<String, Object> catalogue() {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> dumps = listFiles(dumpDir, ".dump");
        List<Map<String, Object>> exports = listFiles(exportDir, ".zip");

        Long newestAge = null;
        long newestBytes = 0;
        if (!dumps.isEmpty()) {
            Object ageObj = dumps.get(0).get("age_hours");
            if (ageObj instanceof Number n) newestAge = n.longValue();
            Object sizeObj = dumps.get(0).get("bytes");
            if (sizeObj instanceof Number n) newestBytes = n.longValue();
        }
        String health = healthFor(dumps.size(), newestAge, newestBytes, maxAgeHours);

        out.put("dump_dir", dumpDir);
        out.put("dump_dir_exists", Files.isDirectory(Path.of(dumpDir)));
        out.put("export_dir", exportDir);
        out.put("dumps", dumps);
        out.put("exports", exports);
        out.put("dump_count", dumps.size());
        out.put("export_count", exports.size());
        out.put("total_dump_bytes", dumps.stream()
            .mapToLong(m -> m.get("bytes") instanceof Number n ? n.longValue() : 0).sum());
        out.put("newest_age_hours", newestAge);
        out.put("health", health);
        out.put("health_message", healthMessageFor(health, dumps.size(), newestAge, maxAgeHours));
        out.put("retention_keep", keepCount);
        out.put("max_age_hours", maxAgeHours);
        // Stated rather than executed. The screen shows these so a person runs them knowingly.
        out.put("backup_command", "BACKUP-DATABASE.bat");
        out.put("verify_command", "VERIFY-BACKUP.bat");
        out.put("recovery_doc", "DATABASE-RECOVERY.md");
        return out;
    }

    /**
     * Files of one kind in one directory, newest first.
     *
     * <p>A missing or unreadable directory returns empty rather than throwing: the screen must
     * still render and say "no backups found", which is itself the most important thing it can
     * report. Throwing would produce a blank panel, and a blank backup screen is
     * indistinguishable from a healthy one.
     */
    private List<Map<String, Object>> listFiles(String dir, String suffix) {
        List<Map<String, Object>> out = new ArrayList<>();
        Path base = Path.of(dir);
        if (!Files.isDirectory(base)) return out;
        try (Stream<Path> files = Files.list(base)) {
            List<Path> matched = files
                .filter(Files::isRegularFile)
                .filter(f -> f.getFileName().toString().toLowerCase().endsWith(suffix))
                .sorted(Comparator.comparing(this::modifiedMillis).reversed())
                .toList();
            Instant now = Instant.now();
            for (Path f : matched) {
                Map<String, Object> m = new LinkedHashMap<>();
                long bytes = 0;
                try {
                    bytes = Files.size(f);
                } catch (IOException ignored) { /* reported as 0 below */ }
                long millis = modifiedMillis(f);
                long ageHours = millis <= 0 ? -1
                    : Duration.between(Instant.ofEpochMilli(millis), now).toHours();
                m.put("name", f.getFileName().toString());
                m.put("bytes", bytes);
                m.put("size_mb", Math.round(bytes / 1048576.0 * 10) / 10.0);
                m.put("modified", millis <= 0 ? null : Instant.ofEpochMilli(millis).toString());
                m.put("age_hours", ageHours < 0 ? null : ageHours);
                m.put("label", labelOf(f.getFileName().toString()));
                // Flagged, not hidden: an archive that cannot be a database still needs to be
                // visible so somebody deletes or investigates it.
                m.put("suspect_small", bytes > 0 && bytes < MIN_CREDIBLE_DUMP_BYTES);
                out.add(m);
            }
        } catch (IOException e) {
            log.warn("[Backup] Could not list {}: {}", dir, e.getMessage());
        }
        return out;
    }

    /**
     * The tag the backup script puts in the filename, which says WHY the backup was taken -
     * scheduled, premigration, verify, manual. Useful because a premigration archive is the
     * one to reach for when a migration went wrong.
     */
    static String labelOf(String fileName) {
        // traderakshak-<label>-<yyyyMMdd>-<HHmmss>.dump
        String n = fileName;
        int dot = n.lastIndexOf('.');
        if (dot > 0) n = n.substring(0, dot);
        String[] parts = n.split("-");
        // name, label, date, time -> the label is the second part when the shape matches
        if (parts.length >= 4) return parts[1];
        return "unknown";
    }

    private long modifiedMillis(Path f) {
        try {
            FileTime t = Files.getLastModifiedTime(f);
            return t.toMillis();
        } catch (IOException e) {
            return 0L;
        }
    }

    /**
     * What a restore would involve, as instructions rather than an action.
     *
     * <p>Every step is here, including the two that are easy to skip and expensive to skip:
     * verifying the chosen archive before trusting it, and renaming the damaged database aside
     * instead of restoring over it. Restoring over the live database destroys the only
     * remaining evidence if the archive turns out to be bad.
     */
    public Map<String, Object> restorePlan(String dumpName, String database) {
        String db = database == null || database.isBlank() ? "traderakshak" : database.trim();
        String file = dumpName == null || dumpName.isBlank() ? "<chosen>.dump" : dumpName.trim();
        String full = dumpDir + "/" + file;
        String stamp = java.time.LocalDate.now().toString().replace("-", "");

        List<Map<String, Object>> steps = new ArrayList<>();
        steps.add(step(1, "Stop the application",
            "STOP.bat",
            "Nothing may hold a connection: the rename in step 5 is refused while one does."));
        steps.add(step(2, "Prove the archive restores before trusting it",
            "VERIFY-BACKUP.bat \"" + full + "\"",
            "Restores it into a throwaway database and compares the contents. If this fails, "
          + "choose an older archive - do not continue."));
        steps.add(step(3, "Restore into a NEW database, not over the live one",
            "psql -U postgres -d postgres -c \"CREATE DATABASE " + db + "_new;\"\n"
          + "pg_restore -U postgres -d " + db + "_new -j 2 --no-owner --no-privileges \"" + full + "\"",
            "Working on a copy means a bad archive costs nothing."));
        steps.add(step(4, "Check the copy before trusting it",
            "psql -U postgres -d " + db + "_new -c \"SELECT count(*) FROM broker_market_candles;\"\n"
          + "psql -U postgres -d " + db + "_new -c \"SELECT max(installed_rank) FROM flyway_schema_history;\"",
            "Row counts and schema version should match what you expect of that date."));
        steps.add(step(5, "Swap the names - the damaged database is KEPT, not dropped",
            "psql -U postgres -d postgres -c \"ALTER DATABASE " + db + " RENAME TO "
          + db + "_broken_" + stamp + ";\"\n"
          + "psql -U postgres -d postgres -c \"ALTER DATABASE " + db + "_new RENAME TO " + db + ";\"",
            "Keeping the damaged copy is the difference between a recoverable mistake and a "
          + "second data-loss event."));
        steps.add(step(6, "Start and read the log",
            "START.bat",
            "Flyway applies anything newer than the archive's schema version."));
        steps.add(step(7, "Only once the application is confirmed healthy, drop the kept copy",
            "psql -U postgres -d postgres -c \"DROP DATABASE " + db + "_broken_" + stamp + ";\"",
            "Not before. This is the last thing, never the first."));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("archive", full);
        out.put("database", db);
        out.put("executed_here", false);
        out.put("why_not_executed",
            "A restore overwrites the database, and this installation has already lost its data "
          + "twice. The brief requires that a production restore never runs without authorised "
          + "confirmation, so these commands are printed for a person to run deliberately "
          + "rather than placed behind a button. Isolated restore TESTING is automated - that is "
          + "what VERIFY-BACKUP.bat does, and step 2 uses it.");
        out.put("do_not_hard_kill_postgres",
            "PostgreSQL runs here as an orphaned manual postmaster and the service is stopped. "
          + "Killing it has destroyed this database before. If a rename is refused, close the "
          + "connection that is holding it instead.");
        out.put("steps", steps);
        out.put("documentation", "DATABASE-RECOVERY.md");
        return out;
    }

    private static Map<String, Object> step(int n, String title, String command, String why) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("step", n);
        m.put("title", title);
        m.put("command", command);
        m.put("why", why);
        return m;
    }
}
