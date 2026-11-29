package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static com.traderakshak.service.DataWarehouseOperationService.finalStatusFor;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The one rule the whole Data Warehouse recovery feature rests on.
 *
 * <p>The specification is explicit: an operation must NOT be marked completed while records
 * remain pending. If it ever is, Fetch Remaining Data is never offered for that operation, the
 * outstanding work is never done, and the gap becomes permanent and invisible - which is
 * exactly how four trading sessions of market data went missing on this installation without
 * anyone being told.
 *
 * <p>So these tests exist to catch the status rule quietly loosening into "near enough is
 * complete".
 */
class DataWarehouseOperationStatusTest {

    @Test
    @DisplayName("every unit done is the only case that may claim COMPLETED")
    void allDoneIsCompleted() {
        assertEquals("COMPLETED", finalStatusFor(10, 10, 0));
        assertEquals("COMPLETED", finalStatusFor(1, 1, 0));
    }

    @Test
    @DisplayName("nothing in scope is complete, because there was no work - not because work was skipped")
    void emptyScopeIsCompleted() {
        assertEquals("COMPLETED", finalStatusFor(0, 0, 0));
        // Defensive: a negative total is nonsense, but it must not fall through to a status
        // that implies work is outstanding when there is no scope to be outstanding.
        assertEquals("COMPLETED", finalStatusFor(-1, 0, 0));
    }

    @Test
    @DisplayName("one unit short of the scope is NOT completed")
    void oneUnitShortIsPartial() {
        assertEquals("PARTIALLY_COMPLETED", finalStatusFor(10, 9, 0),
            "9 of 10 done must stay resumable - this is the case the specification calls out");
        assertEquals("PARTIALLY_COMPLETED", finalStatusFor(1000, 999, 0));
    }

    @Test
    @DisplayName("progress plus failures is partial, so the failures stay retryable")
    void mixedProgressIsPartial() {
        assertEquals("PARTIALLY_COMPLETED", finalStatusFor(10, 6, 4));
        assertEquals("PARTIALLY_COMPLETED", finalStatusFor(10, 0, 4),
            "nothing succeeded, but four units failed explicitly and can be retried");
    }

    @Test
    @DisplayName("in scope but nothing achieved at all is FAILED, not partial")
    void noProgressIsFailed() {
        assertEquals("FAILED", finalStatusFor(10, 0, 0),
            "ten units in scope and not one was even attempted to a verdict");
    }

    @Test
    @DisplayName("more done than scope still completes rather than reporting an impossible state")
    void overCountDoesNotBreakTheRule() {
        // Can arise if a scope is narrowed after units were already recorded. It must read as
        // complete, never as failed - there is demonstrably nothing left to fetch.
        assertEquals("COMPLETED", finalStatusFor(5, 7, 0));
    }

    @Test
    @DisplayName("a failure count alone never promotes an operation to COMPLETED")
    void failuresNeverComplete() {
        for (long failed = 1; failed <= 5; failed++) {
            assertEquals("PARTIALLY_COMPLETED", finalStatusFor(10, 5, failed),
                "failed=" + failed + " must not reach COMPLETED while units are outstanding");
        }
    }
}
