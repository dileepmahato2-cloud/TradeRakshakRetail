package com.traderakshak.service.qsw;

import com.traderakshak.service.qsw.QswRules.Type;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class QswFileTest {

    static byte[] b(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    @Test void readsAGoodCsvWithTypesAndSkipsEmptyRows() {
        QswFile.Parsed p = QswFile.read("list.csv", b("Symbol,Stock Name,Price,Sector,Volume\r\nabc,ABC Ltd,\"1,234.50\",Banking,1250000\r\n,,,,\r\nXYZ,XYZ Ltd,99,IT,12%\r\n"));
        assertTrue(p.ok(), p.errors().toString());
        assertEquals(3, p.rowsRead());
        assertEquals(2, p.rows().size());
        assertEquals(java.util.List.of(3), p.skipped());
        assertEquals("ABC", p.rows().get(0).values().get("Symbol"));
        assertEquals(1234.5, p.rows().get(0).values().get("Price"));
        assertEquals(Type.TEXT, p.columns().get(3).type());
        assertEquals(Type.NUMBER, p.columns().get(4).type());
    }

    @Test void listsEveryProblemWithItsRow() {
        QswFile.Parsed p = QswFile.read("list.csv", b("Symbol,Stock Name,Price,RSI\nAAA,A,10,40\nBBB,B,abc,41\nAAA,A2,12,42\nCCC,,5,43\nDDD,D,7,44\nEEE,E,8,45\nFFF,F,9,oops\n"));
        assertFalse(p.ok());
        String all = String.join("\n", p.errors());
        assertTrue(all.contains("Row 3, Price: \"abc\" is not a number"), all);
        assertTrue(all.contains("Row 5: Stock Name is empty"), all);
        // Since 2026-12-17 these two are warnings, not errors: a repeated symbol keeps the latest row,
        // and a non-number in a number column (other than Price) is read as empty.
        String warn = String.join("\n", p.warnings());
        assertTrue(warn.contains("Row 4: AAA appears again (also on row 2); row 4 is used"), warn);
        assertTrue(warn.contains("Row 8, RSI: \"oops\" is not a number"), warn);
        assertFalse(all.contains("appears again") || all.contains("oops"), all);
    }

    @Test void refusesMissingRequiredColumns() {
        QswFile.Parsed p = QswFile.read("list.csv", b("Ticker,Price\nAAA,10\n"));
        assertFalse(p.ok());
        assertTrue(p.errors().get(0).contains("Symbol, Stock Name"), p.errors().toString());
    }

    @Test void doesNotTrustTheFileName() {
        assertFalse(QswFile.read("list.xlsx", b("Symbol,Stock Name,Price\nA,B,1\n")).ok());
        assertFalse(QswFile.read("list.csv", new byte[]{'P', 'K', 3, 4, 0, 0, 0}).ok());
        assertFalse(QswFile.read("list.exe", b("x")).ok());
        assertTrue(QswFile.read("list.xls", new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, 0, 0, 0, 0, 0}).errors().get(0).contains("Only Excel"));
        assertFalse(QswFile.read("list.csv", new byte[]{'S', (byte) 0xFF, (byte) 0xFE, 'x'}).ok(), "not UTF-8");
        assertFalse(QswFile.read("list.csv", new byte[0]).ok());
        assertFalse(QswFile.read("list.csv", new byte[(int) QswFile.MAX_BYTES + 1]).ok());
    }

    @Test void theTemplateReadsBackClean() {
        QswFile.Parsed p = QswFile.read("t.xlsx", QswFile.template());
        assertTrue(p.ok(), p.errors().toString());
        assertEquals(3, p.rows().size());
        assertEquals("Symbol", p.symbolColumn());
        assertEquals(Type.NUMBER, p.columns().stream().filter(c -> c.name().equals("Volume")).findFirst().orElseThrow().type());
    }

    @Test void readsNumbers() {
        assertEquals(1234.5, QswFile.number("1,234.50"));
        assertEquals(12.0, QswFile.number("12%"));
        assertEquals(250.0, QswFile.number("Rs. 250"));
        assertNull(QswFile.number("=1+1"));
        assertNull(QswFile.number("12abc"));
    }
}
