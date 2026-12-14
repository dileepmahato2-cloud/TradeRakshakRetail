package com.traderakshak.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Trade Journal "All Trades": record many trades at once from an Excel (or CSV) file, and the
 * template that file is filled in from.
 *
 * <p>Every row goes through {@link TradeJournalService#saveManual}, the same call as "Record a
 * Trade": the same validation, charges computed at the published rates (never taken from the
 * file), and no broker order. A row already in the journal - same symbol, entry date, quantity,
 * entry and exit price - is skipped, so uploading the same file twice does not double it.
 */
@Service
public class JournalUploadService {

    private static final Logger log = LoggerFactory.getLogger(JournalUploadService.class);
    static final int MAX_ROWS = 2000;

    /** Header, the request key saveManual reads, required, and the help line in the template. */
    record Col(String header, String key, boolean required, String help, String example) {}

    static final List<Col> COLUMNS = List.of(
        new Col("Symbol", "symbol", true, "NSE symbol, e.g. RELIANCE", "RELIANCE"),
        new Col("Quantity", "quantity", true, "Whole number of shares, above 0", "10"),
        new Col("Entry Price", "buyPrice", true, "Price paid per share", "2450.50"),
        new Col("Entry Date", "entryDate", false, "YYYY-MM-DD; blank = today", "2026-12-01"),
        new Col("Exit Price", "sellPrice", false, "Blank while the position is still open", "2510.00"),
        new Col("Exit Date", "exitDate", false, "YYYY-MM-DD; only with an exit price", "2026-12-05"),
        new Col("Account Type", "tradingMode", false, "PAPER or REAL; blank = PAPER", "PAPER"),
        new Col("Product", "productType", false, "DELIVERY or INTRADAY; blank = DELIVERY", "DELIVERY"),
        new Col("Exchange", "exchange", false, "NSE or BSE; blank = NSE", "NSE"),
        new Col("Stop Loss", "stopLoss", false, "Optional", "2400"),
        new Col("Target", "targetPrice", false, "Optional", "2600"),
        new Col("Trailing Stop Loss", "trailingStopLoss", false, "Optional", ""),
        new Col("Sector", "sector", false, "Optional; blank = Miscellaneous", "Energy"),
        new Col("Exit Reason", "exitReason", false, "Optional; blank = Manual Exit", "Target hit"),
        new Col("Entry Remark", "entryRemark", true, "Why the trade was taken", "Breakout above base price"));

    @PersistenceContext
    private EntityManager em;

    private final TradeJournalService journal;

    public JournalUploadService(TradeJournalService journal) {
        this.journal = journal;
    }

    // ── Template ─────────────────────────────────────────────────────────────

