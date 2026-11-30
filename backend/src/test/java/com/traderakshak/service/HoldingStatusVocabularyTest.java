package com.traderakshak.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The machine codes and the words on screen must stay one vocabulary.
 *
 * <p>Two had grown independently: the table rows carry holding_status codes, the bar-chart rows
 * carry the four display strings the spec names. Neither was ever shown - the component reads
 * neither key - so every state rendered as an empty cell, which is the same thing a missing
 * value looks like. A mapping is only worth having if it cannot silently lose a case, so each
 * code is pinned here and an unknown one must return null rather than borrow a neighbour's label.
 */
class HoldingStatusVocabularyTest {

    @Test
    @DisplayName("every holding_status code has the spec's wording")
    void everyCodeMaps() {
        assertEquals("Entry Price Unavailable",
            StockTrackerService.holdingStatusLabel("ENTRY_PRICE_UNAVAILABLE"));
        assertEquals("Exit Price Pending",
            StockTrackerService.holdingStatusLabel("EXIT_PENDING"));
        assertEquals("Exit Price Unavailable",
            StockTrackerService.holdingStatusLabel("EXIT_PRICE_UNAVAILABLE"));
        assertEquals("Return Available",
            StockTrackerService.holdingStatusLabel("SETTLED"));
    }

    @Test
    @DisplayName("an unknown code is absent, never mislabelled")
    void unknownCodeIsNull() {
        assertNull(StockTrackerService.holdingStatusLabel("SOMETHING_NEW"),
            "a new state must show as absent rather than wear another state's label");
        assertNull(StockTrackerService.holdingStatusLabel(null));
    }

    @Test
    @DisplayName("the labels are exactly the four the bar-chart rows use")
    void vocabulariesAgree() {
        // If these ever diverge, one section says "Exit Price Pending" and the other says
        // something else for the identical situation on the identical stock.
        assertEquals(StockTrackerService.RS_ENTRY_UNAVAILABLE,
            StockTrackerService.holdingStatusLabel("ENTRY_PRICE_UNAVAILABLE"));
        assertEquals(StockTrackerService.RS_EXIT_PENDING,
            StockTrackerService.holdingStatusLabel("EXIT_PENDING"));
        assertEquals(StockTrackerService.RS_EXIT_UNAVAILABLE,
            StockTrackerService.holdingStatusLabel("EXIT_PRICE_UNAVAILABLE"));
        assertEquals(StockTrackerService.RS_AVAILABLE,
            StockTrackerService.holdingStatusLabel("SETTLED"));
    }
}
