package com.traderakshak.service.telegram;

import com.traderakshak.service.telegram.TelegramMessages.StockLine;
import com.traderakshak.service.telegram.TelegramMessages.WeeklyLine;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class TelegramMessagesTest {

    static final LocalDate D = LocalDate.of(2026, 12, 16);
    static final Pattern BANNED = Pattern.compile("(?i)\\b(buy|sell|target|stop[\\s-]?loss)\\b");

    @Test
    void dailyHasNoteDateAndEachStock() {
        List<String> m = TelegramMessages.daily(null, D, List.of(new StockLine("EPack Prefab Technologies", "EPACKPEB", "15:15", 213.27)), false);
        assertEquals(1, m.size());
        String t = m.get(0);
        assertTrue(t.startsWith(TelegramMessages.DEFAULT_NOTE + "\n\nDate: 16 Dec 2026"));
        assertTrue(t.contains("1) Stock name: EPack Prefab Technologies\n   Symbol: EPACKPEB\n   Time: 15:15 IST\n   Price: Rs. 213.27"));
    }

    @Test
    void splitsAtTwentyStocks() {
        List<StockLine> s = new ArrayList<>();
        for (int i = 0; i < 45; i++) s.add(new StockLine("Co " + i, "SYM" + i, "15:15", 100.0 + i));
        List<String> m = TelegramMessages.daily("Note", D, s, false);
        assertEquals(3, m.size());
        assertTrue(m.get(0).contains("(Part 1 of 3)") && m.get(0).contains("20) Stock name") && !m.get(0).contains("21) Stock name"));
        assertTrue(m.get(2).contains("45) Stock name"));
        m.forEach(x -> assertTrue(x.startsWith("Note\n\nDate: 16 Dec 2026"), "every part opens with the note"));
    }

    @Test
    void emptyDayPostsOnlyWhenSwitchedOn() {
        assertTrue(TelegramMessages.daily("N", D, List.of(), false).isEmpty());
        assertEquals(List.of("N\n\nDate: 16 Dec 2026\n\nNo stock today"), TelegramMessages.daily("N", D, List.of(), true));
    }

    @Test
    void noBannedWordInStockDetails() {
        // A company name carrying a banned word is shown by its symbol.
        List<String> m = TelegramMessages.daily("N", D, List.of(new StockLine("Target Sell Industries", "TSI", "15:15", 10.0)), false);
        String details = m.get(0).substring(m.get(0).indexOf("1) "));
        assertFalse(BANNED.matcher(details).find(), details);
        assertTrue(details.contains("Stock name: TSI"));
    }

    @Test
    void missingPriceIsSaidNotGuessed() {
        String t = TelegramMessages.daily("N", D, List.of(new StockLine("A", "A", null, null)), false).get(0);
        assertTrue(t.contains("Time: not available") && t.contains("Price: not available"));
    }

    @Test
    void indianGrouping() {
        assertEquals("Rs. 1,23,456.50", TelegramMessages.price(123456.5));
    }

    @Test
    void weeklyCountsEveryStockAndTotals() {
        LocalDate fri = LocalDate.of(2026, 12, 18);
        List<String> m = TelegramMessages.weekly("N", fri.minusDays(11), fri.minusDays(7), fri, List.of(
            new WeeklyLine("A", "A", D, 100.0, 110.0, fri),
            new WeeklyLine("B", "B", D, 100.0, 95.0, fri.minusDays(1)),
            new WeeklyLine("C", "C", D, 100.0, null, null)), false);
        String t = m.get(0);
        assertTrue(t.contains("Return: +10.00%") && t.contains("Return: -5.00%") && t.contains("Return: not available"));
        assertTrue(t.contains("Friday close: Rs. 95.00 (17 Dec 2026)"), "a holiday close says which day it is from");
        assertTrue(t.endsWith("Total: 3 stocks | Positive: 1 | Negative: 1 | Not available: 1"));
        assertFalse(BANNED.matcher(t.substring(t.indexOf("1) "))).find());
    }
}