    /** The upload template: the column headers, one example row, and an Instructions sheet. */
    public byte[] template() {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Font bold = wb.createFont();
            bold.setBold(true);
            bold.setFontName("Arial");
            Font plain = wb.createFont();
            plain.setFontName("Arial");
            CellStyle head = wb.createCellStyle();
            head.setFont(bold);
            head.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
            head.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            CellStyle text = wb.createCellStyle();
            text.setFont(plain);
            text.setDataFormat(wb.createDataFormat().getFormat("@"));
            CellStyle example = wb.createCellStyle();
            example.cloneStyleFrom(text);
            Font blue = wb.createFont();
            blue.setFontName("Arial");
            blue.setColor(IndexedColors.BLUE.getIndex());
            example.setFont(blue);

            Sheet s = wb.createSheet("Trades");
            Row h = s.createRow(0);
            Row ex = s.createRow(1);
            for (int i = 0; i < COLUMNS.size(); i++) {
                Col c = COLUMNS.get(i);
                Cell hc = h.createCell(i);
                hc.setCellValue(c.header() + (c.required() ? " *" : ""));
                hc.setCellStyle(head);
                Cell ec = ex.createCell(i);
                ec.setCellValue(c.example());
                ec.setCellStyle(example);
                s.setDefaultColumnStyle(i, text);
                s.setColumnWidth(i, Math.max(14, c.header().length() + 4) * 256);
            }
            s.createFreezePane(0, 1);

            Sheet help = wb.createSheet("Instructions");
            String[] lines = {
                "How to fill the Trades sheet",
                "One trade per row, starting on row 2. Replace or delete the blue example row before uploading.",
                "Columns marked * are required. Dates as YYYY-MM-DD (an Excel date cell also works).",
                "A row with an Exit Price is recorded as a closed trade; without one it stays an open position.",
                "Charges and P&L are calculated by TradeRakshak at the published rates; do not enter them.",
                "No broker order is placed. A row already in the journal (same symbol, entry date, quantity, entry and exit price) is skipped.",
                "At most " + MAX_ROWS + " rows per file. A CSV with the same headers is also accepted.",
                "",
                "Column", };
            int r = 0;
            for (String l : lines) {
                Cell c = help.createRow(r++).createCell(0);
                c.setCellValue(l);
                c.setCellStyle(r == 1 || l.equals("Column") ? head : text);
            }
            for (Col c : COLUMNS) {
                Row row = help.createRow(r++);
                Cell a = row.createCell(0);
                a.setCellValue(c.header() + (c.required() ? " *" : ""));
                a.setCellStyle(text);
                Cell b = row.createCell(1);
                b.setCellValue(c.help());
                b.setCellStyle(text);
            }
            help.setColumnWidth(0, 24 * 256);
            help.setColumnWidth(1, 70 * 256);
            wb.write(out);
            return out.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("Could not build the template: " + e.getMessage(), e);
        }
    }

    // ── Upload ───────────────────────────────────────────────────────────────

    /**
     * Read the file and record each row. {@code dryRun} checks every row and records nothing.
     * Returns counts and one line per row, so the screen can say exactly what happened to each.
     */
    public Map<String, Object> upload(Long userId, Long institutionId, String userName,
                                      String filename, byte[] bytes, boolean dryRun) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> rows;
        try {
            rows = parse(filename, bytes);
        } catch (Exception e) {
            out.put("success", false);
            out.put("message", "Could not read the file: " + e.getMessage());
            return out;
        }
        if (rows.isEmpty()) {
            out.put("success", false);
            out.put("message", "No trades found. Fill the Trades sheet of the template from row 2.");
            return out;
        }
        if (rows.size() > MAX_ROWS) {
            out.put("success", false);
            out.put("message", "The file has " + rows.size() + " rows; at most " + MAX_ROWS + " can be uploaded at once.");
            return out;
        }

        List<Map<String, Object>> results = new ArrayList<>();
        int saved = 0, skipped = 0, failed = 0, valid = 0;
        for (Map<String, Object> req : rows) {
            Map<String, Object> res = new LinkedHashMap<>();
            Object line = req.remove("_row");
            res.put("row", line);
            res.put("symbol", req.get("symbol"));
            String problem = check(req);
            if (problem == null) {
                // Numbers as numbers ("1,250.50" included); saveManual reads them with no comma handling.
                for (String k : List.of("quantity", "buyPrice", "sellPrice", "stopLoss", "targetPrice", "trailingStopLoss")) {
                    Double v = number(req.get(k));
                    if (v != null) req.put(k, v); else req.remove(k);
                }
            }
            if (problem != null) {
                res.put("status", "ERROR");
                res.put("message", problem);
                failed++;
            } else if (isDuplicate(userId, req)) {
                res.put("status", "SKIPPED");
                res.put("message", "Already in the journal.");
                skipped++;
            } else if (dryRun) {
                res.put("status", "OK");
                res.put("message", blank(req.get("sellPrice")) ? "Will be recorded as an open position." : "Will be recorded as a closed trade.");
                valid++;
            } else {
                Map<String, Object> r = journal.saveManual(userId, institutionId, userName, req, false);
                if (Boolean.TRUE.equals(r.get("success"))) {
                    res.put("status", "SAVED");
                    res.put("message", r.get("tradeRef") + (r.get("netPnl") instanceof Number n && !blank(req.get("sellPrice"))
                        ? " · net P&L " + n : " · open position"));
                    saved++;
                } else {
                    res.put("status", "ERROR");
                    res.put("message", String.valueOf(r.get("message")));
                    failed++;
                }
            }
            results.add(res);
        }
        // One equity-curve rebuild for the whole file, from the first day it added.
        if (!dryRun && saved > 0) journal.curveChanged(userId, null);
        out.put("success", true);
        out.put("dry_run", dryRun);
        out.put("total", rows.size());
        out.put("saved", saved);
        out.put("valid", valid);
        out.put("skipped", skipped);
        out.put("failed", failed);
        out.put("rows", results);
        out.put("message", dryRun
            ? valid + " of " + rows.size() + " row(s) ready to record" + (skipped > 0 ? ", " + skipped + " already in the journal" : "")
              + (failed > 0 ? ", " + failed + " with errors" : "") + ". Nothing has been recorded yet."
            : "Recorded " + saved + " of " + rows.size() + " trade(s)" + (skipped > 0 ? ", " + skipped + " skipped as already in the journal" : "")
              + (failed > 0 ? ", " + failed + " with errors" : "") + ". No broker order was placed.");
        if (!dryRun) log.info("[TradeJournal] Upload by user {}: {} saved, {} skipped, {} failed", userId, saved, skipped, failed);
        return out;
    }

    /** The row's own problem, in words, or null. saveManual checks again; this is for the preview. */
    static String check(Map<String, Object> r) {
        List<String> p = new ArrayList<>();
        if (blank(r.get("symbol"))) p.add("Symbol is required");
        Double q = number(r.get("quantity"));
        if (q == null || q <= 0 || q != Math.floor(q)) p.add("Quantity must be a whole number above 0");
        Double b = number(r.get("buyPrice"));
        if (b == null || b <= 0) p.add("Entry Price must be above 0");
        if (!blank(r.get("sellPrice"))) {
            Double s = number(r.get("sellPrice"));
            if (s == null || s <= 0) p.add("Exit Price must be a number above 0, or blank");
        }
        for (String k : List.of("stopLoss", "targetPrice", "trailingStopLoss")) {
            if (!blank(r.get(k)) && number(r.get(k)) == null) p.add(header(k) + " must be a number");
        }
        for (String k : List.of("entryDate", "exitDate")) {
            if (!blank(r.get(k)) && !isDate(String.valueOf(r.get(k)))) p.add(header(k) + " must be YYYY-MM-DD");
        }
        if (!blank(r.get("exitDate")) && blank(r.get("sellPrice"))) p.add("Exit Date given without an Exit Price");
        if (!blank(r.get("entryDate")) && !blank(r.get("exitDate")) && isDate(String.valueOf(r.get("entryDate")))
            && isDate(String.valueOf(r.get("exitDate")))
            && String.valueOf(r.get("exitDate")).compareTo(String.valueOf(r.get("entryDate"))) < 0) {
            p.add("Exit Date is before Entry Date");
        }
        String mode = String.valueOf(r.getOrDefault("tradingMode", "")).trim().toUpperCase(Locale.ROOT);
        if (!mode.isEmpty() && !mode.equals("PAPER") && !mode.equals("REAL")) p.add("Account Type must be PAPER or REAL");
        String prod = String.valueOf(r.getOrDefault("productType", "")).trim().toUpperCase(Locale.ROOT);
        if (!prod.isEmpty() && !prod.equals("DELIVERY") && !prod.equals("INTRADAY")) p.add("Product must be DELIVERY or INTRADAY");
        String exch = String.valueOf(r.getOrDefault("exchange", "")).trim().toUpperCase(Locale.ROOT);
        if (!exch.isEmpty() && !exch.equals("NSE") && !exch.equals("BSE")) p.add("Exchange must be NSE or BSE");
        if (blank(r.get("entryRemark"))) p.add("Entry Remark is required");
        return p.isEmpty() ? null : String.join("; ", p) + ".";
    }

    private boolean isDuplicate(Long userId, Map<String, Object> r) {
        try {
            String entryDate = blank(r.get("entryDate")) ? com.traderakshak.util.DateUtil.today() : String.valueOf(r.get("entryDate"));
            Double sell = blank(r.get("sellPrice")) ? 0.0 : number(r.get("sellPrice"));
            Object n = em.createNativeQuery(
                "SELECT COUNT(*) FROM trading_journal WHERE user_id = ? AND COALESCE(is_manual,0) = 1 "
              + "AND UPPER(symbol) = ? AND quantity = ? AND ABS(buy_price - ?) < 0.005 "
              + "AND ABS(COALESCE(sell_price,0) - ?) < 0.005 AND LEFT(COALESCE(signal_at,''),10) = ?")
                .setParameter(1, userId)
                .setParameter(2, String.valueOf(r.get("symbol")).trim().toUpperCase(Locale.ROOT))
                .setParameter(3, number(r.get("quantity")).intValue())
                .setParameter(4, number(r.get("buyPrice")))
                .setParameter(5, sell == null ? 0.0 : sell)
                .setParameter(6, entryDate)
                .getSingleResult();
            return n instanceof Number c && c.longValue() > 0;
        } catch (Exception e) {
            log.debug("[TradeJournal] Duplicate check failed: {}", e.getMessage());
            return false;
        }
    }

    // ── Parsing ──────────────────────────────────────────────────────────────

    static List<Map<String, Object>> parse(String filename, byte[] bytes) throws Exception {
        String name = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
        List<List<String>> grid = name.endsWith(".csv") ? csvGrid(bytes) : excelGrid(bytes);
        if (grid.isEmpty()) return List.of();
        // Headers matched by name, ignoring case, spaces, "*" and punctuation, so a re-ordered or
        // lightly renamed column still lands in the right field.
        List<String> head = grid.get(0);
        Map<Integer, String> keyAt = new LinkedHashMap<>();
        for (int i = 0; i < head.size(); i++) {
            String h = norm(head.get(i));
            for (Col c : COLUMNS) {
                if (norm(c.header()).equals(h) || norm(c.key()).equals(h)) { keyAt.put(i, c.key()); break; }
            }
        }
        if (!keyAt.containsValue("symbol") || !keyAt.containsValue("quantity") || !keyAt.containsValue("buyPrice")) {
            throw new IllegalArgumentException("the first row must hold the template's headers (Symbol, Quantity, Entry Price ...). "
                + "Download the template and fill it in.");
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int r = 1; r < grid.size(); r++) {
            List<String> cells = grid.get(r);
            Map<String, Object> m = new LinkedHashMap<>();
            boolean any = false;
            for (Map.Entry<Integer, String> e : keyAt.entrySet()) {
                String v = e.getKey() < cells.size() ? cells.get(e.getKey()).trim() : "";
                if (!v.isEmpty()) any = true;
                m.put(e.getValue(), v);
            }
            if (!any) continue;
            for (String k : List.of("entryDate", "exitDate")) m.computeIfPresent(k, (k2, v) -> normalDate(String.valueOf(v)));
            m.computeIfPresent("symbol", (k, v) -> String.valueOf(v).trim().toUpperCase(Locale.ROOT));
            m.put("_row", r + 1);
            rows.add(m);
        }
        return rows;
    }

    private static List<List<String>> excelGrid(byte[] bytes) throws Exception {
        List<List<String>> grid = new ArrayList<>();
        DataFormatter fmt = new DataFormatter(Locale.ENGLISH);
        try (InputStream in = new ByteArrayInputStream(bytes); Workbook wb = WorkbookFactory.create(in)) {
            Sheet s = wb.getSheet("Trades") != null ? wb.getSheet("Trades") : wb.getSheetAt(0);
            for (Row row : s) {
                List<String> cells = new ArrayList<>();
                for (int c = 0; c < Math.max(row.getLastCellNum(), 0); c++) {
                    Cell cell = row.getCell(c);
                    if (cell == null) { cells.add(""); continue; }
                    CellType t = cell.getCellType() == CellType.FORMULA ? cell.getCachedFormulaResultType() : cell.getCellType();
                    if (t == CellType.NUMERIC && DateUtil.isCellDateFormatted(cell)) {
                        cells.add(cell.getLocalDateTimeCellValue().toLocalDate().toString());
                    } else if (t == CellType.NUMERIC) {
                        double d = cell.getNumericCellValue();
                        cells.add(d == Math.rint(d) && Math.abs(d) < 1e15 ? String.valueOf((long) d) : String.valueOf(d));
                    } else {
                        cells.add(fmt.formatCellValue(cell));
                    }
                }
                // Keep row positions: a blank spreadsheet row still counts for "row N" messages.
                while (grid.size() < row.getRowNum()) grid.add(List.of());
                grid.add(cells);
            }
        }
        return grid;
    }

    private static List<List<String>> csvGrid(byte[] bytes) throws Exception {
        String text = new String(bytes, StandardCharsets.UTF_8);
        if (text.startsWith("﻿")) text = text.substring(1);
        List<List<String>> grid = new ArrayList<>();
        try (var parser = org.apache.commons.csv.CSVFormat.DEFAULT.parse(new java.io.StringReader(text))) {
            for (var rec : parser) {
                List<String> cells = new ArrayList<>();
                rec.forEach(cells::add);
                grid.add(cells);
            }
        }
        return grid;
    }

    private static final DateTimeFormatter[] DATE_FORMATS = {
        DateTimeFormatter.ISO_LOCAL_DATE,
        DateTimeFormatter.ofPattern("d/M/uuuu"), DateTimeFormatter.ofPattern("d-M-uuuu"),
        DateTimeFormatter.ofPattern("d-MMM-uuuu", Locale.ENGLISH), DateTimeFormatter.ofPattern("d MMM uuuu", Locale.ENGLISH),
    };

    /** YYYY-MM-DD when the text is a date in a common Indian form (day first), else unchanged. */
    static String normalDate(String v) {
        String s = v == null ? "" : v.trim();
        if (s.isEmpty()) return "";
        for (DateTimeFormatter f : DATE_FORMATS) {
            try { return LocalDate.parse(s, f).toString(); } catch (Exception ignored) { }
        }
        return s;
    }

    private static boolean isDate(String s) {
        try { LocalDate.parse(s); return true; } catch (Exception e) { return false; }
    }

    private static String norm(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[^a-z]", "");
    }

    private static String header(String key) {
        return COLUMNS.stream().filter(c -> c.key().equals(key)).map(Col::header).findFirst().orElse(key);
    }

    private static boolean blank(Object o) {
        return o == null || String.valueOf(o).trim().isEmpty();
    }

    private static Double number(Object o) {
        if (blank(o)) return null;
        try { return Double.parseDouble(String.valueOf(o).trim().replace(",", "")); } catch (Exception e) { return null; }
    }
}
