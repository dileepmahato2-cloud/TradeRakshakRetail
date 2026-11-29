package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static com.traderakshak.service.BackupCatalogueService.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The judgement that would have mattered during both data-loss events on this installation.
 *
 * <p>Neither loss happened because a backup failed. They happened because nobody could answer
 * "is there a recent backup, and has anyone proved it restores". So the one property these
 * tests defend is that an absent or implausible backup is reported as CRITICAL and never
 * softened - a backup screen that reads healthy when there is nothing to restore from is worse
 * than no screen at all, because it ends the enquiry.
 */
class BackupHealthTest {

    private static final long MAX_AGE = 24;   // the six-hourly schedule's tolerance

    @Test
    @DisplayName("no backups at all is CRITICAL - the state both losses happened in")
    void noBackupsIsCritical() {
        assertEquals("CRITICAL", healthFor(0, null, 0, MAX_AGE));
        assertEquals("CRITICAL", healthFor(0, 1L, 0, MAX_AGE));
    }

    @Test
    @DisplayName("an unknown age is CRITICAL, not optimistically treated as fresh")
    void unknownAgeIsCritical() {
        assertEquals("CRITICAL", healthFor(5, null, 90_000_000L, MAX_AGE),
            "if the age cannot be read, the position is unknown - and unknown is not healthy");
    }

    @Test
    @DisplayName("an archive too small to be a database is CRITICAL even when fresh")
    void tinyArchiveIsCritical() {
        assertEquals("CRITICAL", healthFor(20, 1L, 4_096L, MAX_AGE),
            "a 4 KB 'backup' of a 2 GB database looks like safety and is not");
    }

    @Test
    @DisplayName("a long-dead schedule is CRITICAL, not merely a warning")
    void veryStaleIsCritical() {
        // Seven days past tolerance: the six-hourly task has missed roughly 28 runs.
        assertEquals("CRITICAL", healthFor(20, MAX_AGE * 7 + 1, 90_000_000L, MAX_AGE));
    }

    @Test
    @DisplayName("a day-old newest archive is a WARNING - the schedule has missed runs")
    void staleIsWarning() {
        assertEquals("WARNING", healthFor(20, MAX_AGE + 1, 90_000_000L, MAX_AGE));
        assertEquals("WARNING", healthFor(20, 48L, 90_000_000L, MAX_AGE));
    }

    @Test
    @DisplayName("a single backup is a WARNING however fresh - one archive is not a position")
    void oneBackupIsWarning() {
        assertEquals("WARNING", healthFor(1, 0L, 90_000_000L, MAX_AGE),
            "if the only archive turns out to be the bad one there is nothing behind it");
    }

    @Test
    @DisplayName("several recent, credible archives are HEALTHY")
    void goodPositionIsHealthy() {
        assertEquals("HEALTHY", healthFor(20, 2L, 90_000_000L, MAX_AGE));
        assertEquals("HEALTHY", healthFor(2, MAX_AGE, 90_000_000L, MAX_AGE),
            "exactly at tolerance is still within it");
    }

    @Test
    @DisplayName("the health message names the next action, not just the state")
    void messagesAreActionable() {
        String none = healthMessageFor("CRITICAL", 0, null, MAX_AGE);
        assertTrue(none.contains("BACKUP-DATABASE.bat"), none);

        String stale = healthMessageFor("WARNING", 20, 36L, MAX_AGE);
        assertTrue(stale.contains("scheduled task"), stale);

        String single = healthMessageFor("WARNING", 1, 1L, MAX_AGE);
        assertTrue(single.contains("one archive is not a position")
                || single.contains("One archive is not a position"), single);

        String ok = healthMessageFor("HEALTHY", 20, 2L, MAX_AGE);
        assertTrue(ok.contains("VERIFY-BACKUP.bat"), ok);
    }

    @Test
    @DisplayName("age reads in human units rather than raw hours")
    void ageIsReadable() {
        assertEquals("under an hour", describeAge(0L));
        assertEquals("1 hour", describeAge(1L));
        assertEquals("30 hours", describeAge(30L));
        assertEquals("5 days", describeAge(120L));
        assertEquals("unknown", describeAge(null));
    }

    @Test
    @DisplayName("the filename's label is extracted, so a premigration archive is findable")
    void labelExtracted() {
        assertEquals("premigration",
            labelOf("traderakshak-premigration-20261128-021116.dump"));
        assertEquals("scheduled",
            labelOf("traderakshak-scheduled-20261127-121502.dump"));
        assertEquals("prephase6",
            labelOf("traderakshak-prephase6-20261129-154500.dump"));
    }

    @Test
    @DisplayName("an unexpected filename yields 'unknown' rather than throwing")
    void labelDegradesGracefully() {
        assertEquals("unknown", labelOf("something-else.dump"));
        assertEquals("unknown", labelOf("backup.dump"));
    }
}
