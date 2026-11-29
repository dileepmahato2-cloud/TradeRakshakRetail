package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.traderakshak.service.ManualDataService.splitCsv;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The CSV line splitter behind bulk upload.
 *
 * <p>Hand-rolled rather than {@code split(",")} because the failures this prevents all look
 * like data problems and are not: a quoted company name containing a comma shifts every column
 * after it, so the row fails validation for a reason that has nothing to do with the figures,
 * and an invisible byte-order mark makes the first header unmatchable so EVERY row in the file
 * reports a missing symbol.
 */
class ManualCsvParsingTest {

    @Test
    @DisplayName("a plain line splits on commas")
    void plainLine() {
        assertEquals(List.of("NSE", "RELIANCE", "2026-11-23", "1d"),
            splitCsv("NSE,RELIANCE,2026-11-23,1d"));
    }

    @Test
    @DisplayName("a quoted field keeps its commas instead of shifting every later column")
    void quotedComma() {
        List<String> cells = splitCsv("NSE,\"MAHINDRA & MAHINDRA, LTD\",105.5,2026-11-23");
        assertEquals(4, cells.size(), "the quoted comma must not create a fifth column");
        assertEquals("MAHINDRA & MAHINDRA, LTD", cells.get(1));
        assertEquals("105.5", cells.get(2),
            "the price must still land in the price column");
    }

    @Test
    @DisplayName("a doubled quote inside a quoted field becomes one quote")
    void escapedQuote() {
        List<String> cells = splitCsv("NSE,\"5\"\" PIPE CO\",99");
        assertEquals(3, cells.size());
        assertEquals("5\" PIPE CO", cells.get(1));
    }

    @Test
    @DisplayName("a byte-order mark is stripped, so the first header still matches")
    void bomStripped() {
        List<String> cells = splitCsv("﻿exchange,symbol,trade_date");
        assertEquals("exchange", cells.get(0),
            "a BOM is invisible; left in place it makes every row report a missing symbol");
    }

    @Test
    @DisplayName("empty cells are preserved so columns stay aligned")
    void emptyCells() {
        List<String> cells = splitCsv("NSE,RELIANCE,,1d,,105");
        assertEquals(6, cells.size(), "dropping blanks would shift every later column");
        assertEquals("", cells.get(2));
        assertEquals("", cells.get(4));
        assertEquals("105", cells.get(5));
    }

    @Test
    @DisplayName("a trailing comma yields a final empty cell, not a dropped one")
    void trailingComma() {
        assertEquals(List.of("a", "b", ""), splitCsv("a,b,"));
    }

    @Test
    @DisplayName("surrounding whitespace is trimmed, which is what spreadsheets leave behind")
    void whitespaceTrimmed() {
        assertEquals(List.of("NSE", "RELIANCE", "105.5"), splitCsv(" NSE , RELIANCE , 105.5 "));
    }

    @Test
    @DisplayName("null and empty input do not throw")
    void degenerateInput() {
        assertTrue(splitCsv(null).isEmpty());
        assertEquals(List.of(""), splitCsv(""));
    }

    @Test
    @DisplayName("a quoted field containing a newline-free semicolon or tab is left alone")
    void otherDelimitersAreData() {
        List<String> cells = splitCsv("NSE,\"A;B\tC\",1");
        assertEquals(3, cells.size());
        assertEquals("A;B\tC", cells.get(1),
            "only the comma separates columns - anything else inside a field is data");
    }
}
