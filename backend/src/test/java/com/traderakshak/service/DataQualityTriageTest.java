package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static com.traderakshak.service.DataQualityService.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * How a detected problem is ranked and routed.
 *
 * <p>Severity here means "how sure are we this is WRONG", not "how big is the number". That
 * distinction is the point: ranking by magnitude buries an arithmetically impossible bar under
 * a pile of large-but-real price moves, and then nobody reads the register. The routing matters
 * for the same reason - absent data is a fetching problem and wrong data is a correction
 * problem, and sending an issue to the wrong machine wastes the reviewer's time.
 */
class DataQualityTriageTest {

    // ───────────────────────────── severity ─────────────────────────────

    @Test
    @DisplayName("an impossible bar is CRITICAL however small the numbers")
    void impossibleIsCritical() {
        assertEquals("CRITICAL", severityFor("INVALID_OHLC", 1));
        assertEquals("CRITICAL", severityFor("INCORRECT_DATE", 1));
    }

    @Test
    @DisplayName("two bars for one session is HIGH - every reader silently picks one")
    void duplicateIsHigh() {
        assertEquals("HIGH", severityFor("DUPLICATE_RECORD", 2));
    }

    @Test
    @DisplayName("a figure with no publication date is HIGH - it cannot be used point-in-time")
    void missingPublicationDateIsHigh() {
        assertEquals("HIGH", severityFor("MISSING_PUBLICATION_DATE", 1));
        assertEquals("HIGH", severityFor("STATEMENT_BASIS_MISMATCH", 1));
    }

    @Test
    @DisplayName("absent sessions stay LOW while few, because a listing gap looks identical")
    void fewMissingSessionsStayLow() {
        assertEquals("LOW", severityFor("MISSING_SESSION", 1));
        assertEquals("LOW", severityFor("MISSING_SESSION", 19));
        assertEquals("LOW", severityFor("INCOMPLETE_HISTORY", 5));
    }

    @Test
    @DisplayName("many absent sessions earn MEDIUM - more likely a fetch that never covered it")
    void manyMissingSessionsEscalate() {
        assertEquals("MEDIUM", severityFor("MISSING_SESSION", 20));
        assertEquals("MEDIUM", severityFor("MISSING_SESSION", 400));
        // Still never CRITICAL: absent data is not evidence of WRONG data, however much of it
        // is absent.
        assertNotEquals("CRITICAL", severityFor("MISSING_SESSION", 10_000));
        assertNotEquals("HIGH", severityFor("MISSING_SESSION", 10_000));
    }

    @Test
    @DisplayName("an unknown issue type is MEDIUM, never silently INFO")
    void unknownTypeIsNotDismissed() {
        assertEquals("MEDIUM", severityFor("SOMETHING_NEW", 1));
        assertEquals("MEDIUM", severityFor(null, 1));
    }

    // ───────────────────────────── routing ─────────────────────────────

    @Test
    @DisplayName("absent data goes to the fetch path, not to a human with a keyboard")
    void absentDataRoutesToFetch() {
        assertEquals("FETCH_REMAINING", actionFor("MISSING_SESSION"));
        assertEquals("FETCH_REMAINING", actionFor("INCOMPLETE_HISTORY"));
        assertEquals("FETCH_REMAINING", actionFor("MISSING_TECHNICAL"));
    }

    @Test
    @DisplayName("wrong data goes to the manual correction path")
    void wrongDataRoutesToCorrection() {
        assertEquals("CORRECT_MANUALLY", actionFor("INVALID_OHLC"));
        assertEquals("CORRECT_MANUALLY", actionFor("INCORRECT_DATE"));
        assertEquals("CORRECT_MANUALLY", actionFor("INCORRECT_UNITS"));
        assertEquals("CORRECT_MANUALLY", actionFor("FINANCIAL_PERIOD_MISMATCH"));
    }

