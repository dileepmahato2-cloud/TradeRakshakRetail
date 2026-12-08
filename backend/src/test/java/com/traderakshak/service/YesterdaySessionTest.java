package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Which session "Yesterday Qualified Stocks" answers for, against the one the Provisional panel
 * shows. The two must never be the same session. The hand-over is at 09:00 on a trading day:
 * a session's finalized five stay in Provisional until then (user's rule, 2026-12-07).
 */
class YesterdaySessionTest {

    // Stored daily sessions up to Fri 4 Dec 2026. Mon 7 Dec is the next trading day.
    final List<String> stored = List.of("2026-12-01", "2026-12-02", "2026-12-03", "2026-12-04");

    private static String[] at(List<String> stored, String today, boolean startedAt0900) {
        return StockTrackerService.yesterdayAndProvisional(stored, today, startedAt0900);
    }

    @Test
    @DisplayName("Weekend: Friday's finalized five stay in Provisional; Yesterday is Thursday")
    void weekend() {
        assertArrayEquals(new String[]{"2026-12-03", "2026-12-04"}, at(stored, "2026-12-06", false));
    }

    @Test
    @DisplayName("Monday 08:59: still Friday in Provisional, Thursday in Yesterday")
    void mondayBefore0900() {
        assertArrayEquals(new String[]{"2026-12-03", "2026-12-04"}, at(stored, "2026-12-07", false));
    }

    @Test
    @DisplayName("Monday 09:00: Friday's five move to Yesterday; Provisional is Monday")
    void monday0900() {
        assertArrayEquals(new String[]{"2026-12-04", "2026-12-07"}, at(stored, "2026-12-07", true));
    }

    @Test
    @DisplayName("Monday evening with Monday stored: Monday stays Provisional until Tuesday 09:00")
    void mondayEveningStored() {
        List<String> withMonday = List.of("2026-12-03", "2026-12-04", "2026-12-07");
        assertArrayEquals(new String[]{"2026-12-04", "2026-12-07"}, at(withMonday, "2026-12-07", true));
        // Tuesday 08:59: unchanged. Tuesday 09:00: Monday's five move to Yesterday.
        assertArrayEquals(new String[]{"2026-12-04", "2026-12-07"}, at(withMonday, "2026-12-08", false));
        assertArrayEquals(new String[]{"2026-12-07", "2026-12-08"}, at(withMonday, "2026-12-08", true));
    }

    @Test
    @DisplayName("Nothing stored")
    void nothingStored() {
        assertArrayEquals(new String[]{null, null}, at(List.of(), "2026-12-06", false));
        assertArrayEquals(new String[]{null, "2026-12-07"}, at(List.of(), "2026-12-07", true));
    }

    @Test
    @DisplayName("Never the same session in both sections")
    void neverEqual() {
        for (boolean started : new boolean[]{true, false}) {
            for (String today : List.of("2026-12-05", "2026-12-07")) {
                String[] s = at(stored, today, started);
                assertNotEquals(s[0], s[1], today + " started=" + started);
            }
        }
    }

    @Test
    @DisplayName("Return % is entry to price, rounded to 2 dp; no entry means no return")
    void returnPct() {
        assertEquals(1.95, StockTrackerService.yesterdayReturnPct(100.0, 101.95));
        assertEquals(-1.41, StockTrackerService.yesterdayReturnPct(200.0, 197.18));
        assertNull(StockTrackerService.yesterdayReturnPct(0, 101));
    }
}
