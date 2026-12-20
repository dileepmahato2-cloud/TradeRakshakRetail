package com.traderakshak.service.rules;

import lombok.extern.slf4j.Slf4j;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The Scanner's "Excel" download: the stocks table as an .xlsx workbook.
 *
 * <p>The rows come from the screen rather than from a fresh scan on purpose. A scan re-run here
 * would read the latest closed candle again, so a file downloaded minutes later could disagree with
 * the table the person was looking at and name stocks they never saw. Exporting what was shown keeps
 * Excel saying the same thing as Copy and CSV.
 *
 * <p>Nothing here judges a stock or adds a figure of its own: it only writes down what was handed to
 * it, with the education notice every sheet must carry.
 */
@Slf4j
@Service
public class ScanExportService {

    /** The notice the whole platform carries; the first row of every sheet. */
    static final String NOTICE = "This is not a buy or sell call. It is only for education purpose.";

    public static final int MAX_ROWS = 5000;
    public static final int MAX_COLS = 40;
    private static final int MAX_CELL = 2000;

    /**
     * Builds the workbook.
     *
     * @param title    the scan's name, used for the sheet and the heading
     * @param asOf     what the screen showed as "data as of"; blank when it showed none
     * @param headers  the column headings, in the order the person arranged them
     * @param rows     one list of cell values per stock, each the same length as {@code headers}
     */
    public byte[] workbook(String title, String asOf, List<String> headers, List<List<String>> rows) {
        if (headers == null || headers.isEmpty()) throw new IllegalArgumentException("The table has no columns to export.");
        if (headers.size() > MAX_COLS) throw new IllegalArgumentException("A sheet can hold at most " + MAX_COLS + " columns.");
        if (rows != null && rows.size() > MAX_ROWS) throw new IllegalArgumentException("A sheet can hold at most " + MAX_ROWS + " stocks.");

        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet(sheetName(title));
            int width = headers.size();

            CellStyle noticeStyle = wb.createCellStyle();
            Font noticeFont = wb.createFont();
            noticeFont.setBold(true);
            noticeStyle.setFont(noticeFont);

            CellStyle headStyle = wb.createCellStyle();
            Font headFont = wb.createFont();
            headFont.setBold(true);
            headStyle.setFont(headFont);
            headStyle.setBorderBottom(BorderStyle.THIN);

            int r = 0;
            write(sheet.createRow(r++), 0, NOTICE, noticeStyle);
            merge(sheet, 0, width);

            String heading = blank(title) ? "Scan" : title.trim();
            if (!blank(asOf)) heading = heading + "  ·  data as of " + asOf.trim();
            write(sheet.createRow(r++), 0, heading, null);
            merge(sheet, 1, width);

            r++;                                              // one empty row, so the table reads clearly
            Row head = sheet.createRow(r++);
            for (int c = 0; c < width; c++) write(head, c, headers.get(c), headStyle);

            for (List<String> row : rows == null ? List.<List<String>>of() : rows) {
                Row sr = sheet.createRow(r++);
                for (int c = 0; c < width; c++) {
                    String v = row != null && c < row.size() ? row.get(c) : "";
                    cell(sr, c, v);
                }
            }

            for (int c = 0; c < width; c++) sheet.autoSizeColumn(c);
            sheet.createFreezePane(0, 4);                     // the headings stay while the stocks scroll

            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("Could not build the workbook.", e);
        }
    }

    /** Reads the posted body into the two lists, refusing anything that is not a table of text. */
    @SuppressWarnings("unchecked")
    public List<List<String>> rowsOf(Object raw) {
        List<List<String>> out = new ArrayList<>();
        if (!(raw instanceof List<?> list)) return out;
        for (Object o : list) {
            List<String> row = new ArrayList<>();
            if (o instanceof List<?> cells) for (Object cellValue : cells) row.add(cellValue == null ? "" : String.valueOf(cellValue));
            out.add(row);
        }
        return out;
    }

    public List<String> headersOf(Object raw) {
        List<String> out = new ArrayList<>();
        if (raw instanceof List<?> list) for (Object o : list) out.add(o == null ? "" : String.valueOf(o));
        return out;
    }

    public String text(Map<String, Object> body, String key) {
        Object v = body == null ? null : body.get(key);
        return v == null ? "" : String.valueOf(v);
    }

    /**
     * Writes one value, as a number where it reads as one so Excel can sort and total it.
     *
     * <p>A value that is not a number is written as text with {@link #safe} applied: Excel treats a
     * cell opening with = + - or @ as a formula, and a stock name is never a formula.
     */
    private void cell(Row row, int c, String v) {
        String s = clip(v);
        Double n = number(s);
        if (n != null) row.createCell(c).setCellValue(n);
        else row.createCell(c).setCellValue(safe(s));
    }

    /** The value as a number, or null. Percent and thousands separators are read as the figure they show. */
    private Double number(String s) {
        String t = s == null ? "" : s.trim();
        if (t.isEmpty()) return null;
        boolean percent = t.endsWith("%");
        if (percent) t = t.substring(0, t.length() - 1).trim();
        t = t.replace(",", "");
        if (t.isEmpty() || !t.matches("[-+]?\\d*\\.?\\d+")) return null;
        try {
            double d = Double.parseDouble(t);
            return percent ? d / 100.0 : d;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** A leading = + - or @ would make a spreadsheet treat the cell as a formula. */
    static String safe(String s) {
        if (s == null || s.isEmpty()) return "";
        char c = s.charAt(0);
        return (c == '=' || c == '+' || c == '-' || c == '@') ? "'" + s : s;
    }

    private static String clip(String s) {
        if (s == null) return "";
        return s.length() > MAX_CELL ? s.substring(0, MAX_CELL) : s;
    }

    /** Excel refuses : \ / ? * [ ] in a sheet name, and anything past 31 characters. */
    public static String sheetName(String title) {
        String s = blank(title) ? "Scan" : title.trim().replaceAll("[:\\\\/?*\\[\\]]", " ").trim();
        if (s.isEmpty()) s = "Scan";
        return s.length() > 31 ? s.substring(0, 31) : s;
    }

    /** The file name offered to the browser, kept to characters every operating system accepts. */
    public static String fileName(String title) {
        String s = (blank(title) ? "scan" : title).replaceAll("[^A-Za-z0-9 _-]", "").trim().replaceAll("\\s+", "-");
        if (s.isEmpty()) s = "scan";
        if (s.length() > 60) s = s.substring(0, 60);
        return s + ".xlsx";
    }

    private static void write(Row row, int c, String v, CellStyle style) {
        Cell cell = row.createCell(c);
        cell.setCellValue(clip(v));
        if (style != null) cell.setCellStyle(style);
    }

    private static void merge(Sheet sheet, int row, int width) {
        if (width > 1) sheet.addMergedRegion(new CellRangeAddress(row, row, 0, width - 1));
    }

    private static boolean blank(String s) { return s == null || s.trim().isEmpty(); }
}
