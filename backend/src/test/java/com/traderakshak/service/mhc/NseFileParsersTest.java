package com.traderakshak.service.mhc;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The NSE file layouts of docs/03: header names, spaces, "-" values, title lines and both F&O formats. */
class NseFileParsersTest {

    @Test
    void deliveryFileTrimsFieldsConvertsLakhsAndReadsDashAsNull() {
        String csv = "SYMBOL, SERIES, DATE1, PREV_CLOSE, OPEN_PRICE, HIGH_PRICE, LOW_PRICE, LAST_PRICE, CLOSE_PRICE, AVG_PRICE, TTL_TRD_QNTY, TURNOVER_LACS, NO_OF_TRADES, DELIV_QTY, DELIV_PER\n"
            + "RELIANCE, EQ, 18-Dec-2026, 1500.00, 1505.00, 1520.50, 1498.10, 1515.00, 1516.20, 1510.33, 1234567, 18645.12, 98765, 617283, 50.00\n"
            + "SGBDEC28, GB, 18-Dec-2026, 6100.00, 6100.00, 6100.00, 6100.00, 6100.00, 6100.00, 6100.00, 10, 0.61, 2, -, -\n";
        var rows = NseFileParsers.delivery(csv, LocalDate.of(2026, 12, 18));
        assertEquals(2, rows.size());
        var r = rows.get(0);
        assertEquals("RELIANCE", r.symbol());
        assertEquals("EQ", r.series());
        assertEquals(1516.20, r.close());
        assertEquals(18645.12 * 100_000, r.tradedValue(), 1e-3);
        assertEquals(50.0, r.deliveryPct());
        assertNull(rows.get(1).deliveryPct());
    }

    @Test
    void deliveryFileRefusesAMissingColumnAndAWrongDate() {
        assertThrows(IllegalArgumentException.class, () -> NseFileParsers.delivery("SYMBOL,SERIES,DATE1,CLOSE_PRICE\nA,EQ,18-Dec-2026,1\n", null));
        String csv = "SYMBOL,SERIES,DATE1,CLOSE_PRICE,DELIV_PER\nA,EQ,17-Dec-2026,1,10\n";
        var e = assertThrows(IllegalArgumentException.class, () -> NseFileParsers.delivery(csv, LocalDate.of(2026, 12, 18)));
        assertTrue(e.getMessage().contains("does not match"));
    }

    @Test
    void anHtmlPageIsNotAFile() {
        assertThrows(IllegalStateException.class, () -> NseFileParsers.delivery("<!DOCTYPE html><html>Access Denied</html>", null));
    }

    @Test
    void participantOiSkipsTheTitleLine() {
        String csv = "\"Participant wise Open Interest (no. of contracts) in Equity Derivatives as on Dec 18, 2026\",,,\n"
            + "Client Type,Future Index Long,Future Index Short,Future Stock Long,Future Stock Short,Option Index Call Long,Option Index Put Long,"
            + "Option Index Call Short,Option Index Put Short,Option Stock Call Long,Option Stock Put Long,Option Stock Call Short,Option Stock Put Short,Total Long Contracts,Total Short Contracts\n"
            + "Client,100,200,300,400,500,600,700,800,1,2,3,4,5000,6000\n"
            + "FII,\"38,000\",\"62,000\",1,2,3,4,5,6,7,8,9,10,11,12\n"
            + "TOTAL,1,1,1,1,1,1,1,1,1,1,1,1,1,1\n";
        var rows = NseFileParsers.participantOi(csv);
        assertEquals(3, rows.size());
        var fii = rows.stream().filter(r -> r.clientType().equals("FII")).findFirst().orElseThrow();
        assertEquals(38_000L, fii.futIdxLong());
        assertEquals(62_000L, fii.futIdxShort());
    }

