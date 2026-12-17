package com.traderakshak.service.qsw;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class QswMessagesTest {

    static final LocalDate DAY = LocalDate.of(2026, 12, 17);

    @Test void theAgreedFormat() {
        List<String> p = QswMessages.parts(DAY, "Low RSI", List.of(new QswMessages.Line("Sample Company A", "SAMPLEA", "15:40", 1234.5)), false);
        assertEquals(1, p.size());
        assertEquals("This is not a buy or sell call. It is only for education purpose.\n\nDate: 17 Dec 2026\nStrategy: Low RSI\n\n"
            + "1) Stock name: Sample Company A\n   Symbol: SAMPLEA\n   Time: 15:40 IST\n   Price: Rs. 1,234.50", p.get(0));
        assertNull(QswMessages.bannedWord(p.get(0)), "the disclaimer itself is allowed");
    }

    @Test void twentyStocksPerMessageNumberedThrough() {
        List<QswMessages.Line> lines = new ArrayList<>();
        for (int i = 1; i <= 45; i++) lines.add(new QswMessages.Line("Co " + i, "S" + i, "10:00", 10.0 + i));
        List<String> p = QswMessages.parts(DAY, "X", lines, false);
        assertEquals(3, p.size());
        assertTrue(p.get(1).contains("Part 2 of 3") && p.get(1).contains("21) Stock name: Co 21") && !p.get(1).contains("41)"));
        assertTrue(p.get(2).startsWith(QswMessages.DISCLAIMER));
    }

    @Test void emptyPostsNothingOrNoStockToday() {
        assertTrue(QswMessages.parts(DAY, "X", List.of(), false).isEmpty());
        assertTrue(QswMessages.parts(DAY, "X", List.of(), true).get(0).endsWith("No stock today"));
    }

    @Test void bannedWords() {
        assertEquals("Buy", QswMessages.bannedWord(QswMessages.DISCLAIMER + "\nStrategy: Buy the dip"));
        assertEquals("stop-loss", QswMessages.bannedWord("with stop-loss"));
        assertEquals("Target", QswMessages.bannedWord("Target 500"));
        assertNull(QswMessages.bannedWord("Sellwin Traders? no: Sellwin is one word"));
    }

    @Test void indianGrouping() {
        assertEquals("12,34,567.00", QswMessages.rupees(1234567));
        assertEquals("999.90", QswMessages.rupees(999.9));
    }
}
