package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * "0 qualified" must never be shown over a missing candle.
 *
 * <p>Both cases below are real states of this database. On 6 Dec 2026 the newest stored daily
 * session was 1 Dec and 2, 3 and 4 Dec had closed without being stored, because the application
 * was not running. On the morning of 2 Dec, 1 Dec existed only partly - 2,254 daily rows against
 * 2,909 the session before. Each time the screen read as a market verdict, and each time the
 * investigation went to the strategy rules, which were correct.
 */
class DataCompletenessMessageTest {

    @Test
    @DisplayName("missing sessions are named, with the newest stored session")
    void namesTheMissingSessions() {
        String m = StockTrackerService.dataIncompleteReason(
            List.of("2026-12-02", "2026-12-03", "2026-12-04"), "2026-12-01", 1291, 1292);
        assertTrue(m.startsWith("Data Incomplete - Missing Daily Candle."),
            "the exact wording the screen shows in place of 0 qualified");
        assertTrue(m.contains("2026-12-02, 2026-12-03, 2026-12-04"));
        assertTrue(m.contains("2026-12-01"));
        assertFalse(m.contains("Only "),
            "1,291 of 1,292 is complete coverage and must not be reported as partial");
    }

    @Test
    @DisplayName("a partly loaded session is reported with its coverage")
    void partialSessionIsCounted() {
        String m = StockTrackerService.dataIncompleteReason(List.of(), "2026-12-01", 999, 1298);
        assertTrue(m.contains("Only 999 of 1298 tracked stocks have a candle for 2026-12-01"));
    }

    @Test
    @DisplayName("the coverage floor is 95%")
    void floor() {
        assertTrue(StockTrackerService.SESSION_COVERAGE_FLOOR == 0.95);
    }
}
