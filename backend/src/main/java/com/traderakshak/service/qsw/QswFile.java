package com.traderakshak.service.qsw;

import com.traderakshak.service.qsw.QswRules.Type;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Reads and checks an uploaded Qualified Stocks file. Pure: nothing here saves anything.
 *
 * <p>The file name is not trusted: what the bytes are decides. An .xlsx is a zip (starts with PK);
 * a CSV is UTF-8 text without NUL bytes. An old .xls, a renamed picture or a zip of something else is
 * refused. A file with any error is not saved at all; empty rows are only skipped.
 */
public final class QswFile {

    private QswFile() {}

    public static final long MAX_BYTES = 1024L * 1024;   // the server-wide upload cap (spring.servlet.multipart, MAX_FILE_SIZE_MB)
    public static final int MAX_ROWS = 10_000, MAX_COLUMNS = 60, MAX_CELL = 200, MAX_ERRORS = 200;
    /** The three columns every file must have: the Telegram message needs them. */
    public static final List<String> REQUIRED = List.of("Symbol", "Stock Name", "Price");
    static final Pattern SYMBOL = Pattern.compile("^[A-Z0-9&._-]{1,30}$");

    public record Column(String name, Type type) {}

    public record Row(int rowNo, Map<String, Object> values) {}

    /**
     * @param errors   each with its row number ("Row 7: ..."); a non-empty list means nothing is saved
     * @param skipped  the row numbers of empty rows
     * @param warnings saved anyway, but worth knowing: a repeated symbol (the latest row is kept) and a
     *                 value in a number column that is not a number (read as empty, so any rule on it is
     *                 false for that stock)
     */
    public record Parsed(List<Column> columns, List<Row> rows, List<String> errors, List<Integer> skipped, int rowsRead,
                         String symbolColumn, String nameColumn, String priceColumn, List<String> warnings) {
        public boolean ok() { return errors.isEmpty(); }
    }

    /** Values that mean "no value": read as empty, never as text or zero. Compared lower-case. */
    static final Set<String> MISSING = Set.of("n/a", "na", "#n/a", "-", "--", "---", "\u2013", "\u2014", "null", "nil", "none", "nan", "?");

    static boolean missing(String v) { return v == null || v.isBlank() || MISSING.contains(v.trim().toLowerCase(Locale.ROOT)); }

    public static Parsed read(String fileName, byte[] bytes) {
        List<String> errors = new ArrayList<>();
        if (bytes == null || bytes.length == 0) return fail("The file is empty.");
        if (bytes.length > MAX_BYTES) return fail("The file is larger than 1 MB. Split it into smaller files, or save it as .xlsx (smaller than CSV).");
        String name = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT).trim();
        boolean namedXlsx = name.endsWith(".xlsx"), namedCsv = name.endsWith(".csv");
        if (!namedXlsx && !namedCsv) return fail("Only Excel (.xlsx) and CSV (.csv) files are accepted.");

        boolean zip = bytes.length > 4 && bytes[0] == 'P' && bytes[1] == 'K' && bytes[2] == 3 && bytes[3] == 4;
        boolean ole = bytes.length > 8 && (bytes[0] & 0xFF) == 0xD0 && (bytes[1] & 0xFF) == 0xCF && (bytes[2] & 0xFF) == 0x11 && (bytes[3] & 0xFF) == 0xE0;
        List<List<String>> table;
        if (ole) return fail("This is an old Excel (.xls) file. Open it in Excel and save it as .xlsx.");
        if (namedXlsx) {
            if (!zip) return fail("The file is named .xlsx but is not an Excel workbook.");
            try { table = xlsx(bytes); } catch (Exception e) { return fail("The Excel file could not be read. Open it in Excel, save it again as .xlsx and retry."); }
        } else {
            if (zip) return fail("The file is named .csv but is an Excel workbook or a zip. Save it as CSV, or upload it as .xlsx.");
            String text;
            try { text = utf8(bytes); } catch (CharacterCodingException e) { return fail("The CSV file is not plain text (UTF-8). Save it again as \"CSV UTF-8\"."); }
            if (text.indexOf('\0') >= 0) return fail("The CSV file is not plain text.");
            table = csv(text);
        }
        if (table.isEmpty()) return fail("The file has no header row.");

