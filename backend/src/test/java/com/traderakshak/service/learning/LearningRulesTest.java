package com.traderakshak.service.learning;

import com.traderakshak.service.support.SupportException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Phase 7 learning and fee rules that need no database. */
class LearningRulesTest {

    @Test
    void lessonLinksMustBeHttps() {
        assertEquals("https://youtu.be/abc", LearningService.link("https://youtu.be/abc", "Link"));
        assertNull(LearningService.link("  ", "Link"));
        assertThrows(SupportException.class, () -> LearningService.link("http://example.com/x", "Link"));
        assertThrows(SupportException.class, () -> LearningService.link("javascript:alert(1)", "Link"));
        assertThrows(SupportException.class, () -> LearningService.link("https://x.com/\"><script>", "Link"));
    }

    @Test
    void textIsTrimmedAndBounded() {
        assertEquals("ab", LearningService.text(" a\u0007b ", 10, "T", true));
        assertThrows(SupportException.class, () -> LearningService.text("", 10, "T", true));
        assertThrows(SupportException.class, () -> LearningService.text("x".repeat(11), 10, "T", false));
    }

    @Test
    void datesAreIso() {
        assertEquals("2026-12-16", LearningService.date("2026-12-16", "D"));
        assertThrows(SupportException.class, () -> LearningService.date("16-12-2026", "D"));
    }

    @Test
    void csvCellsCannotRunFormulas() {
        assertEquals("\"'=HYPERLINK(1)\"", FeeRecordService.cell("=HYPERLINK(1)"));
        assertEquals("\"'+91\"", FeeRecordService.cell("+91"));
        assertEquals("\"-5\"", FeeRecordService.cell(-5));
        assertEquals("\"a \"\"b\"\"\"", FeeRecordService.cell("a \"b\""));
        assertEquals("\"\"", FeeRecordService.cell(null));
    }
}
