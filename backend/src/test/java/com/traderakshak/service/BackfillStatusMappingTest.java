package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static com.traderakshak.service.DataWarehouseOperationService.interruptionReasonFor;
import static com.traderakshak.service.DataWarehouseOperationService.mapBackfillStatus;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * How a Dhan backfill job's own state is reported in the Data Warehouse's vocabulary.
 *
 * <p>The backfill's {@code completed} means only "the loop reached the end". That is NOT the
 * same statement as "every record was fetched", and conflating the two is how a run with 400
 * failed symbols reads as finished, never gets a Fetch Remaining Data offer, and leaves a
 * permanent hole in the history that nobody is told about.
 *
 * <p>The second half covers the interruption reason, which is derived from the job's message
 * because the backfill has no reason column of its own. The risk there is the opposite one:
 * stamping an interruption onto a job that ended perfectly well.
 */
class BackfillStatusMappingTest {

    // ───────────────────────── status mapping ─────────────────────────

    @Test
    @DisplayName("completed with zero failures and everything processed is the only COMPLETED")
    void cleanRunIsCompleted() {
        assertEquals("COMPLETED", mapBackfillStatus("completed", 3136, 0, 3136, 3136, "done"));
        // Totals not known (0) - nothing contradicts completion, so it stands.
        assertEquals("COMPLETED", mapBackfillStatus("completed", 10, 0, 0, 0, "done"));
    }

    @Test
    @DisplayName("completed WITH failures is partial, so the failures stay retryable")
    void completedWithFailuresIsPartial() {
        assertEquals("PARTIALLY_COMPLETED", mapBackfillStatus("completed", 2700, 436, 3136, 3136, "done"),
            "436 symbols failed - this must not read as finished");
        assertEquals("PARTIALLY_COMPLETED", mapBackfillStatus("completed", 3135, 1, 3136, 3136, "done"),
            "a single failure is still outstanding work");
    }

    @Test
    @DisplayName("completed but short of the instrument count is partial")
    void completedShortOfScopeIsPartial() {
        assertEquals("PARTIALLY_COMPLETED", mapBackfillStatus("completed", 800, 0, 800, 3136, "done"),
            "the loop ended having processed 800 of 3,136 - the rest was never reached");
    }

    @Test
    @DisplayName("a failure after partial progress is resumable, not a total loss")
    void failedWithProgressIsPartial() {
        assertEquals("PARTIALLY_COMPLETED", mapBackfillStatus("failed", 797, 0, 797, 3136, "boom"),
            "797 instruments were saved before it died; that work is intact and the rest resumes");
    }

    @Test
    @DisplayName("a failure with nothing achieved is FAILED")
    void failedWithNoProgressIsFailed() {
        assertEquals("FAILED", mapBackfillStatus("failed", 0, 0, 0, 3136, "boom"));
    }

    @Test
    @DisplayName("a user stop is CANCELLED, never FAILED - it is not a fault")
    void stoppedIsCancelled() {
        assertEquals("CANCELLED", mapBackfillStatus("stopped", 500, 0, 500, 3136, "Stopped by user."));
    }

    @Test
    @DisplayName("a restart recorded as 'stopped' is INTERRUPTED, not CANCELLED")
    void restartStopIsInterrupted() {
        // Real wording from jobs 19, 20 and 16 in this database. The backfill reuses 'stopped'
        // for its own restart recovery, and filing that under Cancelled blames the operator
        // for a crash and hides work that still needs finishing.
        String restart = "Stopped because the application restarted while this backfill was "
                       + "running. Press Resume to continue from the last completed batch.";
        assertEquals("INTERRUPTED", mapBackfillStatus("stopped", 2767, 0, 2976, 3222, restart));
        assertEquals("SERVER_RESTART", interruptionReasonFor("stopped", restart));
    }

