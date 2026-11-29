package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static com.traderakshak.service.InstitutionalActivityService.toCrore;
import static com.traderakshak.service.StorageMonitorService.human;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Unit conversion for published institutional figures, and the storage formatter.
 *
 * <p>Conversion happens once, on the way in, so every stored row is directly comparable and no
 * chart has to know what unit a source published in. That only works if the conversion is
 * exact: these are rupee crore figures that feed cumulative-flow charts, where a rounding
 * error does not cancel out - it accumulates across every session on the series.
 *
 * <p>BigDecimal throughout, never double. 0.1 has no exact binary representation, and money
 * that drifts in the third decimal eventually disagrees with the published figure it came from.
 */
class InstitutionalActivityTest {

    @Test
    @DisplayName("a figure already in crore is stored as published, to two decimals")
    void croreIsUnchanged() {
        assertEquals(new BigDecimal("12500.75"), toCrore(new BigDecimal("12500.75"), 1));
        // Scale is normalised so two values that are equal compare equal.
        assertEquals(new BigDecimal("500.00"), toCrore(new BigDecimal("500"), 1));
    }

    @Test
    @DisplayName("lakh converts to crore by 100")
    void lakhToCrore() {
        assertEquals(new BigDecimal("125.00"), toCrore(new BigDecimal("12500"), 2));
        assertEquals(new BigDecimal("0.01"), toCrore(new BigDecimal("1"), 2));
    }

    @Test
    @DisplayName("rupees convert to crore by ten million")
    void rupeesToCrore() {
        assertEquals(new BigDecimal("1.00"), toCrore(new BigDecimal("10000000"), 3));
        assertEquals(new BigDecimal("1250.08"), toCrore(new BigDecimal("12500750000"), 3));
    }

    @Test
    @DisplayName("conversion rounds half-up rather than truncating")
    void roundingIsHalfUp() {
        // Truncation would bias every converted figure downwards, and on a cumulative series
        // that bias compounds instead of cancelling.
        assertEquals(new BigDecimal("0.01"), toCrore(new BigDecimal("50000"), 3));
        assertEquals(new BigDecimal("1.24"), toCrore(new BigDecimal("123.5"), 2));
        assertEquals(new BigDecimal("1.23"), toCrore(new BigDecimal("123.4"), 2));
    }

    @Test
    @DisplayName("a negative net - net selling - converts correctly")
    void negativeFlows() {
        // FII net investment is routinely negative, and must not be clamped or treated as bad.
        assertEquals(new BigDecimal("-520.50"), toCrore(new BigDecimal("-520.50"), 1));
        assertEquals(new BigDecimal("-125.00"), toCrore(new BigDecimal("-12500"), 2));
    }

    @Test
    @DisplayName("an unknown unit is treated as crore rather than silently scaling")
    void unknownUnitDoesNotScale() {
        // Guessing a scale would be worse than assuming the common case: a wrongly divided
        // figure is off by a factor of 100 and looks plausible.
        assertEquals(new BigDecimal("42.00"), toCrore(new BigDecimal("42"), 99));
    }

    @Test
    @DisplayName("null stays null - a missing figure is not zero")
    void nullIsNotZero() {
        assertNull(toCrore(null, 1));
        assertNull(toCrore(null, 3));
    }

    @Test
    @DisplayName("large values keep full precision, not scientific notation")
    void largeValues() {
        assertEquals(new BigDecimal("999999.99"), toCrore(new BigDecimal("999999.99"), 1));
    }

    // ───────────────────────── storage formatting ─────────────────────────

    @Test
    @DisplayName("sizes read in the unit a person would use")
    void storageUnits() {
        assertEquals("0 B", human(0));
        assertEquals("0 B", human(-1));
        assertEquals("512 B", human(512));
        assertEquals("2 KB", human(2048));
        assertEquals("1 MB", human(1_048_576));
        assertEquals("413 MB", human(433_061_888L));
        assertEquals("1.9 GB", human(2_029_372_047L));
    }
}
