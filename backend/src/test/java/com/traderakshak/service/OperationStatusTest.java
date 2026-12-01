package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * L.23: processing completion and data availability are different claims.
 *
 * <p>"Every chunk was attempted" and "the data is here" were reported identically, so a run that
 * fetched nothing because the provider holds nothing looked the same as one that half-finished.
 * The specification is explicit that an operation must not be marked COMPLETED merely because
 * all chunks have been attempted.
 */
class OperationStatusTest {

    private static String status(long total, long done, long failed, long skipped, long saved) {
        return DataWarehouseOperationService.finalStatusFor(total, done, failed, skipped, saved);
    }

    @Test
    @DisplayName("nothing in scope is complete, not failed")
    void emptyScope() {
        assertEquals("COMPLETED", status(0, 0, 0, 0, 0));
    }

    @Test
    @DisplayName("everything done and stored is COMPLETED")
    void allDone() {
        assertEquals("COMPLETED", status(100, 100, 0, 0, 5000));
    }

    @Test
    @DisplayName("everything attempted, nothing stored, provider confirmed empty")
    void noDataAvailable() {
        assertEquals("NO_DATA_AVAILABLE", status(100, 0, 0, 100, 0),
            "this is an availability answer, not a processing failure, and retrying cannot help");
    }

    @Test
    @DisplayName("dealt with, some stored, failures left over")
    void partiallyUpdated() {
        assertEquals("PARTIALLY_UPDATED", status(100, 90, 4, 10, 3000),
            "the database moved but synchronisation did not finish");
    }

    @Test
    @DisplayName("work outstanding with explicit failures is retryable, and says so")
    void retryPending() {
        assertEquals("RETRY_PENDING", status(100, 40, 6, 0, 900),
            "buried in PARTIALLY_COMPLETED nobody would know a retry could succeed");
    }

    @Test
    @DisplayName("progress with units remaining and no failures")
    void partiallyCompleted() {
        assertEquals("PARTIALLY_COMPLETED", status(100, 40, 0, 0, 900));
    }

    @Test
    @DisplayName("in scope, nothing achieved")
    void failed() {
        assertEquals("FAILED", status(100, 0, 0, 0, 0));
    }

    @Test
    @DisplayName("a skipped unit is finished business, not outstanding work")
    void skippedCountsAsDealtWith() {
        // 70 fetched, 30 confirmed empty: the operation is done, not 70% done forever.
        assertEquals("COMPLETED", status(100, 70, 0, 30, 4000),
            "leaving skips in the remaining count invites a retry that cannot succeed");
    }

    @Test
    @DisplayName("the three-argument form still behaves for existing callers")
    void legacyOverload() {
        assertEquals("COMPLETED", DataWarehouseOperationService.finalStatusFor(10, 10, 0));
        assertEquals("FAILED", DataWarehouseOperationService.finalStatusFor(10, 0, 0));
    }
}
