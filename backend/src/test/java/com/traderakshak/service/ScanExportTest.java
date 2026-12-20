package com.traderakshak.service;

import com.traderakshak.service.rules.ScanExportService;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The Scanner's Excel download. The sheet must carry the education notice, say the same thing as the
 * screen, and never hand a spreadsheet something it would run as a formula.
 */
class ScanExportTest {

    private final ScanExportService svc = new ScanExportService();

    private static final List<String> HEADERS = List.of("Sr.", "Symbol", "Stock Name", "Close", "%_Change", "Volume", "Result");

    private static List<List<String>> rows() {
        return List.of(
            List.of("1", "TCS", "Tata Consultancy Services", "3,210.55", "1.24%", "1,20,345", "Condition met"),
            List.of("2", "INFY", "Infosys Ltd", "1,540.10", "-0.80%", "98,765", "Condition met"));
    }

    private Sheet read(byte[] file) throws IOException {
        try (Workbook wb = new XSSFWorkbook(new ByteArrayInputStream(file))) {
            Workbook copy = wb;
            return copy.getSheetAt(0);
        }
    }

    /** POI closes the backing stream with the workbook, so a test that reads cells keeps it open. */
    private Workbook open(byte[] file) throws IOException {
        return new XSSFWorkbook(new ByteArrayInputStream(file));
    }

    @Test
    @DisplayName("every sheet opens with the education notice")
    void carriesTheNotice() throws IOException {
        try (Workbook wb = open(svc.workbook("My scan", "", HEADERS, rows()))) {
            assertThat(wb.getSheetAt(0).getRow(0).getCell(0).getStringCellValue())
                .isEqualTo("This is not a buy or sell call. It is only for education purpose.");
        }
    }

    @Test
    @DisplayName("the heading carries the scan name and the data-as-of the screen showed")
    void headingNamesTheScanAndTime() throws IOException {
        try (Workbook wb = open(svc.workbook("Weekly trend conditions", "19 Dec 2026 15:30 IST", HEADERS, rows()))) {
            String heading = wb.getSheetAt(0).getRow(1).getCell(0).getStringCellValue();
            assertThat(heading).contains("Weekly trend conditions").contains("19 Dec 2026 15:30 IST");
        }
    }

    @Test
    @DisplayName("a scan with no as-of time says nothing about one")
    void noAsOfNoClaim() throws IOException {
        try (Workbook wb = open(svc.workbook("My scan", "", HEADERS, rows()))) {
            assertThat(wb.getSheetAt(0).getRow(1).getCell(0).getStringCellValue())
                .isEqualTo("My scan")
                .doesNotContain("data as of");
        }
    }

    @Test
    @DisplayName("the headings are the ones passed, in that order")
    void headingsFollowTheChosenColumns() throws IOException {
        List<String> reordered = List.of("Sr.", "Symbol", "Volume", "Close");
        try (Workbook wb = open(svc.workbook("s", "", reordered, List.of(List.of("1", "TCS", "99", "100"))))) {
            Row head = wb.getSheetAt(0).getRow(3);
            assertThat(head.getCell(0).getStringCellValue()).isEqualTo("Sr.");
            assertThat(head.getCell(1).getStringCellValue()).isEqualTo("Symbol");
            assertThat(head.getCell(2).getStringCellValue()).isEqualTo("Volume");
            assertThat(head.getCell(3).getStringCellValue()).isEqualTo("Close");
        }
    }