        // Header.
        List<String> header = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < table.get(0).size(); i++) {
            String h = clean(table.get(0).get(i));
            if (h.isEmpty()) {
                if (i == table.get(0).size() - 1 || allBlank(table.get(0).subList(i, table.get(0).size()))) break;
                errors.add("Row 1: column " + (i + 1) + " has no name.");
                h = "Column " + (i + 1);
            }
            if (h.length() > 60) errors.add("Row 1: the column name \"" + h.substring(0, 60) + "...\" is longer than 60 characters.");
            if (!seen.add(h.toLowerCase(Locale.ROOT))) errors.add("Row 1: the column \"" + h + "\" appears twice.");
            header.add(h);
        }
        if (header.size() > MAX_COLUMNS) return fail("The file has " + header.size() + " columns; at most " + MAX_COLUMNS + " are accepted.");
        Map<String, String> byLower = new HashMap<>();
        for (String h : header) byLower.put(h.toLowerCase(Locale.ROOT), h);
        List<String> missing = REQUIRED.stream().filter(r -> !byLower.containsKey(r.toLowerCase(Locale.ROOT))).toList();
        if (!missing.isEmpty())
            return fail("Required column" + (missing.size() > 1 ? "s" : "") + " missing: " + String.join(", ", missing)
                + ". Every file needs Symbol, Stock Name and Price; download the sample template to see the layout.");
        String symbolCol = byLower.get("symbol"), nameCol = byLower.get("stock name"), priceCol = byLower.get("price");

        // Rows: empty ones skipped, the rest kept as text first.
        List<Integer> skipped = new ArrayList<>();
        List<Integer> rowNos = new ArrayList<>();
        List<List<String>> raw = new ArrayList<>();
        int read = 0;
        for (int r = 1; r < table.size(); r++) {
            List<String> cells = table.get(r);
            read++;
            if (allBlank(cells)) { skipped.add(r + 1); continue; }
            if (raw.size() >= MAX_ROWS) return fail("The file has more than " + MAX_ROWS + " stock rows. Split it into smaller files.");
            List<String> vals = new ArrayList<>();
            for (int c = 0; c < header.size(); c++) vals.add(c < cells.size() ? clean(cells.get(c)) : "");
            if (cells.size() > header.size() && !allBlank(cells.subList(header.size(), cells.size())))
                err(errors, "Row " + (r + 1) + ": has values beyond the last named column.");
            raw.add(vals);
            rowNos.add(r + 1);
        }
        if (raw.isEmpty()) return new Parsed(List.of(), List.of(), List.of("The file has no stock rows under the header."), skipped, read, symbolCol, nameCol, priceCol, List.of());

        // Column types: a column is a number column when most of its filled cells are numbers.
        List<Column> columns = new ArrayList<>();
        for (int c = 0; c < header.size(); c++) {
            int filled = 0, numeric = 0;
            for (List<String> v : raw) {
                if (missing(v.get(c))) continue;
                filled++;
                if (number(v.get(c)) != null) numeric++;
            }
            boolean isNumber = header.get(c).equals(priceCol) || (filled > 0 && numeric * 10 >= filled * 8);
            columns.add(new Column(header.get(c), isNumber ? Type.NUMBER : Type.TEXT));
        }

        // Values, with every problem listed by row.
        List<Row> rows = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        Map<String, Integer> symbols = new HashMap<>();      // symbol -> index in rows
        for (int i = 0; i < raw.size(); i++) {
            int rowNo = rowNos.get(i);
            Map<String, Object> values = new LinkedHashMap<>();
            for (int c = 0; c < header.size(); c++) {
                String h = header.get(c), v = raw.get(i).get(c);
                if (v.length() > MAX_CELL) { err(errors, "Row " + rowNo + ", " + h + ": the value is longer than " + MAX_CELL + " characters."); v = v.substring(0, MAX_CELL); }
                if (missing(v)) {
                    if (h.equals(symbolCol) || h.equals(nameCol) || h.equals(priceCol)) err(errors, "Row " + rowNo + ": " + h + " is empty.");
                    values.put(h, null);
                } else if (columns.get(c).type() == Type.NUMBER) {
                    Double d = number(v);
                    if (d == null && h.equals(priceCol)) err(errors, "Row " + rowNo + ", " + h + ": \"" + v + "\" is not a number.");
                    else if (d == null) warn(warnings, "Row " + rowNo + ", " + h + ": \"" + v + "\" is not a number; it is read as empty, so rules on " + h + " are false for this stock.");
                    else if (h.equals(priceCol) && d <= 0) err(errors, "Row " + rowNo + ": Price must be more than 0.");
                    values.put(h, d);
                } else {
                    values.put(h, v);
                }
            }
            Object sym = values.get(symbolCol);
            if (sym != null) {
                String s = sym.toString().trim().toUpperCase(Locale.ROOT);
                values.put(symbolCol, s);
                if (!SYMBOL.matcher(s).matches()) err(errors, "Row " + rowNo + ": the symbol \"" + s + "\" has characters a stock symbol cannot have.");
                Integer earlier = symbols.get(s);
                if (earlier != null) {
                    // The same stock twice: the later row is the newer data, so it replaces the earlier one.
                    warn(warnings, "Row " + rowNo + ": " + s + " appears again (also on row " + rows.get(earlier).rowNo() + "); row " + rowNo + " is used.");
                    rows.set(earlier, null);
                }
                symbols.put(s, rows.size());
            }
            rows.add(new Row(rowNo, values));
        }
        rows.removeIf(Objects::isNull);
        if (errors.size() > MAX_ERRORS) {
            int more = errors.size() - MAX_ERRORS;
            errors = new ArrayList<>(errors.subList(0, MAX_ERRORS));
            errors.add("... and " + more + " more problems.");
        }
        return new Parsed(columns, rows, errors, skipped, read, symbolCol, nameCol, priceCol, warnings);
    }

    private static Parsed fail(String why) {
        return new Parsed(List.of(), List.of(), List.of(why), List.of(), 0, null, null, null, List.of());
    }

    private static void err(List<String> errors, String e) { if (errors.size() <= MAX_ERRORS) errors.add(e); }

    private static void warn(List<String> warnings, String w) {
        if (warnings.size() < MAX_ERRORS) warnings.add(w);
        else if (warnings.size() == MAX_ERRORS) warnings.add("... and more.");
    }

    /**
     * "1,234.5", "1,25,000", "12%", "-3", "₹ 1,200", "Rs. 99", "INR 50", "$12", "1 250", "(45)" -> numbers;
     * anything else null. Commas and spaces are thousands separators; a currency sign or word may stand
     * before or after the number; "(45)" is -45 as in accounts.
     */
    public static Double number(String s) {
        if (s == null) return null;
        String t = s.replace('\u00A0', ' ').replace('\u2212', '-').trim();
        boolean negative = t.startsWith("(") && t.endsWith(")");
        if (negative) t = t.substring(1, t.length() - 1);
        t = t.replaceAll("[₹$€£]", "").replaceAll("(?i)^(rs\\.?|inr)\\s*|\\s*(rs\\.?|inr)$", "")
             .replace(",", "").replaceAll("\\s+", "");
        if (t.endsWith("%")) t = t.substring(0, t.length() - 1);
        if (negative) t = t.startsWith("-") || t.startsWith("+") ? "" : "-" + t;
        if (t.isEmpty() || !t.matches("^[+-]?(\\d+(\\.\\d*)?|\\.\\d+)([eE][+-]?\\d+)?$")) return null;
        try {
            double d = Double.parseDouble(t);
            return Double.isFinite(d) ? d : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static boolean allBlank(List<String> cells) { return cells.stream().allMatch(c -> c == null || c.isBlank()); }

    private static String clean(String s) { return s == null ? "" : s.replaceAll("[\\p{Cntrl}&&[^\\t]]", "").trim(); }

    private static String utf8(byte[] b) throws CharacterCodingException {
        int start = b.length >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF ? 3 : 0;
        return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(b, start, b.length - start)).toString();
    }

    /** RFC 4180: commas, double-quoted fields with "" for a quote, CRLF or LF. */
    static List<List<String>> csv(String text) {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (quoted) {
                if (ch == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') { cell.append('"'); i++; }
                    else quoted = false;
                } else cell.append(ch);
            } else if (ch == '"') quoted = true;
            else if (ch == ',') { row.add(cell.toString()); cell.setLength(0); }
            else if (ch == '\n' || ch == '\r') {
                if (ch == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
                row.add(cell.toString()); cell.setLength(0);
                rows.add(row); row = new ArrayList<>();
            } else cell.append(ch);
        }
        if (cell.length() > 0 || !row.isEmpty()) { row.add(cell.toString()); rows.add(row); }
        return rows;
    }

    private static List<List<String>> xlsx(byte[] bytes) throws Exception {
        List<List<String>> rows = new ArrayList<>();
        DataFormatter fmt = new DataFormatter(Locale.US);
        try (Workbook book = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            Sheet sheet = book.getSheetAt(0);
            FormulaEvaluator eval = book.getCreationHelper().createFormulaEvaluator();
            int last = Math.min(sheet.getLastRowNum(), MAX_ROWS + 50);
            for (int r = 0; r <= last; r++) {
                org.apache.poi.ss.usermodel.Row row = sheet.getRow(r);
                List<String> cells = new ArrayList<>();
                if (row != null) {
                    for (int c = 0; c < Math.min(Math.max(row.getLastCellNum(), 0), MAX_COLUMNS + 5); c++) cells.add(cell(row.getCell(c), eval, fmt));
                }
                rows.add(cells);
            }
            if (sheet.getLastRowNum() > last) rows.add(List.of("(more rows)"));   // trips the row limit
        }
        return rows;
    }

    private static String cell(Cell c, FormulaEvaluator eval, DataFormatter fmt) {
        if (c == null) return "";
        CellType t = c.getCellType() == CellType.FORMULA ? c.getCachedFormulaResultType() : c.getCellType();
        return switch (t) {
            case NUMERIC -> DateUtil.isCellDateFormatted(c)
                ? c.getLocalDateTimeCellValue().toLocalDate().format(DateTimeFormatter.ISO_LOCAL_DATE)
                : plain(c.getNumericCellValue());
            case STRING -> c.getStringCellValue();
            case BOOLEAN -> String.valueOf(c.getBooleanCellValue());
            default -> fmt.formatCellValue(c, eval);
        };
    }

    private static String plain(double d) {
        if (d == Math.rint(d) && Math.abs(d) < 1e15) return String.valueOf((long) d);
        return java.math.BigDecimal.valueOf(d).stripTrailingZeros().toPlainString();
    }

    /** The sample template: the three required columns, some optional ones, and three example rows. */
    public static byte[] template() {
        try (XSSFWorkbook book = new XSSFWorkbook(); java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            Sheet s = book.createSheet("Stocks");
            String[] head = {"Symbol", "Stock Name", "Price", "Sector", "RSI", "Volume", "Change %", "EMA 20", "EMA 50"};
            Object[][] rows = {
                {"SAMPLEA", "Sample Company A", 512.40, "Banking", 41.2, 1250000, 1.8, 505.1, 498.7},
                {"SAMPLEB", "Sample Company B", 1840.00, "IT", 58.6, 830000, -0.6, 1822.4, 1790.0},
                {"SAMPLEC", "Sample Company C", 96.15, "Pharma", 36.9, 2400000, 2.4, 94.8, 97.3}};
            CellStyle bold = book.createCellStyle();
            Font f = book.createFont();
            f.setBold(true);
            bold.setFont(f);
            org.apache.poi.ss.usermodel.Row h = s.createRow(0);
            for (int i = 0; i < head.length; i++) { Cell c = h.createCell(i); c.setCellValue(head[i]); c.setCellStyle(bold); }
            for (int r = 0; r < rows.length; r++) {
                org.apache.poi.ss.usermodel.Row x = s.createRow(r + 1);
                for (int i = 0; i < rows[r].length; i++) {
                    Object v = rows[r][i];
                    if (v instanceof Number n) x.createCell(i).setCellValue(n.doubleValue()); else x.createCell(i).setCellValue(v.toString());
                }
            }
            for (int i = 0; i < head.length; i++) s.autoSizeColumn(i);
            Sheet notes = book.createSheet("Read me");
            String[] lines = {
                "Symbol, Stock Name and Price are required. Every other column is your choice: add, rename or remove them.",
                "One stock per row. Numbers only in number columns (1,250,000 and 12% are read as numbers).",
                "Empty rows are skipped. Any other problem stops the upload and is listed with its row number.",
                "Largest file: 1 MB or 10,000 stocks. The example rows are sample data: replace them with your own.",
                "This is not a buy or sell call. It is only for education purpose."};
            for (int i = 0; i < lines.length; i++) notes.createRow(i).createCell(0).setCellValue(lines[i]);
            book.write(out);
            return out.toByteArray();
        } catch (java.io.IOException e) {
            throw new IllegalStateException("The template could not be built.", e);
        }
    }
}