    @Test
    @DisplayName("a genuine user stop is still CANCELLED")
    void userStopStaysCancelled() {
        assertEquals("CANCELLED", mapBackfillStatus("stopped", 10, 0, 10, 100, "Stopped by user."));
        assertEquals("CANCELLED", interruptionReasonFor("stopped", "Stopped by user."));
        // No message at all must not be guessed into a restart.
        assertEquals("CANCELLED", mapBackfillStatus("stopped", 10, 0, 10, 100, null));
        assertEquals("CANCELLED", interruptionReasonFor("stopped", null));
    }

    @Test
    @DisplayName("live states map to live states")
    void liveStates() {
        assertEquals("QUEUED", mapBackfillStatus("queued", 0, 0, 0, 0, ""));
        assertEquals("RUNNING", mapBackfillStatus("running", 10, 0, 10, 100, ""));
        assertEquals("RUNNING", mapBackfillStatus("stopping", 10, 0, 10, 100, ""),
            "a stop in flight still owns its work until it actually stops");
        // An unknown status must not be reported as finished - that would hide it from the
        // Active tab and from any recovery offer at the same time.
        assertEquals("RUNNING", mapBackfillStatus("something-new", 0, 0, 0, 0, ""));
        assertEquals("RUNNING", mapBackfillStatus(null, 0, 0, 0, 0, ""));
    }

    // ───────────────────────── interruption reason ─────────────────────────

    @Test
    @DisplayName("a healthy job is never stamped with an interruption reason")
    void healthyJobHasNoReason() {
        assertNull(interruptionReasonFor("completed", "Dhan historical backfill completed."));
        assertNull(interruptionReasonFor("running", "Processing batch 3/13."));
        assertNull(interruptionReasonFor("queued", ""));
    }

    @Test
    @DisplayName("a user stop reads as CANCELLED")
    void stoppedIsCancelledReason() {
        assertEquals("CANCELLED", interruptionReasonFor("stopped", "Stopped by user."));
    }

    @Test
    @DisplayName("the stale-job message is a restart, which is what actually killed it")
    void staleMessageIsServerRestart() {
        assertEquals("SERVER_RESTART", interruptionReasonFor("failed",
            "Dhan historical backfill marked failed because no progress was recorded for 20 minutes."));
    }

    @Test
    @DisplayName("a dead broker token is the provider being unavailable, not a network fault")
    void tokenFailureIsApiUnavailable() {
        assertEquals("API_UNAVAILABLE", interruptionReasonFor("failed",
            "Dhan broker token is expired or invalid. Please reconnect your Dhan broker token and retry."));
        assertEquals("API_UNAVAILABLE", interruptionReasonFor("failed", "DH-901 invalid_authentication"));
    }

    @Test
    @DisplayName("rate limit, timeout, network and database each keep their own reason")
    void causesAreDistinguished() {
        assertEquals("RATE_LIMIT", interruptionReasonFor("failed", "Too many requests - rate limit hit"));
        assertEquals("API_TIMEOUT", interruptionReasonFor("failed", "Read timed out contacting Dhan"));
        assertEquals("NETWORK", interruptionReasonFor("failed", "Connection reset by peer"));
        assertEquals("DB_FAILURE", interruptionReasonFor("failed", "SQL error saving candles"));
    }

    @Test
    @DisplayName("an unrecognised failure is UNKNOWN, not silently dropped")
    void unrecognisedFailureIsUnknown() {
        assertEquals("UNKNOWN", interruptionReasonFor("failed", "Something nobody has seen before"));
        assertEquals("UNKNOWN", interruptionReasonFor("failed", null));
    }

    @Test
    @DisplayName("rate limit is matched ahead of the generic connection wording")
    void mostSpecificCauseWins() {
        // A message can carry several hints. The specific one is the actionable one: being
        // told to wait is a different instruction from being told to check the network.
        assertEquals("RATE_LIMIT", interruptionReasonFor("failed",
            "API rate limit exceeded on connection to Dhan"));
    }
}
