package com.traderakshak.service.qsw;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class QswServiceTest {

    @Test void planEndWithoutATimeEndsAt2359Ist() {
        assertEquals("2027-01-31T23:59+05:30", QswService.planEnd("2027-01-31").toOffsetDateTime().toString());
        assertEquals("2027-01-31T18:30+05:30", QswService.planEnd("2027-01-31 18:30:00").toOffsetDateTime().toString());
        assertNull(QswService.planEnd(""));
        assertNull(QswService.planEnd("soon"));
    }

    @Test void strategyNamesKeepTheBannedWordsOut() {
        assertThrows(IllegalArgumentException.class, () -> QswService.cleanName("Buy low"));
        assertThrows(IllegalArgumentException.class, () -> QswService.cleanName("  "));
        assertEquals("Low RSI", QswService.cleanName(" Low RSI "));
    }

    @Test void csvCellsCannotStartAFormula() {
        assertEquals("\"'=HYPERLINK(1)\"", QswService.csv("=HYPERLINK(1)"));
        assertEquals("\"-5\"", QswService.csv("-5"));
        assertEquals("\"a\"\"b\"", QswService.csv("a\"b"));
    }
}
