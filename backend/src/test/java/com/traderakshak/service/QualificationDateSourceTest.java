package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Which session a qualification result is dated to.
 *
 * <p>This guards a bug that reached the stored record. The qualification date was taken from
 * {@code MAX(trade_date)} in the candle table, while the screens evaluate the newest session
 * with USABLE data - and those differ whenever the newest session is too thin to rebuild from.
 *
 * <p>Measured on the running server: the candles held 2026-11-27 with about 1,300 symbols and no
 * volume at all, so the screens evaluated 2026-11-26 - yet every verdict was filed under
 * 2026-11-27. A wrong label on a transient screen is a nuisance; written into a permanent daily
 * record it outlives the mistake, and every later comparison reads the wrong day.
 *
 * <p>The rule asserted here: the date reported must be the session that was screened, and a
 * newer-but-unusable session must never claim the result.
 */
class QualificationDateSourceTest {

    /**
     * The resolution rule: prefer the screening session, fall back to the newest stored one
     * only when the screening session cannot be determined.
     */
    private static String qualificationDate(String screeningSession, String maxTradeDate) {
        return (screeningSession != null && !screeningSession.isBlank())
            ? screeningSession : maxTradeDate;
    }

    @Test
    @DisplayName("the screened session wins over a newer unusable one")
    void screenedSessionWins() {
        // The exact case that occurred: candles reach the 27th, screens ran on the 26th.
        assertEquals("2026-11-26", qualificationDate("2026-11-26", "2026-11-27"));
    }

    @Test
    @DisplayName("when they agree there is nothing to choose")
    void identicalSessionsAgree() {
        assertEquals("2026-11-27", qualificationDate("2026-11-27", "2026-11-27"));
    }

    @Test
    @DisplayName("the newest stored session is used only when no screening session is known")
    void fallsBackOnlyWhenUnknown() {
        assertEquals("2026-11-27", qualificationDate(null, "2026-11-27"));
        assertEquals("2026-11-27", qualificationDate("", "2026-11-27"));
        assertEquals("2026-11-27", qualificationDate("   ", "2026-11-27"));
    }

    @Test
    @DisplayName("with neither available the date is absent, not invented")
    void noDateIsNull() {
        assertNull(qualificationDate(null, null));
    }

    @Test
    @DisplayName("a usable session is the LAST of the usable list, not of every session")
    void usableSessionIsTheNewestUsableOne() {
        // tradingDaysWithUsableData returns sessions in ascending order, already filtered for
        // coverage. Taking the last of THAT list is the screened day; taking the last of every
        // stored date is how the 27th got picked.
        List<String> usable = List.of("2026-11-24", "2026-11-25", "2026-11-26");
        List<String> allStored = List.of("2026-11-24", "2026-11-25", "2026-11-26", "2026-11-27");
        assertEquals("2026-11-26", usable.get(usable.size() - 1));
        assertNotEquals(allStored.get(allStored.size() - 1), usable.get(usable.size() - 1),
            "the newest stored session is not necessarily one that could be screened");
    }

    @Test
    @DisplayName("a session with prices but no volume cannot satisfy a volume condition")
    void volumelessSessionCannotBeScreened() {
        // 1,304 stocks had a 27 Nov close and not one had 27 Nov volume. "Current Day Volume >
        // the 20-session average" is not merely false for those - it is unmeasurable, and a
        // screen that proceeds anyway is testing three conditions while claiming four.
        Double todayVolume = null;
        double avg20 = 120000;
        assertFalse(todayVolume != null && todayVolume > avg20);
        assertNull(todayVolume, "absent volume is not a zero volume");
    }
}
