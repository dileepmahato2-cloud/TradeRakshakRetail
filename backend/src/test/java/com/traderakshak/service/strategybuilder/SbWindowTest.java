package com.traderakshak.service.strategybuilder;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 5: test windows by bar size, all ending at the login's data cut-off. */
class SbWindowTest {

    private static final LocalDate CUT = LocalDate.of(2026, 11, 16);

    @Test
    void windowsByBarSize() {
        assertEquals(36, SbRuns.windowMonths("1D"));
        assertEquals(36, SbRuns.windowMonths("1W"));
        assertEquals(12, SbRuns.windowMonths("1h"));
        assertEquals(12, SbRuns.windowMonths("4h"));
        assertEquals(6, SbRuns.windowMonths("15m"));
        assertEquals(6, SbRuns.windowMonths("1m"));
    }

    @Test
    void threeYearsDailyIsAllowedAndMoreIsRefused() {
        assertDoesNotThrow(() -> SbRuns.checkWindow("1D", CUT.minusYears(3), CUT, CUT));
        SbException e = assertThrows(SbException.class, () -> SbRuns.checkWindow("1D", CUT.minusYears(5), CUT, CUT));
        assertTrue(e.getMessage().contains("3 years"), e.getMessage());
    }

    @Test
    void hourlyOneYearAndIntradaySixMonths() {
        assertDoesNotThrow(() -> SbRuns.checkWindow("1h", CUT.minusYears(1), CUT, CUT));
        assertThrows(SbException.class, () -> SbRuns.checkWindow("1h", CUT.minusMonths(13), CUT, CUT));
        assertDoesNotThrow(() -> SbRuns.checkWindow("5m", CUT.minusMonths(6), CUT, CUT));
        SbException e = assertThrows(SbException.class, () -> SbRuns.checkWindow("5m", CUT.minusMonths(7), CUT, CUT));
        assertTrue(e.getMessage().contains("6 months"), e.getMessage());
    }

    @Test
    void anEndAfterTheCutOffIsRefused() {
        SbException e = assertThrows(SbException.class, () -> SbRuns.checkWindow("1D", CUT.minusMonths(3), CUT.plusDays(1), CUT));
        assertTrue(e.getMessage().contains(CUT.toString()), e.getMessage());
    }
}
