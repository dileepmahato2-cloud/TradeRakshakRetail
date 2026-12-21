package com.traderakshak.service.fnobt;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The gap detection, on the shape the real data actually has.
 *
 * <p>Hourly history in this database is two stretches - April to October 2025, then November 2026
 * onward - with about a year missing between them. A range spanning that gap must be refused, not
 * answered: the indicator would be computed across fourteen months of nothing and would return a
 * number that looks exactly like a real one.
 */
class FnoBtCoverageServiceTest {

    private static List<LocalDate> days(String... iso) { return List.of(iso).stream().map(LocalDate::parse).toList(); }

    @Test
    void consecutiveSessionsAreOneStretch() {
        var s = FnoBtCoverageService.stretches(days("2026-12-01", "2026-12-02", "2026-12-03"));
        assertEquals(1, s.size());
        assertEquals(3, s.get(0).sessions());
        assertEquals(LocalDate.parse("2026-12-01"), s.get(0).from());
        assertEquals(LocalDate.parse("2026-12-03"), s.get(0).to());
    }

    @Test
    void aWeekendOrHolidayDoesNotSplitAStretch() {
        // Friday to Monday is three calendar days; a long weekend more. Neither is a gap in history.
        var s = FnoBtCoverageService.stretches(days("2026-12-04", "2026-12-07", "2026-12-14"));
        assertEquals(1, s.size(), "a ten-day festival break is still one stretch, not two");
    }

    @Test
    void aMissingYearSplitsHistoryInTwo() {
        var s = FnoBtCoverageService.stretches(days(
            "2025-09-28", "2025-09-29", "2025-10-01", "2026-11-03", "2026-11-04"));
        assertEquals(2, s.size());
        assertEquals(3, s.get(0).sessions());
        assertEquals(LocalDate.parse("2025-10-01"), s.get(0).to());
        assertEquals(LocalDate.parse("2026-11-03"), s.get(1).from());
    }

    @Test
    void oneSessionIsAStretchOfOne() {
        assertEquals(1, FnoBtCoverageService.stretches(days("2026-10-15")).size());
    }

    @Test
    void emptyHistoryHasNoStretches() {
        assertTrue(FnoBtCoverageService.stretches(List.of()).isEmpty());
    }
}