    @Test
    void niftyOptionsFromBothFormats() {
        String udiff = "TradDt,BizDt,Sgmt,Src,FinInstrmTp,FinInstrmId,ISIN,TckrSymb,SctySrs,XpryDt,FininstrmActlXpryDt,StrkPric,OptnTp,FinInstrmNm,OpnPric,HghPric,LwPric,ClsPric,LastPric,PrvsClsgPric,UndrlygPric,SttlmPric,OpnIntrst,ChngInOpnIntrst,TtlTradgVol,TtlTrfVal,TtlNbOfTxsExctd,SsnId,NewBrdLotQty\n"
            + "2026-12-18,2026-12-18,FO,NSE,IDO,1,,NIFTY,,2026-12-29,2026-12-29,23600,PE,X,1,1,1,40.5,1,1,24850.4,40.5,1,1,100,1,1,F1,75\n"
            + "2026-12-18,2026-12-18,FO,NSE,IDF,2,,NIFTY,,2026-12-29,2026-12-29,,,X,1,1,1,1,1,1,24850.4,1,1,1,1,1,1,F1,75\n"
            + "2026-12-18,2026-12-18,FO,NSE,STO,3,,RELIANCE,,2026-12-29,2026-12-29,1500,CE,X,1,1,1,1,1,1,1500,1,1,1,1,1,1,F1,500\n";
        var u = NseFileParsers.niftyOptions(udiff);
        assertEquals(1, u.size());
        assertEquals(23600.0, u.get(0).strike());
        assertEquals(24850.4, u.get(0).underlying());
        String legacy = "INSTRUMENT,SYMBOL,EXPIRY_DT,STRIKE_PR,OPTION_TYP,OPEN,HIGH,LOW,CLOSE,SETTLE_PR,CONTRACTS,VAL_INLAKH,OPEN_INT,CHG_IN_OI,TIMESTAMP\n"
            + "OPTIDX,NIFTY,27-Jun-2024,24000,CE,1,1,1,55.2,55.2,1200,1,1,1,20-JUN-2024\n"
            + "FUTIDX,NIFTY,27-Jun-2024,0,XX,1,1,1,1,1,1,1,1,1,20-JUN-2024\n";
        var l = NseFileParsers.niftyOptions(legacy);
        assertEquals(1, l.size());
        assertEquals(LocalDate.of(2024, 6, 27), l.get(0).expiry());
        assertNull(l.get(0).underlying());
    }

    @Test
    void impliedVolatilityRoundTripsAndSkewIsPutMinusCall() {
        double s = 24850, t = 11 / 365.0, r = 0.065;
        double p = NseFileParsers.bs(false, s, 23600, t, r, 0.18), c = NseFileParsers.bs(true, s, 26100, t, r, 0.12);
        assertEquals(0.18, NseFileParsers.impliedVol(false, p, s, 23600, t, r), 1e-6);
        assertEquals(0.12, NseFileParsers.impliedVol(true, c, s, 26100, t, r), 1e-6);
        LocalDate d = LocalDate.of(2026, 12, 18), near = LocalDate.of(2026, 12, 29), soon = LocalDate.of(2026, 12, 19);
        var rows = List.of(
            new NseFileParsers.OptionRow(near, 23600, "PE", p, p, s, 10.0),
            new NseFileParsers.OptionRow(near, 26100, "CE", c, c, s, 10.0),
            new NseFileParsers.OptionRow(soon, 23600, "PE", 1.0, 1.0, s, 10.0));          // 1 day left: rolled past
        var k = NseFileParsers.skew(rows, d, s, r, 3);
        assertNotNull(k);
        assertEquals(near, k.expiry());
        assertEquals(6.0, k.value(), 1e-4);
    }

    @Test
    void datesInEveryNseFormat() {
        LocalDate d = LocalDate.of(2026, 12, 18);
        for (String s : List.of("2026-12-18", "18-Dec-2026", "18-DEC-2026", "18-12-2026", "18/12/2026")) assertEquals(d, NseFileParsers.date(s), s);
        assertNull(NseFileParsers.date("Dec 2026"));
    }

    @Test
    void indexCategories() {
        assertEquals("BROAD", IndexRegistryService.categorize("Nifty 50"));
        assertEquals("BROAD", IndexRegistryService.categorize("India VIX"));
        assertEquals("BROAD", IndexRegistryService.categorize("NIFTY Midcap 100"));
        assertEquals("SECTORAL", IndexRegistryService.categorize("Nifty Bank"));
        assertEquals("SECTORAL", IndexRegistryService.categorize("Nifty Financial Services 25/50"));
        assertEquals("STRATEGY", IndexRegistryService.categorize("Nifty200 Momentum 30"));
        assertEquals("STRATEGY", IndexRegistryService.categorize("NIFTY50 Equal Weight"));
        assertEquals("THEMATIC", IndexRegistryService.categorize("Nifty India Defence"));
        assertEquals("THEMATIC", IndexRegistryService.categorize("Nifty CPSE"));
        assertEquals("FIXED_INCOME", IndexRegistryService.categorize("Nifty 10 yr Benchmark G-Sec"));
        assertEquals("FIXED_INCOME", IndexRegistryService.categorize("Nifty BHARAT Bond Index - April 2030"));
        assertEquals("FIXED_INCOME", IndexRegistryService.categorize("Nifty 1D Rate Index"));
    }
}
