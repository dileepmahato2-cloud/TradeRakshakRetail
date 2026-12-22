package com.traderakshak.service.mcap;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The spec's LLD test cases that can run without a database or network (T-numbers from the spec).
 * The numbers here only exercise the rules; the real-file checks run against NSE's own files separately.
 */
class McapRulesTest {

    static final String HEAD = "Trade Date,Symbol,Series,Security Name,Category,Last Trade Date,Face Value(Rs.),Issue Size,Close Price/Paid up value(Rs.),Market Cap(Rs.)\n";
    static final LocalDate D = LocalDate.of(2026, 12, 4);
    static final List<String> SERIES = List.of("EQ", "BE", "BZ");
    static final BigDecimal TOL = new BigDecimal("0.01"), MOVE = new BigDecimal("25");

    static byte[] csv(String... lines) { return (HEAD + String.join("\n", lines) + "\n").getBytes(StandardCharsets.UTF_8); }

    static McapRules.Day build(byte[] file, Map<String, String> isins) {
        return McapRules.build(McapFiles.parseMcap(file, D), isins, null, SERIES, TOL, MOVE, Map.of());
    }

    @Test
    void headersAreMatchedWithoutCaseSpacesBracketsOrTextAfterASlash() {
        assertEquals("closeprice", McapFiles.normalise("Close Price/Paid up value(Rs.)"));
        assertEquals("marketcap", McapFiles.normalise(" Market Cap (Rs.) "));
        assertEquals("issuesize", McapFiles.normalise("ISSUE SIZE"));
        assertEquals("tradedate", McapFiles.normalise("\uFEFFTrade Date"));
    }

    @Test
    void t01_marketCapIsCloseTimesIssuedSharesInCrore() {
        McapRules.Day d = build(csv("04 Dec 2026,AAA,EQ,A Ltd,Listed,04 Dec 2026,10,1000000000,1341.60,1341600000000"),
            Map.of("AAA", "INE000A01011"));
        McapRules.Record r = d.records().get(0);
        assertEquals(0, new BigDecimal("1341600000000").compareTo(r.mcapRs()));
        assertEquals(0, new BigDecimal("134160").compareTo(McapRules.crore(r.mcapRs())));   // Rs 1,34,160 crore
        assertEquals(0, r.diffPct().signum());
        assertEquals(0, d.sourceFailures());
    }

    @Test
    void t02_wrongTradeDateIsRefusedWithE101() {
        McapFiles.FileError e = assertThrows(McapFiles.FileError.class,
            () -> McapFiles.parseMcap(csv("03 Dec 2026,AAA,EQ,A,Listed,03 Dec 2026,10,100,5,500"), D));
        assertEquals("E101", e.code);
    }

    @Test
    void t03_missingColumnIsRefusedWithE102() {
        byte[] noIssue = "Trade Date,Symbol,Series,Close Price,Market Cap\n04 Dec 2026,AAA,EQ,5,500\n".getBytes(StandardCharsets.UTF_8);
        McapFiles.FileError e = assertThrows(McapFiles.FileError.class, () -> McapFiles.parseMcap(noIssue, D));
        assertEquals("E102", e.code);
    }

    @Test
    void t04_differenceAboveTolerance_failsTheRecordWithE301_butWithinPasses() {
        // 0.009% off passes, 0.02% off fails.
        McapRules.Day d = build(csv(
            "04 Dec 2026,OK,EQ,Ok,Listed,04 Dec 2026,1,1000000,100,99991000",
            "04 Dec 2026,BAD,EQ,Bad,Listed,04 Dec 2026,1,1000000,100,99980000"),
            Map.of("OK", "INE000A01011", "BAD", "INE000B01011"));
        assertEquals(1, d.sourceFailures());
        assertTrue(d.issues().stream().anyMatch(i -> i.code().equals("E301") && i.symbol().equals("BAD") && !i.passed()));
        assertTrue(d.issues().stream().noneMatch(i -> i.code().equals("E301") && i.symbol().equals("OK")));
    }

    @Test
    void t05_seriesAreNeverAddedTogether_oneFigurePerIsin() {
        McapRules.Day d = build(csv(
            "04 Dec 2026,AAA,EQ,A,Listed,04 Dec 2026,1,1000,10,10000",
            "04 Dec 2026,AAA,BE,A,Listed,04 Dec 2026,1,1000,10,10000"),
            Map.of("AAA", "INE000A01011"));
        assertEquals(1, d.records().size());
        assertEquals("EQ", d.records().get(0).series());
        assertEquals(0, new BigDecimal("10000").compareTo(d.records().get(0).mcapRs()));
    }

    @Test
    void t06_otherSeriesAndPermittedSecuritiesAreOutOfScope() {
        McapRules.Day d = build(csv(
            "04 Dec 2026,AAA,EQ,A,Listed,04 Dec 2026,1,1000,10,10000",
            "04 Dec 2026,SME1,SM,S,Listed,04 Dec 2026,1,1000,10,10000",
            "04 Dec 2026,PER,EQ,P,Permitted to trade,04 Dec 2026,1,1000,10,10000"),
            Map.of("AAA", "INE000A01011", "SME1", "INE000S01011", "PER", "INE000P01011"));
        assertEquals(1, d.inScope());
        assertEquals(1, d.records().size());
    }

