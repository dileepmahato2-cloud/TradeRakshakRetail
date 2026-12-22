package com.traderakshak.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The screen keeps configuration ids as text; the server must still link the draft and the run to them. */
class FnoShortBacktestIdTest {

    final ObjectMapper m = new ObjectMapper();

    @Test
    void idsAreReadFromNumbersAndText() throws Exception {
        assertEquals(1L, FnoShortBacktestController.idOf(m.readTree("{\"id\":1}").path("id")));
        assertEquals(12L, FnoShortBacktestController.idOf(m.readTree("{\"id\":\"12\"}").path("id")));
        assertNull(FnoShortBacktestController.idOf(m.readTree("{\"id\":null}").path("id")));
        assertNull(FnoShortBacktestController.idOf(m.readTree("{}").path("id")));
        assertNull(FnoShortBacktestController.idOf(m.readTree("{\"id\":\"x1\"}").path("id")));
        assertNull(FnoShortBacktestController.idOf(m.readTree("{\"id\":\"[object DOMStringMap]\"}").path("id")));
    }
}
