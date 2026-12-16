package com.traderakshak.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MarketBackupFileTest {

    @TempDir Path dir;
    private final byte[] key = new byte[32];

    @Test
    void rowsComeBackExactlyIncludingNullsQuotesAndNewLines() throws Exception {
        MarketBackupFile codec = new MarketBackupFile(key);
        Path f = dir.resolve("a.trb");
        List<List<String>> rows = new ArrayList<>();
        rows.add(Arrays.asList("1", "RELIANCE", null, ""));
        rows.add(Arrays.asList("2", "say \"hi\", then\nnew line", "{\"a\":1}", "₹ 12.5"));
        for (int i = 3; i < 5000; i++) rows.add(Arrays.asList(String.valueOf(i), "S" + i, String.valueOf(i * 1.5), null));
        String sha;
        try (var w = codec.write(f)) {
            w.header(List.of("id", "symbol", "close", "note"));
            for (var r : rows) w.row(r);
            w.close();
            sha = w.sha256();
            assertEquals(rows.size(), w.rows());
        }
        var check = codec.check(f);
        assertTrue(check.authentic());
        assertEquals(sha, check.sha256());
        List<List<String>> back = new ArrayList<>();
        assertEquals(rows.size(), codec.read(f, (cols, v) -> { assertEquals(List.of("id", "symbol", "close", "note"), cols); back.add(v); }));
        assertEquals(rows, back);
        assertFalse(new String(Files.readAllBytes(f), java.nio.charset.StandardCharsets.ISO_8859_1).contains("RELIANCE"), "the file is encrypted");
    }

    @Test
    void aChangedByteOrAnotherKeyIsCaught() throws Exception {
        Path f = dir.resolve("b.trb");
        try (var w = new MarketBackupFile(key).write(f)) { w.header(List.of("id")); w.row(List.of("1")); }
        byte[] other = new byte[32]; other[0] = 1;
        assertFalse(new MarketBackupFile(other).check(f).authentic());
        byte[] b = Files.readAllBytes(f);
        b[25] ^= 1;
        Files.write(f, b);
        assertFalse(new MarketBackupFile(key).check(f).authentic());
    }

    @Test
    void csvReaderKeepsNullAndEmptyApart() throws Exception {
        var r = new StringReader("\"a\",,\"\"\n\"x\"\"y\",\"1,2\",\n");
        assertEquals(Arrays.asList("a", null, ""), MarketBackupFile.next(r));
        assertEquals(Arrays.asList("x\"y", "1,2", null), MarketBackupFile.next(r));
        assertNull(MarketBackupFile.next(r));
    }

    @Test
    void insertSqlRefusesColumnsTheTableDoesNotHave() {
        var types = new java.util.LinkedHashMap<String, String>();
        types.put("trade_date", "date"); types.put("sector", "text");
        assertEquals("INSERT INTO \"t\" (\"trade_date\", \"sector\") VALUES (CAST(? AS date), CAST(? AS text)) ON CONFLICT DO NOTHING",
            MarketBackupService.insertSql("t", List.of("trade_date", "sector"), types));
        assertThrows(IllegalStateException.class, () -> MarketBackupService.insertSql("t", List.of("sector; DROP TABLE x"), types));
    }
}