    @Test
    @DisplayName("duplicates never auto-pick a survivor")
    void duplicatesNeedAJudgement() {
        assertEquals("RESOLVE_DUPLICATES", actionFor("DUPLICATE_RECORD"),
            "which of two rows is right is a judgement, and the manual path records who made it");
    }

    @Test
    @DisplayName("a mapping problem is routed at the mapping, not at the prices")
    void mappingRoutesToMapping() {
        assertEquals("CHECK_MAPPING", actionFor("INSTRUMENT_MAPPING"));
    }

    @Test
    @DisplayName("an unknown type gets REVIEW rather than an action that might damage data")
    void unknownTypeRoutesToReview() {
        assertEquals("REVIEW", actionFor("SOMETHING_NEW"));
        assertEquals("REVIEW", actionFor(null));
    }

    // ───────────────────────────── fingerprint ─────────────────────────────

    @Test
    @DisplayName("the same problem fingerprints identically, so a re-scan updates one row")
    void fingerprintIsStable() {
        String a = fingerprint("INVALID_OHLC", "NSE", "RELIANCE", "DAILY", "2026-11-23");
        String b = fingerprint("INVALID_OHLC", "NSE", "RELIANCE", "DAILY", "2026-11-23");
        assertEquals(a, b, "an unstable fingerprint fills the register with copies of one issue");
    }

    @Test
    @DisplayName("case does not create a second issue for the same problem")
    void fingerprintIsCaseInsensitive() {
        assertEquals(
            fingerprint("INVALID_OHLC", "NSE", "RELIANCE", "DAILY", "2026-11-23"),
            fingerprint("invalid_ohlc", "nse", "reliance", "daily", "2026-11-23"));
    }

    @Test
    @DisplayName("different problems fingerprint differently")
    void differentProblemsDiffer() {
        String base = fingerprint("INVALID_OHLC", "NSE", "RELIANCE", "DAILY", "2026-11-23");
        assertNotEquals(base, fingerprint("DUPLICATE_RECORD", "NSE", "RELIANCE", "DAILY", "2026-11-23"));
        assertNotEquals(base, fingerprint("INVALID_OHLC", "BSE", "RELIANCE", "DAILY", "2026-11-23"));
        assertNotEquals(base, fingerprint("INVALID_OHLC", "NSE", "TCS", "DAILY", "2026-11-23"));
        assertNotEquals(base, fingerprint("INVALID_OHLC", "NSE", "RELIANCE", "INTRADAY", "2026-11-23"));
        assertNotEquals(base, fingerprint("INVALID_OHLC", "NSE", "RELIANCE", "DAILY", "2026-11-20"));
    }

    @Test
    @DisplayName("nulls do not collapse two different issues into one fingerprint")
    void nullsDoNotCollide() {
        assertNotEquals(
            fingerprint("MISSING_SESSION", "NSE", "RELIANCE", "DAILY", null),
            fingerprint("MISSING_SESSION", "NSE", "TCS", "DAILY", null));
    }

    // ───────────────────────────── description ─────────────────────────────

    @Test
    @DisplayName("the OHLC description names every relationship that failed, not just the first")
    void ohlcDescriptionIsSpecific() {
        String d = describeOhlc(120.0, 90.0, 95.0, 80.0, -5.0);
        assertTrue(d.contains("High 90.0 is below Low 95.0"), d);
        assertTrue(d.contains("Open"), d);
        assertTrue(d.contains("Close"), d);
        assertTrue(d.contains("Volume is negative"), d);
    }

    @Test
    @DisplayName("a non-positive price is named as such")
    void nonPositivePriceDescribed() {
        String d = describeOhlc(0.0, 10.0, 0.0, 5.0, 100.0);
        assertTrue(d.contains("not a positive price"), d);
    }

    @Test
    @DisplayName("a valid bar still yields a non-empty description rather than a blank cell")
    void neverBlank() {
        assertFalse(describeOhlc(100.0, 110.0, 95.0, 105.0, 1000.0).isBlank(),
            "an issue row with an empty description tells a reviewer nothing");
    }
}
