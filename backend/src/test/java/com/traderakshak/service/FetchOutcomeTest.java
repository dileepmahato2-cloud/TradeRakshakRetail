package com.traderakshak.service;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Task 1 (R4): the fetch status comes from rows saved and dates failed, never from the engine's text. */
class FetchOutcomeTest {

    private static Map<String, Object> result(String status, int rows, Map<?, ?>... skipped) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("status", status);
        r.put("totalRows", rows);
        r.put("skippedDates", List.of(skipped));
        r.put("message", "engine message");
        return r;
    }

    private static Map<String, Object> day(String date, String code, String message) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("date", date);
        d.put("errorCode", code);
        d.put("message", message);
        return d;
    }

    @Test
    void rowsSavedAndNothingFailedIsCompleted() {
        Map<String, Object> o = FetchOutcome.classify(result("completed", 2400));
        assertEquals("completed", o.get("status"));
        assertEquals(2400, o.get("rowsSaved"));
        assertEquals("2400 rows saved.", o.get("reason"));
    }

    @Test
    void weekendsAreNotFailures() {
        Map<String, Object> o = FetchOutcome.classify(result("completed_partial", 2400,
            day("2026-12-19", "DW001", "Saturday"), day("2026-12-20", "DW001", "Sunday")));
        assertEquals("completed", o.get("status"));
        assertEquals(2, o.get("datesNotTrading"));
        assertEquals(0, o.get("datesFailed"));
    }

    @Test
    void rowsSavedWithAFailedDayIsPartial() {
        Map<String, Object> o = FetchOutcome.classify(result("completed_partial", 2400,
            day("2026-12-18", "DW010", "Database import failed")));
        assertEquals("completed_partial", o.get("status"));
        assertEquals(1, o.get("datesFailed"));
        assertTrue(String.valueOf(o.get("reason")).contains("2026-12-18: Database import failed"));
    }

    @Test
    void zeroRowsBecauseNothingWasPublishedIsNoDataNotCompleted() {
        // T5: today's bhavcopy before NSE publishes it. The engine says completed_with_issues.
        Map<String, Object> o = FetchOutcome.classify(result("completed_with_issues", 0,
            day("2026-12-22", "DW014", "Data not available from any source for 2026-12-22.")));
        assertEquals("no_data", o.get("status"));
        assertEquals(0, o.get("rowsSaved"));
        assertTrue(String.valueOf(o.get("reason")).contains("not be published yet"));
    }

    @Test
    void zeroRowsBecauseOfAnErrorIsFailed() {
        Map<String, Object> o = FetchOutcome.classify(result("completed_with_issues", 0,
            day("2026-12-18", "DW006", "Downloaded file could not be decoded"),
            day("2026-12-17", "DW014", "Data not available")));
        assertEquals("failed", o.get("status"));
        assertEquals(1, o.get("datesFailed"));
        assertEquals(1, o.get("datesNoData"));
    }

    @Test
    void allDatesAlreadyStoredIsCompletedAlreadyUpToDate() {
        Map<String, Object> o = FetchOutcome.classify(result("completed_with_issues", 0,
            day("2026-12-18", "DW009", "Already fetched and complete."),
            day("2026-12-21", "DW009", "Already fetched and complete."),
            day("2026-12-20", "DW001", "Sunday")));
        assertEquals("completed", o.get("status"));
        assertTrue(String.valueOf(o.get("reason")).startsWith("Already up to date"));
        assertEquals(2, o.get("datesAlreadyStored"));
    }

    @Test
    void onlyWeekendDatesIsNoData() {
        // T4: a Saturday on its own.
        Map<String, Object> o = FetchOutcome.classify(result("completed_with_issues", 0,
            day("2026-12-19", "DW001", "Saturday")));
        assertEquals("no_data", o.get("status"));
        assertTrue(String.valueOf(o.get("reason")).contains("no trading day"));
    }

    @Test
    void validationFailureIsFailedWithTheEngineMessage() {
        Map<String, Object> r = result("failed", 0);
        r.put("message", "To date must be same as or after From date.");
        Map<String, Object> o = FetchOutcome.classify(r);
        assertEquals("failed", o.get("status"));
        assertEquals("To date must be same as or after From date.", o.get("reason"));
    }

    @Test
    void rowsImportedIsReadWhenTotalRowsIsAbsent() {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("status", "completed");
        r.put("rowsImported", 180);
        assertEquals(180, FetchOutcome.classify(r).get("rowsSaved"));
        r.put("rowsImported", 0);
        assertEquals("no_data", FetchOutcome.classify(r).get("status"));
    }

    @Test
    void finishedStatuses() {
        for (String s : List.of("completed", "completed_partial", "no_data", "failed", "stopped")) assertTrue(FetchOutcome.finished(s), s);
        assertFalse(FetchOutcome.finished("running"));
    }
}
