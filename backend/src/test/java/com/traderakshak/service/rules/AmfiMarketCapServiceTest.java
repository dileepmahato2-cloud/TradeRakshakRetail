package com.traderakshak.service.rules;

import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Reading AMFI's market-cap file: its layout (title rows above the header), its groups, and files that are not it. */
class AmfiMarketCapServiceTest {

    /** AMFI's layout: title lines, then the header, then companies, then notes. ISINs here are made up for the test. */
    private static final String AMFI_CSV = String.join("\n",
        "Average Market Capitalization of listed companies during the six months ended 30 June 2026,,,,,,,,,,",
        ",,,,,,,,,,",
        "Sr. No.,Company name,ISIN,BSE Symbol,BSE 6 month Avg Total Market Cap in (Rs. Crs.),NSE Symbol,NSE 6 month Avg Total Market Cap in (Rs. Crs.),MSEI Symbol,MSEI 6 month Avg Total Market Cap in (Rs Crs.),Average of All Exchanges (Rs. Cr.),Categorization as per SEBI Circular dated Oct 6 2017",
        "1,Alpha Industries Ltd,INE000A01011,ALPHA,\"18,00,000.50\",ALPHA,\"18,00,100.50\",,,\"18,00,050.50\",Large Cap",
        "2,Beta Finance Ltd,INE000B01012,BETA,50000,BETA,50010,,,50005,Mid Cap",
        "3,\"Gamma, Delta & Co\",INE000C01013,GAMMA,9000,,,,,9000,Small Cap",
        ",,,,,,,,,,",
        "Note: the list is as per SEBI's circular.,,,,,,,,,,");

    private static byte[] bytes(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    @Test
    void readsAmfisCsvLayout() {
        AmfiMarketCapService.Parsed p = AmfiMarketCapService.parse(bytes(AMFI_CSV), "AverageMarketCapitalization30Jun2026.csv");
        assertThat(p.categoryDerived()).isFalse();
        assertThat(p.entries()).hasSize(3);
        AmfiMarketCapService.Entry a = p.entries().get(0);
        assertThat(a.rank()).isEqualTo(1);
        assertThat(a.isin()).isEqualTo("INE000A01011");
        assertThat(a.nseSymbol()).isEqualTo("ALPHA");
        assertThat(a.category()).isEqualTo("LARGE");
        assertThat(a.avgMcapCr()).isEqualByComparingTo("1800050.50");
        assertThat(p.entries().get(1).category()).isEqualTo("MID");
        AmfiMarketCapService.Entry g = p.entries().get(2);
        assertThat(g.company()).isEqualTo("Gamma, Delta & Co");
        assertThat(g.nseSymbol()).isNull();   // not traded on NSE: matched by ISIN only
        assertThat(g.category()).isEqualTo("SMALL");
    }

    @Test
    void readsAmfisExcelFile() throws Exception {
        byte[] xlsx;
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sh = wb.createSheet("AMFI");
            sh.createRow(0).createCell(0).setCellValue("Average Market Capitalization of listed companies");
            String[] head = { "Sr. No.", "Company name", "ISIN", "NSE Symbol", "Average of All Exchanges (Rs. Cr.)", "Categorization as per SEBI Circular" };
            Row h = sh.createRow(2);
            for (int k = 0; k < head.length; k++) h.createCell(k).setCellValue(head[k]);
            Row r = sh.createRow(3);
            r.createCell(0).setCellValue(1);           // a number cell, as AMFI's file has
            r.createCell(1).setCellValue("Alpha Industries Ltd");
            r.createCell(2).setCellValue("INE000A01011");
            r.createCell(3).setCellValue("ALPHA");
            r.createCell(4).setCellValue(1800050.5);
            r.createCell(5).setCellValue("Large Cap");
            wb.write(out);
            xlsx = out.toByteArray();
        }
        AmfiMarketCapService.Parsed p = AmfiMarketCapService.parse(xlsx, "amfi.xlsx");
        assertThat(p.entries()).singleElement().satisfies(e -> {
            assertThat(e.rank()).isEqualTo(1);
            assertThat(e.category()).isEqualTo("LARGE");
            assertThat(e.nseSymbol()).isEqualTo("ALPHA");
        });
    }

    @Test
    void withoutACategoryColumnTheGroupComesFromTheRankBySebisRule() {
        String csv = "Sr. No.,Company name,ISIN\n1,A,INE000A01011\n100,B,INE000B01012\n101,C,INE000C01013\n250,D,INE000D01014\n251,E,INE000E01015";
        AmfiMarketCapService.Parsed p = AmfiMarketCapService.parse(bytes(csv), "x.csv");
        assertThat(p.categoryDerived()).isTrue();
        assertThat(p.entries().stream().map(AmfiMarketCapService.Entry::category).toList())
            .containsExactly("LARGE", "LARGE", "MID", "MID", "SMALL");
    }

    @Test
    void refusesAFileThatIsNotAmfisList() {
        assertThatThrownBy(() -> AmfiMarketCapService.parse(bytes("Symbol,Close\nTCS,4000"), "prices.csv"))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("not AMFI's market-cap file");
    }

    @Test
    void refusesARowWithoutAGroupRatherThanGuessing() {
        String csv = "Sr. No.,ISIN,Categorization\n1,INE000A01011,Large Cap\n2,INE000B01012,";
        assertThatThrownBy(() -> AmfiMarketCapService.parse(bytes(csv), "x.csv"))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("INE000B01012");
    }

    @Test
    void refusesTheSameIsinTwice() {
        String csv = "Sr. No.,ISIN,Categorization\n1,INE000A01011,Large Cap\n2,INE000A01011,Mid Cap";
        assertThatThrownBy(() -> AmfiMarketCapService.parse(bytes(csv), "x.csv")).hasMessageContaining("appears twice");
    }

    @Test
    void refusesAListWithFarTooManyLargeCaps() {
        StringBuilder b = new StringBuilder("Sr. No.,ISIN,Categorization\n");
        for (int i = 1; i <= 200; i++) b.append(i).append(",INE").append(String.format("%06d", i)).append("A01,Large Cap\n");
        assertThatThrownBy(() -> AmfiMarketCapService.parse(bytes(b.toString()), "x.csv")).hasMessageContaining("200 Large cap");
    }

    @Test
    void groupWordsAndLabels() {
        assertThat(AmfiMarketCapService.category("Large Cap")).isEqualTo("LARGE");
        assertThat(AmfiMarketCapService.category(" mid-cap ")).isEqualTo("MID");
        assertThat(AmfiMarketCapService.category("SMALL CAP")).isEqualTo("SMALL");
        assertThat(AmfiMarketCapService.category("Micro")).isNull();
        assertThat(AmfiMarketCapService.label("MID")).isEqualTo("Mid cap");
        assertThat(AmfiMarketCapService.csvLine("1,\"a, \"\"b\"\"\",c")).isEqualTo(List.of("1", "a, \"b\"", "c"));
    }
}
