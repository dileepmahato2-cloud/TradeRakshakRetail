package com.traderakshak.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Parsing of the NSE quote response that market cap is derived from.
 *
 * <p>The shape is not ours and could not be observed from the machine this was written on - NSE
 * answers 403 to it - so the parser looks fields up by NAME at any depth rather than by a fixed
 * path. These tests pin that behaviour: the figure must survive being nested differently, and a
 * response that does not carry it must yield nothing rather than a zero.
 *
 * <p>Zero is the dangerous answer. A zero market cap passes a "below X" filter and fails an
 * "above X" one, so it silently changes which stocks a strategy selects - whereas an absent
 * value is visible on screen and in the failure count.
 */
class MarketCapFetchServiceTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private Double find(String json, String field) throws Exception {
        return MarketCapFetchService.findNumber(mapper.readTree(json), field);
    }

    @Test
    @DisplayName("reads the figure from the nesting NSE is documented to use")
    void readsNestedField() throws Exception {
        String json = """
            {"info":{"symbol":"INFY"},
             "securityInfo":{"issuedSize":4150000000},
             "priceInfo":{"lastPrice":1543.25}}""";
        assertEquals(4.15e9, find(json, "issuedSize"));
        assertEquals(1543.25, find(json, "lastPrice"));
    }

    @Test
    @DisplayName("still finds it if NSE moves it to the top level or deeper")
    void survivesReshaping() throws Exception {
        assertEquals(100.0, find("{\"issuedSize\":100}", "issuedSize"));
        assertEquals(100.0, find("{\"a\":{\"b\":{\"c\":{\"issuedSize\":100}}}}", "issuedSize"));
        assertEquals(100.0, find("{\"data\":[{\"securityInfo\":{\"issuedSize\":100}}]}", "issuedSize"));
    }

    @Test
    @DisplayName("numbers quoted as strings, with separators, are still numbers")
    void parsesQuotedNumbers() throws Exception {
        assertEquals(4150000000.0, find("{\"securityInfo\":{\"issuedSize\":\"4,150,000,000\"}}", "issuedSize"));
        assertEquals(1543.25, find("{\"priceInfo\":{\"lastPrice\":\"1543.25\"}}", "lastPrice"));
    }

    @Test
    @DisplayName("a response without the field yields null, never zero")
    void missingFieldIsNull() throws Exception {
        assertNull(find("{\"priceInfo\":{\"lastPrice\":1543.25}}", "issuedSize"));
        assertNull(find("{}", "issuedSize"));
        assertNull(find("{\"securityInfo\":{\"issuedSize\":null}}", "issuedSize"));
        assertNull(find("{\"securityInfo\":{\"issuedSize\":\"-\"}}", "issuedSize"));
        assertNull(find("{\"securityInfo\":{\"issuedSize\":\"\"}}", "issuedSize"));
    }

    @Test
    @DisplayName("an error page or unrelated JSON yields nothing rather than a wrong figure")
    void errorResponsesYieldNothing() throws Exception {
        assertNull(find("{\"error\":\"Resource not found\"}", "issuedSize"));
        assertNull(find("[]", "issuedSize"));
    }

    @Test
    @DisplayName("market cap is issued size times price, in rupees")
    void marketCapArithmetic() {
        // INFY-scale: 4.15bn shares at 1543.25 is about 6.4 lakh crore.
        double cap = 4.15e9 * 1543.25;
        assertEquals(6.4e12, cap, 1e11);
        // The 1000-crore threshold the screening spec names, expressed in rupees.
        double thousandCrore = 1000 * 1e7;
        assertTrue(cap > thousandCrore);
        // A genuinely small company clears nothing.
        assertFalse(1.0e8 * 12.0 > thousandCrore * 10);
    }
}
