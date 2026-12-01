package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * "Heading into tomorrow" and "Yesterday Qualified Stocks" ask about different sessions, and the
 * two must never be served by one query.
 *
 * <p>They were. A single reader selected {@code MAX(trade_date) ... WHERE trade_date < today} -
 * correct for "Yesterday Qualified", and wired to the panel headed "Heading into tomorrow". The
 * service's own comment described the behaviour plainly ("Monday's five are shown on Tuesday")
 * without noticing that the panel reading it is about the current session, so the panel ran one
 * whole trading day behind its own title. On the server it displayed the 26 Nov shortlist while
 * the session on screen was the 30th.
 *
 * <p>The two comparisons are one character apart in SQL and opposite in meaning, which is exactly
 * the kind of difference a test should hold still.
 */
class ShortlistSessionSelectionTest {

    /** The production selector itself, not a copy of it. */
    private static String comparisonFor(boolean todayOnly) {
        return StockTrackerService.shortlistDateComparison(todayOnly);
    }

    @Test
    @DisplayName("heading into tomorrow reads TODAY's freeze")
    void tomorrowPanelReadsToday() {
        assertEquals("= ?", comparisonFor(true),
            "the panel about what this session is producing must read this session, not the last "
          + "one - reading the last one is the one-day lag this test exists to prevent");
    }

    @Test
    @DisplayName("yesterday qualified reads the session BEFORE today")
    void yesterdayPanelReadsEarlier() {
        assertEquals("< ?", comparisonFor(false),
            "the record of what was held must exclude today, or today's 15:15 freeze would "
          + "displace it mid-session and the held list would appear to change under the holder");
    }

    @Test
    @DisplayName("the two panels never share a selection")
    void theyAreNotTheSameQuestion() {
        assertNotEquals(comparisonFor(true), comparisonFor(false),
            "one reader served both panels, which is how a section titled 'Heading into "
          + "tomorrow' came to show the previous trading day");
    }
}
