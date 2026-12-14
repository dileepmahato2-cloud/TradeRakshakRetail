package com.traderakshak.service;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class JournalUploadServiceTest {

    @Test
    void templateRoundTripsToOneValidExampleRow() throws Exception {
        byte[] xlsx = new JournalUploadService(null).template();
        List<Map<String, Object>> rows = JournalUploadService.parse("t.xlsx", xlsx);
        assertEquals(1, rows.size(), "only the example row");
        Map<String, Object> r = rows.get(0);
        assertEquals("RELIANCE", r.get("symbol"));
        assertEquals("2026-12-01", r.get("entryDate"));
        assertEquals(2, r.get("_row"));
        assertNull(JournalUploadService.check(r));
    }

    @Test
    void csvWithReorderedHeadersCommasAndIndianDates() throws Exception {
        String csv = "Entry Remark,symbol,QUANTITY *,Entry Price,Exit Price,Entry Date,Exit Date\n"
                   + "test,tcs,5,\"3,250.50\",,05/12/2026,\n"
                   + ",,,,,,\n"
                   + "x,INFY,2.5,100,90,2026-12-05,2026-12-01\n";
        List<Map<String, Object>> rows = JournalUploadService.parse("t.csv", csv.getBytes(StandardCharsets.UTF_8));
        assertEquals(2, rows.size(), "the blank line is skipped");
        assertEquals("TCS", rows.get(0).get("symbol"));
        assertEquals("2026-12-05", rows.get(0).get("entryDate"), "day-first date normalised");
        assertNull(JournalUploadService.check(rows.get(0)));
        String bad = JournalUploadService.check(rows.get(1));
        assertNotNull(bad);
        assertTrue(bad.contains("whole number"), bad);
        assertTrue(bad.contains("Exit Date is before Entry Date"), bad);
        assertEquals(4, rows.get(1).get("_row"), "row numbers follow the file");
    }

    @Test
    void missingRequiredAndBadChoices() {
        Map<String, Object> r = new java.util.LinkedHashMap<>(Map.of(
            "symbol", "SBIN", "quantity", "10", "buyPrice", "0", "tradingMode", "LIVE", "productType", "MTF"));
        String bad = JournalUploadService.check(r);
        assertTrue(bad.contains("Entry Price must be above 0"), bad);
        assertTrue(bad.contains("PAPER or REAL"), bad);
        assertTrue(bad.contains("DELIVERY or INTRADAY"), bad);
        assertTrue(bad.contains("Entry Remark is required"), bad);
    }

    @Test
    void aFileWithoutTheHeadersIsRefused() {
        Exception e = assertThrows(IllegalArgumentException.class,
            () -> JournalUploadService.parse("t.csv", "a,b,c\n1,2,3\n".getBytes(StandardCharsets.UTF_8)));
        assertTrue(e.getMessage().contains("template"));
    }
}
