package com.traderakshak.service.mhc;

import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddressList;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.*;
import java.util.stream.Collectors;
import java.util.zip.ZipInputStream;

/** The Excel side of the industry upload: the format to download, and reading a filled one back. */
final class IndustryWorkbook {
    private IndustryWorkbook() {}

    /** NSE's broad industry groups, spelled as in NSE's own lists. */
    static final List<String> NSE_INDUSTRIES = List.of(
        "Automobile and Auto Components", "Capital Goods", "Chemicals", "Construction", "Construction Materials",
        "Consumer Durables", "Consumer Services", "Diversified", "Fast Moving Consumer Goods", "Financial Services",
        "Forest Materials", "Healthcare", "Information Technology", "Media Entertainment & Publication", "Metals & Mining",
        "Oil Gas & Consumable Fuels", "Power", "Realty", "Services", "Telecommunication", "Textiles", "Utilities");

    private static final Map<String, String> BY_KEY = NSE_INDUSTRIES.stream().collect(Collectors.toMap(IndustryWorkbook::key, x -> x));

    private static String key(String s) { return s.toLowerCase(Locale.ROOT).replace("&", "and").replaceAll("[^a-z]", ""); }

    /** NSE's spelling of an industry name, or null when NSE has no such group. */
    static String nseName(String s) { return BY_KEY.get(key(s)); }

    static boolean isExcel(byte[] b) throws IOException {
        if (b.length < 2 || b[0] != 'P' || b[1] != 'K') return false;
        try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(b))) {
            for (var e = z.getNextEntry(); e != null; e = z.getNextEntry()) if (e.getName().equals("[Content_Types].xml")) return true;
        }
        return false;
    }

    /** The first sheet as CSV text, so Excel and CSV files are read by the same rules. */
    static String toCsv(byte[] b) throws IOException {
        StringBuilder out = new StringBuilder();
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(b))) {
            DataFormatter fmt = new DataFormatter(Locale.ROOT);
            for (Row r : wb.getSheetAt(0)) {
                for (int c = 0; c < r.getLastCellNum(); c++) {
                    if (c > 0) out.append(',');
                    out.append('"').append(fmt.formatCellValue(r.getCell(c)).replaceAll("[\"\\r\\n]+", " ").trim()).append('"');
                }
                out.append('\n');
            }
        }
        return out.toString();
    }

    /** Symbol, ISIN, Company Name and an empty Industry with a list to pick from; a second sheet names the industries. */
    static byte[] format(List<Map<String, Object>> stocks) throws IOException {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            CellStyle head = wb.createCellStyle();
            Font bold = wb.createFont();
            bold.setBold(true);
            head.setFont(bold);
            Sheet s = wb.createSheet("Industries"), names = wb.createSheet("NSE industry names");
            String[] cols = {"Symbol", "ISIN", "Company Name", "Industry"};
            int[] width = {18, 18, 44, 36};
            Row h = s.createRow(0);
            for (int i = 0; i < cols.length; i++) {
                h.createCell(i).setCellValue(cols[i]);
                h.getCell(i).setCellStyle(head);
                s.setColumnWidth(i, width[i] * 256);
            }
            s.createFreezePane(0, 1);
            int n = 1;
            for (Map<String, Object> x : stocks) {
                Row r = s.createRow(n++);
                r.createCell(0).setCellValue(Objects.toString(x.get("symbol"), ""));
                r.createCell(1).setCellValue(Objects.toString(x.get("isin"), ""));
                r.createCell(2).setCellValue(Objects.toString(x.get("name"), ""));
            }
            names.setColumnWidth(0, 40 * 256);
            names.createRow(0).createCell(0).setCellValue("Use one of these names in the Industry column");
            names.getRow(0).getCell(0).setCellStyle(head);
            for (int i = 0; i < NSE_INDUSTRIES.size(); i++) names.createRow(i + 1).createCell(0).setCellValue(NSE_INDUSTRIES.get(i));
            DataValidationHelper dv = s.getDataValidationHelper();
            DataValidation pick = dv.createValidation(
                dv.createFormulaListConstraint("'NSE industry names'!$A$2:$A$" + (NSE_INDUSTRIES.size() + 1)), new CellRangeAddressList(1, Math.max(n, 5000), 3, 3));
            pick.setShowErrorBox(true);
            pick.createErrorBox("Industry", "Pick a name from the list.");
            s.addValidationData(pick);
            wb.write(out);
            return out.toByteArray();
        }
    }
}