    @Test
    @DisplayName("every stock becomes a row")
    void writesEveryStock() throws IOException {
        try (Workbook wb = open(svc.workbook("s", "", HEADERS, rows()))) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(sheet.getRow(4).getCell(1).getStringCellValue()).isEqualTo("TCS");
            assertThat(sheet.getRow(5).getCell(1).getStringCellValue()).isEqualTo("INFY");
            assertThat(sheet.getLastRowNum()).isEqualTo(5);
        }
    }

    @Test
    @DisplayName("a price is a number Excel can sort, not text")
    void pricesAreNumbers() throws IOException {
        try (Workbook wb = open(svc.workbook("s", "", HEADERS, rows()))) {
            Cell close = wb.getSheetAt(0).getRow(4).getCell(3);
            assertThat(close.getCellType()).isEqualTo(CellType.NUMERIC);
            assertThat(close.getNumericCellValue()).isEqualTo(3210.55);
        }
    }

    @Test
    @DisplayName("a percent is stored as the figure it shows, negatives included")
    void percentsKeepTheirValue() throws IOException {
        try (Workbook wb = open(svc.workbook("s", "", HEADERS, rows()))) {
            assertThat(wb.getSheetAt(0).getRow(4).getCell(4).getNumericCellValue()).isEqualTo(0.0124);
            assertThat(wb.getSheetAt(0).getRow(5).getCell(4).getNumericCellValue()).isEqualTo(-0.008);
        }
    }

    @Test
    @DisplayName("a stock name stays text even when it starts with a digit")
    void namesStayText() throws IOException {
        try (Workbook wb = open(svc.workbook("s", "", List.of("Symbol"), List.of(List.of("3MINDIA"))))) {
            Cell c = wb.getSheetAt(0).getRow(4).getCell(0);
            assertThat(c.getCellType()).isEqualTo(CellType.STRING);
            assertThat(c.getStringCellValue()).isEqualTo("3MINDIA");
        }
    }

    @Test
    @DisplayName("a cell that would run as a formula is written as plain text")
    void refusesFormulaInjection() throws IOException {
        List<List<String>> nasty = List.of(List.of("=cmd|'/c calc'!A1"), List.of("@SUM(1:9)"), List.of("+note"));
        try (Workbook wb = open(svc.workbook("s", "", List.of("Stock Name"), nasty))) {
            Sheet sheet = wb.getSheetAt(0);
            for (int i = 0; i < 3; i++) {
                Cell c = sheet.getRow(4 + i).getCell(0);
                assertThat(c.getCellType()).isEqualTo(CellType.STRING);
                assertThat(c.getStringCellValue()).startsWith("'");
            }
        }
    }

    @Test
    @DisplayName("a plain minus number is still a number, not escaped text")
    void negativeNumbersAreNotEscaped() throws IOException {
        try (Workbook wb = open(svc.workbook("s", "", List.of("Close"), List.of(List.of("-12.5"))))) {
            Cell c = wb.getSheetAt(0).getRow(4).getCell(0);
            assertThat(c.getCellType()).isEqualTo(CellType.NUMERIC);
            assertThat(c.getNumericCellValue()).isEqualTo(-12.5);
        }
    }

    @Test
    @DisplayName("a short row is padded rather than losing the columns after it")
    void shortRowsArePadded() throws IOException {
        try (Workbook wb = open(svc.workbook("s", "", HEADERS, List.of(List.of("1", "TCS"))))) {
            Row r = wb.getSheetAt(0).getRow(4);
            assertThat(r.getCell(6)).isNotNull();
            assertThat(r.getCell(6).getStringCellValue()).isEmpty();
        }
    }

    @Test
    @DisplayName("a scan with no stocks still produces a readable sheet")
    void emptyResultStillExports() throws IOException {
        try (Workbook wb = open(svc.workbook("s", "", HEADERS, List.of()))) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(sheet.getRow(3).getCell(0).getStringCellValue()).isEqualTo("Sr.");
            assertThat(sheet.getLastRowNum()).isEqualTo(3);
        }
    }

    @Test
    @DisplayName("a table with no columns is refused rather than written empty")
    void refusesNoColumns() {
        assertThatThrownBy(() -> svc.workbook("s", "", List.of(), rows()))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("an oversized table is refused")
    void refusesTooMuch() {
        List<List<String>> many = java.util.Collections.nCopies(ScanExportService.MAX_ROWS + 1, List.of("1"));
        assertThatThrownBy(() -> svc.workbook("s", "", List.of("Sr."), many))
            .isInstanceOf(IllegalArgumentException.class);
        List<String> wide = java.util.Collections.nCopies(ScanExportService.MAX_COLS + 1, "c");
        assertThatThrownBy(() -> svc.workbook("s", "", wide, List.of()))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("a sheet name drops the characters Excel refuses and stays within its length")
    void sheetNameIsLegal() {
        assertThat(ScanExportService.sheetName("a/b:c*d?e[f]g"))
            .doesNotContain("/").doesNotContain(":").doesNotContain("*")
            .doesNotContain("?").doesNotContain("[").doesNotContain("]").doesNotContain("\\")
            .isNotEmpty();
        assertThat(ScanExportService.sheetName("x".repeat(60))).hasSize(31);
        assertThat(ScanExportService.sheetName("   ")).isEqualTo("Scan");
        assertThat(ScanExportService.sheetName(null)).isEqualTo("Scan");
    }

    @Test
    @DisplayName("the file name is safe on any operating system")
    void fileNameIsSafe() {
        assertThat(ScanExportService.fileName("My weekly scan")).isEqualTo("My-weekly-scan.xlsx");
        assertThat(ScanExportService.fileName("../../etc/passwd")).isEqualTo("etcpasswd.xlsx");
        assertThat(ScanExportService.fileName("")).isEqualTo("scan.xlsx");
        assertThat(ScanExportService.fileName(null)).isEqualTo("scan.xlsx");
    }

    @Test
    @DisplayName("the posted body is read as a table of text, whatever it holds")
    void readsThePostedBody() {
        assertThat(svc.headersOf(List.of("Sr.", "Symbol"))).containsExactly("Sr.", "Symbol");
        assertThat(svc.headersOf("not a list")).isEmpty();
        assertThat(svc.rowsOf(List.of(List.of("1", "TCS")))).containsExactly(List.of("1", "TCS"));
        assertThat(svc.rowsOf("not a list")).isEmpty();
        assertThat(svc.rowsOf(List.of("not a row"))).containsExactly(List.of());
        assertThat(svc.text(java.util.Map.of("title", "x"), "title")).isEqualTo("x");
        assertThat(svc.text(java.util.Map.of(), "title")).isEmpty();
        assertThat(svc.text(null, "title")).isEmpty();
    }

    @Test
    @DisplayName("the sheet is produced as a real .xlsx a spreadsheet can open")
    void producesAnOpenableFile() throws IOException {
        byte[] file = svc.workbook("s", "", HEADERS, rows());
        assertThat(file).isNotEmpty();
        assertThat(read(file)).isNotNull();
    }
}