    @Test
    void t07_unknownSymbolIsLeftOutWithE202_andCountsAgainstCoverage() {
        McapRules.Day d = build(csv(
            "04 Dec 2026,AAA,EQ,A,Listed,04 Dec 2026,1,1000,10,10000",
            "04 Dec 2026,NEW,EQ,N,Listed,04 Dec 2026,1,1000,10,10000"),
            Map.of("AAA", "INE000A01011"));
        assertEquals(1, d.records().size());
        assertEquals(0, new BigDecimal("50.000").compareTo(d.coveragePct()));
        assertTrue(d.issues().stream().anyMatch(i -> i.code().equals("E202")));
    }

    @Test
    void t08_missingPriceOrSharesIsLeftOutWithE201() {
        McapRules.Day d = build(csv("04 Dec 2026,AAA,EQ,A,Listed,04 Dec 2026,1,,10,10000"), Map.of("AAA", "INE000A01011"));
        assertTrue(d.records().isEmpty());
        assertTrue(d.issues().stream().anyMatch(i -> i.code().equals("E201")));
    }

    @Test
    void t09_largeOneDayMoveIsFlaggedW401_forReview() {
        McapFiles.McapFile f = McapFiles.parseMcap(csv("04 Dec 2026,AAA,EQ,A,Listed,04 Dec 2026,1,1000,10,10000"), D);
        McapRules.Day d = McapRules.build(f, Map.of("AAA", "INE000A01011"), null, SERIES, TOL, MOVE,
            Map.of("INE000A01011", new BigDecimal("5000")));
        assertTrue(d.issues().stream().anyMatch(i -> i.code().equals("W401") && i.passed()));
    }

    @Test
    void t10_ranksUseUnroundedAverages_1to100Large_101to250Mid_restSmall() {
        List<McapRules.Average> a = new ArrayList<>();
        for (int i = 0; i < 300; i++)
            a.add(new McapRules.Average(String.format("INE%09d", i), "S" + i, null, BigDecimal.valueOf(100000 - i).add(new BigDecimal("0.004")), 1, "DAILY_PRICE"));
        // Two companies that round to the same two decimals still rank by the unrounded value.
        a.add(new McapRules.Average("INEZZZ000001", "X", null, new BigDecimal("50000.0049"), 1, "DAILY_PRICE"));
        a.add(new McapRules.Average("INEZZZ000002", "Y", null, new BigDecimal("50000.0041"), 1, "DAILY_PRICE"));
        List<McapRules.Ranked> r = McapRules.rank(a);
        assertEquals("LARGE", r.get(99).category());
        assertEquals("MID", r.get(100).category());
        assertEquals("MID", r.get(249).category());
        assertEquals("SMALL", r.get(250).category());
        assertEquals(100, r.stream().filter(x -> x.category().equals("LARGE")).count());
        assertEquals(150, r.stream().filter(x -> x.category().equals("MID")).count());
        int x = r.stream().filter(q -> q.avg().symbol().equals("X")).findFirst().orElseThrow().rank();
        int y = r.stream().filter(q -> q.avg().symbol().equals("Y")).findFirst().orElseThrow().rank();
        assertEquals(x + 1, y);
    }

    @Test
    void t11_periodsAreJanuaryToJuneAndJulyToDecember() {
        assertEquals(LocalDate.of(2026, 1, 1), McapRules.periodStart(LocalDate.of(2026, 6, 30)));
        assertEquals(LocalDate.of(2026, 7, 1), McapRules.periodStart(LocalDate.of(2026, 7, 1)));
        assertEquals(LocalDate.of(2026, 7, 1), McapRules.periodStart(D));
    }

    @Test
    void t12_theMarketCapFileIsReadFromInsideNsePrZip() throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(bo)) {
            z.putNextEntry(new ZipEntry("Pd041226.csv")); z.write("x".getBytes()); z.closeEntry();
            z.putNextEntry(new ZipEntry("MCAP04122026.csv")); z.write(csv("04 Dec 2026,AAA,EQ,A,Listed,04 Dec 2026,1,1000,10,10000")); z.closeEntry();
        }
        byte[] inner = McapFiles.mcapFromPrZip(bo.toByteArray());
        assertEquals(D, McapFiles.parseMcap(inner, null).tradeDate());
        assertEquals(McapFiles.Kind.PR_ZIP, McapFiles.kindOf("PR041226.zip"));
        assertEquals(D, McapFiles.dateFromName("PR041226.zip"));
        assertEquals(D, McapFiles.dateFromName("MCAP04122026.csv"));
        assertEquals(D, McapFiles.dateFromName("sec_bhavdata_full_04122026.csv"));
    }

    @Test
    void t13_independentCloseFromBhavcopyIsComparedAndDifferencesFlagged() {
        byte[] bhav = (" SYMBOL, SERIES, DATE1, PREV_CLOSE, CLOSE_PRICE\nAAA, EQ, 04-Dec-2026, 9.5, 10.5\n").getBytes(StandardCharsets.UTF_8);
        McapFiles.BhavFile b = McapFiles.parseBhav(bhav, D);
        McapRules.Day d = McapRules.build(McapFiles.parseMcap(csv("04 Dec 2026,AAA,EQ,A,Listed,04 Dec 2026,1,1000,10,10000"), D),
            Map.of("AAA", "INE000A01011"), b, SERIES, TOL, MOVE, Map.of());
        assertEquals(0, new BigDecimal("10.5").compareTo(d.records().get(0).bhavClose()));
        assertTrue(d.issues().stream().anyMatch(i -> i.code().equals("W402")));
    }

    @Test
    void numbersWithIndianCommasAreRead() {
        assertEquals(0, new BigDecimal("1671945.16").compareTo(McapFiles.number("16,71,945.16")));
        assertNull(McapFiles.number("-"));
    }
}
