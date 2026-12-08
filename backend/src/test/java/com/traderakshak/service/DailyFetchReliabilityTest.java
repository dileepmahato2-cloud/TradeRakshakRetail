package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Why a daily-candle gap must be found by looking for the gap, not by waiting for a clock edge.
 *
 * <p>The post-close fetch was a single {@code @Scheduled(cron = "0 10 8 * * MON-FRI")}. A cron
 * fires only if the process is alive at that minute, and on this machine it frequently is not.
 * Taken from the application's own logs:
 *
 * <ul>
 *   <li>2026-11-24 - first log line of the day at 13:00</li>
 *   <li>2026-11-25 - log activity at 07h, then nothing until 17h</li>
 *   <li>2026-11-26 - log activity at 07h, then nothing until 17h</li>
 *   <li>2026-11-27 - first log line of the day at 21:00</li>
 * </ul>
 *
 * <p>So 08:10 was missed on four consecutive trading days, and 24, 25, 26 and 27 November are all
 * absent from {@code broker_market_candles} - none of them a holiday. Nothing reported it: a job
 * that never runs writes no log line, and the next day's run asked only about the next day.
 *
 * <p>These tests fix the rules the catch-up follows.
 */
class DailyFetchReliabilityTest {

    /** Is there a gap to fill? */
    private static boolean gapExists(String newestStored, LocalDate lastCompleted) {
        if (lastCompleted == null) return false;
        if (newestStored == null) return true;         // nothing stored at all is the largest gap
        try {
            return LocalDate.parse(newestStored).isBefore(lastCompleted);
        } catch (Exception e) {
            return false;                              // unreadable: do not guess
        }
    }

    /** May the catch-up ask for this session now? */
    private static boolean mayAttempt(String target, String lastTarget, long sinceMs, long retryMs) {
        return !target.equals(lastTarget) || sinceMs >= retryMs;
    }

    /** The range the fetch asks for: from the day after the newest stored, through the target. */
    private static String range(String newestStored, LocalDate lastCompleted) {
        LocalDate from = (newestStored == null) ? lastCompleted
            : LocalDate.parse(newestStored).plusDays(1);
        if (from.isAfter(lastCompleted)) return "(nothing)";
        return from + " -> " + lastCompleted;
    }

    @Test
    @DisplayName("the exact gap that occurred is detected")
    void theRealGapIsDetected() {
        // Candles stop at Monday the 23rd; on Monday the 30th the last completed day is Friday 27th.
        assertTrue(gapExists("2026-11-23", LocalDate.of(2026, 11, 27)));
    }

    @Test
    @DisplayName("and the fill covers every missed day, not just the newest")
    void fillCoversAllFourDays() {
        // 24, 25, 26 and 27 - the single-day fetch is what let three of them be skipped forever.
        assertEquals("2026-11-24 -> 2026-11-27", range("2026-11-23", LocalDate.of(2026, 11, 27)));
    }

    @Test
    @DisplayName("a session already stored is not re-fetched")
    void noGapWhenCaughtUp() {
        assertFalse(gapExists("2026-11-27", LocalDate.of(2026, 11, 27)));
        assertEquals("(nothing)", range("2026-11-27", LocalDate.of(2026, 11, 27)));
    }

    @Test
    @DisplayName("a stored session ahead of the last completed one is not a gap")
    void futureStoredIsNotAGap() {
        // Can happen the moment the derived same-day bar lands before the broker publishes EOD.
        assertFalse(gapExists("2026-11-30", LocalDate.of(2026, 11, 27)));
    }

    @Test
    @DisplayName("an empty table is a gap, not a reason to do nothing")
    void emptyTableIsAGap() {
        assertTrue(gapExists(null, LocalDate.of(2026, 11, 27)));
    }

    @Test
    @DisplayName("a persistent failure is retried later, not every cycle")
    void failureIsThrottled() {
        long retry = 10_800_000L;                       // 3 hours
        // Same session, half an hour after the last try: hold off.
        assertFalse(mayAttempt("2026-11-27", "2026-11-27", 1_800_000L, retry));
        // Same session, four hours later: try again - the token may have been renewed.
        assertTrue(mayAttempt("2026-11-27", "2026-11-27", 14_400_000L, retry));
        // A new session is always worth an immediate attempt.
        assertTrue(mayAttempt("2026-11-30", "2026-11-27", 60_000L, retry));
        // Nothing attempted yet.
        assertTrue(mayAttempt("2026-11-27", null, 0L, retry));
    }

    // ── the other half of why nothing was fetched ────────────────────────────

    /**
     * Whether a stored token may still be used. {@code is_verified} records that a token was
     * once accepted and nothing clears it when the token lapses.
     */
    private static boolean tokenUsable(String expiry, LocalDateTime now) {
        if (expiry == null || expiry.isBlank() || "null".equalsIgnoreCase(expiry.trim())) return true;
        try {
            String iso = expiry.trim().replace(' ', 'T');
            int dot = iso.indexOf('.');
            if (dot > 0) iso = iso.substring(0, dot);
            return !LocalDateTime.parse(iso).isBefore(now);
        } catch (Exception e) {
            return true;                                // unreadable, not demonstrably expired
        }
    }

    @Test
    @DisplayName("an expired token is refused however is_verified reads")
    void expiredTokenRefused() {
        // The row measured on this installation: is_verified=1, expired three days earlier.
        assertFalse(tokenUsable("2026-11-26T20:12:40.684", LocalDateTime.of(2026, 11, 29, 10, 58)));
    }

    @Test
    @DisplayName("a live token is accepted")
    void liveTokenAccepted() {
        assertTrue(tokenUsable("2026-11-26T20:12:40.684", LocalDateTime.of(2026, 11, 26, 9, 0)));
    }

    @Test
    @DisplayName("a missing or unreadable expiry is not treated as expired")
    void unknownExpiryIsNotAnOutage() {
        // Rows predating the column exist; refusing them would turn a missing field into an outage.
        LocalDateTime now = LocalDateTime.of(2026, 11, 29, 10, 58);
        assertTrue(tokenUsable(null, now));
        assertTrue(tokenUsable("", now));
        assertTrue(tokenUsable("   ", now));
        assertTrue(tokenUsable("null", now));
        assertTrue(tokenUsable("not-a-date", now));
    }

    @Test
    @DisplayName("a space-separated timestamp parses like an ISO one")
    void spaceSeparatedExpiryParses() {
        assertFalse(tokenUsable("2026-11-26 20:12:40", LocalDateTime.of(2026, 11, 29, 10, 58)));
    }
}
