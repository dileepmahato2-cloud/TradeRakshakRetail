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

    /**
     * Rows copied from NSE's real files for 4 Dec 2026 (PR041226.zip). The market-cap file prints close 47.45 for
     * 21STCENMGM, but NSE's market cap (49,80,15,000) is 10,500,000 x 47.43, the official close in the zip's pd file.
     */
    @Test
    void t13_officialCloseFromThePricesFileIsTheOneNseUses() {
        byte[] pd = ("MKT,SERIES,SYMBOL,SECURITY,PREV_CL_PR,OPEN_PRICE,HIGH_PRICE,LOW_PRICE,CLOSE_PRICE,NET_TRDVAL\n"
            + "Y, , ,Nifty 50,     25648.50,     25677.65,     25802.65,     25457.15,     25698.90,1151788487189.08\n"
            + "N,BE,21STCENMGM,21ST CENTURY MGMT SERVICE,        47.53,        47.01,        48.00,        47.00,        47.43,  108141.54\n")
            .getBytes(StandardCharsets.UTF_8);
        McapFiles.BhavFile b = McapFiles.parseBhav(pd, D);
        String row = "04 DEC 2026,21STCENMGM,BE,21ST CENTURY MGMT SERVICE,Listed    ,04 DEC 2026,10.00,10500000,47.45,498015000.00";
        McapRules.Day withOfficial = McapRules.build(McapFiles.parseMcap(csv(row), D), Map.of("21STCENMGM", "INE253B01015"), b, SERIES, TOL, MOVE, Map.of());
        assertEquals(0, new BigDecimal("47.43").compareTo(withOfficial.records().get(0).close()));
        assertEquals(0, withOfficial.sourceFailures());
        McapRules.Day printedOnly = McapRules.build(McapFiles.parseMcap(csv(row), D), Map.of("21STCENMGM", "INE253B01015"), null, SERIES, TOL, MOVE, Map.of());
        assertEquals(1, printedOnly.sourceFailures(), "the printed close is 0.042% off NSE's figure");
    }

    /** CURAA (real row, 4 Dec 2026) last traded on 3 Dec, so it is not in that day's prices file. */
    @Test
    void t14_untradedSecurityUsesOurEarlierCloseOrIsOnlyAWarning() {
        byte[] pd = "MKT,SERIES,SYMBOL,SECURITY,CLOSE_PRICE\nN,EQ,OTHER,OTHER LTD,1.00\n".getBytes(StandardCharsets.UTF_8);
        McapFiles.BhavFile b = McapFiles.parseBhav(pd, D);
        McapFiles.McapFile f = McapFiles.parseMcap(csv(curaaRow()), D);
        McapRules.Day warned = McapRules.build(f, Map.of("CURAA", "INE000C01010"), b, SERIES, TOL, MOVE, Map.of(), (i, d) -> null);
        assertEquals(0, warned.sourceFailures());
        assertTrue(warned.issues().stream().anyMatch(i -> i.code().equals("W403")));
        BigDecimal implied = f.rows().get(0).marketCapRs().divide(f.rows().get(0).issueSize(), McapRules.MC);
        McapRules.Day fixed = McapRules.build(f, Map.of("CURAA", "INE000C01010"), b, SERIES, TOL, MOVE, Map.of(),
            (i, d) -> d.equals(java.time.LocalDate.of(2026, 12, 3)) ? implied : null);
        assertTrue(fixed.issues().stream().noneMatch(i -> i.code().equals("W403")));
        assertEquals(0, fixed.sourceFailures());
    }

    /** Real row from NSE's market-cap file for 4 Dec 2026. */
    private static String curaaRow() {
        return "04 DEC 2026,CURAA,EQ,CURA TECHNOLOGIES LIMITED,Listed    ,03 DEC 2026,10.00,9900000,61.50,609048000.00";
    }

    @Test
    void numbersWithIndianCommasAreRead() {
        assertEquals(0, new BigDecimal("1671945.16").compareTo(McapFiles.number("16,71,945.16")));
        assertNull(McapFiles.number("-"));
    }

    /** 22 Dec 2026: the live server (UTC) listed a file received at 23:38 IST as 18:08. */
    @Test
    void fileTimesAreIndianTimeWhateverTheServerZone() {
        assertEquals("2026-12-22 23:38:05", McapQuery.istText(java.sql.Timestamp.from(java.time.Instant.parse("2026-12-22T18:08:05Z"))));
    }

    @Test
    void aFilePagePastTheEndShowsTheLastOne() {
        assertEquals(21, McapQuery.clampPage(99, 218, 10));
        assertEquals(1, McapQuery.clampPage(5, 20, 10));
        assertEquals(0, McapQuery.clampPage(-1, 218, 10));
        assertEquals(0, McapQuery.clampPage(3, 0, 10));
    }

    /** Real rows of NSE's bhavcopy of 1 Jul 2026: symbols renamed since, which the stock master no longer has. */
    @Test
    void aRenamedCompanyIsFoundByTheIsinOfThatDay() {
        byte[] csv = ("TradDt,BizDt,Sgmt,Src,FinInstrmTp,FinInstrmId,ISIN,TckrSymb,SctySrs\n"
            + "2026-07-01,2026-07-01,CM,NSE,STK,1336,INE545A01024,HEG,EQ\n"
            + "2026-07-01,2026-07-01,CM,NSE,STK,18652,INE726G01019,ICICIPRULI,EQ\n"
            + "2026-07-01,2026-07-01,CM,NSE,STK,19078,IN0020200104,SGBJUN28,GB\n").getBytes(java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(java.util.Map.of("HEG", "INE545A01024", "ICICIPRULI", "INE726G01019"),
            McapDayIsins.parse(csv, java.time.LocalDate.of(2026, 7, 1)));
        assertTrue(McapDayIsins.parse(csv, java.time.LocalDate.of(2026, 7, 2)).isEmpty());
    }

    /** NSE's real counts for 14 and 17 Aug 2026: the file grew with other securities, not companies. */
    @Test
    void aLongerFilePassesOnlyWhenTheCompaniesAreSteady() {
        BigDecimal five = new BigDecimal("5");
        assertFalse(McapRules.rowCountStops(2998, 3158, 2297, 2312, five));
        assertTrue(McapRules.rowCountStops(2998, 3158, 2297, 2450, five), "companies jumped too");
        assertTrue(McapRules.rowCountStops(3158, 2900, 2312, 2300, five), "a shorter file may be cut off");
        assertFalse(McapRules.rowCountStops(2998, 3010, 2297, 2305, five));
    }
}
