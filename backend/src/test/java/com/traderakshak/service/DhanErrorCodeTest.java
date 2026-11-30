package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The provider's error code must survive into the record, or every cause looks the same.
 *
 * <p>This parsed the thrown message as JSON. It is not JSON - it is {@code HTTP 400: {...}}, a
 * status prefix in front of the body - so the parse threw on every call, the catch swallowed it,
 * and only a hardcoded DH-905 test ever matched. Everything else was filed as "DHAN_ERROR":
 * 10,953 rows over 713 symbols that were really DH-907, with the DH-904 rate-limit failures
 * hidden in the same bucket.
 *
 * <p>The end-of-job summary groups by that column, so it reported "43 symbol(s) skipped -
 * DHAN_ERROR" and told the reader nothing about which of three different situations they were
 * in. DH-907 needs no action, DH-905 is a rejected request, and DH-904 is transient and worth
 * retrying - and the retryable one was the one made invisible.
 *
 * <p>The messages below are copied verbatim from dhan_historical_errors.
 */
class DhanErrorCodeTest {

    private static String code(String message) {
        return DhanHistoricalBackfillService.dhanErrorCode(new RuntimeException(message));
    }

    @Test
    @DisplayName("DH-907 is no longer filed as the generic code")
    void dataErrorIsNamed() {
        assertEquals("DH-907", code(
            "HTTP 400: {\"errorType\":\"Data_Error\",\"errorCode\":\"DH-907\","
          + "\"errorMessage\":\"No data present for the given range\"}"));
    }

    @Test
    @DisplayName("DH-905 still classifies, as it always did")
    void inputExceptionIsNamed() {
        assertEquals("DH-905", code(
            "HTTP 400: {\"errorType\":\"Input_Exception\",\"errorCode\":\"DH-905\","
          + "\"errorMessage\":\"Missing required fields, bad values for parameters etc.\"}"));
    }

    @Test
    @DisplayName("the rate limit is distinguishable, so a retry can be worth trying")
    void rateLimitIsNamed() {
        assertEquals("DH-904", code(
            "HTTP 429: {\"errorType\":\"Rate_Limit\",\"errorCode\":\"DH-904\","
          + "\"errorMessage\":\"Too many requests\"}"));
    }

    @Test
    @DisplayName("the status prefix is what used to defeat the parse")
    void prefixDoesNotDefeatIt() {
        // Identical body, with and without the prefix. Before the fix the first of these
        // returned DHAN_ERROR and the second DH-907 - the prefix alone decided it.
        String body = "{\"errorCode\":\"DH-907\"}";
        assertEquals("DH-907", code(body));
        assertEquals("DH-907", code("HTTP 400: " + body));
    }

    @Test
    @DisplayName("spacing in the JSON does not change the answer")
    void toleratesWhitespace() {
        assertEquals("DH-907", code("HTTP 400: { \"errorCode\" : \"DH-907\" }"));
    }

    @Test
    @DisplayName("a message with no code falls back rather than inventing one")
    void noCodeFallsBack() {
        assertEquals("DHAN_ERROR", code("Connection reset"));
        assertEquals("DHAN_ERROR", code(null));
        assertEquals("VALIDATION", code("token is invalid/test"));
    }
}
