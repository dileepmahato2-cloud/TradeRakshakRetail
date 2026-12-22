package com.traderakshak.service;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Task 7: a backfill reports updated, already complete, no data and failed separately.
 * A stock whose range was already complete used to be counted as saved, so a run that
 * downloaded nothing reported thousands of successes.
 */
class BackfillOutcomeCountsTest {

    @Test
    void theFourCountsAreReportedSeparately() {
        assertEquals("Updated: 3, Already complete: 2412, No data: 4, Failed: 1.",
            DhanHistoricalBackfillService.outcomeLine(3, 2412, 4, 1));
    }

    @Test
    void aMonthWithNoFailuresIsCompleteEvenWhenNothingWasDownloaded() {
        assertEquals("completed", DhanHistoricalBackfillService.batchStatusFor(0, 2899, 0));
    }

    @Test
    void failuresBesideAlreadyCompleteStocksArePartialNotFailed() {
        // Before: success was 0 once complete stocks stopped counting as saved, so this read "failed".
        assertEquals("partially_completed", DhanHistoricalBackfillService.batchStatusFor(0, 10, 2));
        assertEquals("partially_completed", DhanHistoricalBackfillService.batchStatusFor(5, 0, 2));
        assertEquals("failed", DhanHistoricalBackfillService.batchStatusFor(0, 0, 2));
    }

    @Test
    void theAlreadyCompleteColumnArrivesByMigrationOnBothTables() throws Exception {
        String sql = Files.readString(Path.of(
            "src/main/resources/db/migration/postgresql/V146__backfill_already_complete_count.sql"));
        assertTrue(sql.contains("dhan_historical_jobs  ADD COLUMN IF NOT EXISTS already_complete_instruments"));
        assertTrue(sql.contains("dhan_backfill_batches ADD COLUMN IF NOT EXISTS already_complete_instruments"));
    }
}
