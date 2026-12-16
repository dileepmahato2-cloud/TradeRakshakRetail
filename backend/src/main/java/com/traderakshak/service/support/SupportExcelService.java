package com.traderakshak.service.support;

import com.traderakshak.entity.User;
import com.traderakshak.repository.UserRepository;
import com.traderakshak.service.support.SupportDeskService.Kind;
import lombok.RequiredArgsConstructor;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Phase 6: Excel upload and download with the two supplied templates (TradeRakshak_SystemIssue_Template.xlsx and
 * TradeRakshak_Feedback_Template.xlsx). A desk uploads a filled first sheet; every row is checked and gets its own
 * error, and only a file with no errors is imported (a preview runs the same checks and writes nothing).
 */
@Service
@RequiredArgsConstructor
public class SupportExcelService {

    static final int MAX_ROWS = 500;
    static final List<String> ISSUE_HEADERS = List.of("User ID*", "Module*", "Title*", "Description*", "Impact*",
        "Observed On* (DD-MM-YYYY HH:MM)", "Steps to Reproduce", "Error Message", "Browser / Device");
    static final List<String> FEEDBACK_HEADERS = List.of("User ID*", "Category*", "Module*", "Title*", "Description*", "Rating (1-5)*", "Suggestion");
    static final DateTimeFormatter OBSERVED = DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm");
    /** The templates say: no passwords, OTPs, PINs or full bank / demat numbers. Long digit runs are refused. */
    static final Pattern SECRET_LIKE = Pattern.compile("(?i)(password|passwd|\\botp\\b|\\bpin\\b)\\s*[:=]|\\d{11,}");

    private final SupportDeskService desk;
    private final UserRepository users;

    public byte[] template(Kind k) throws IOException {
        try (InputStream in = new ClassPathResource(k == Kind.ISSUE ? "support-templates/system-issue-template.xlsx" : "support-templates/feedback-template.xlsx").getInputStream()) {
            return in.readAllBytes();
        }
    }

    /** Checks every row; with {@code commit} and no errors at all, raises each one for the user named on it. */
    public Map<String, Object> upload(User actor, Kind k, byte[] file, boolean commit) {
        if (!desk.has(actor, SupportDeskService.deskPerm(k))) throw new SupportException(403, "SUP-403", "Only the desk can upload requests.");
        List<List<String>> rows = read(file, k == Kind.ISSUE ? ISSUE_HEADERS : FEEDBACK_HEADERS);
        List<Map<String, Object>> report = new ArrayList<>();
        List<Map.Entry<User, Map<String, Object>>> good = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            List<String> r = rows.get(i);
            if (r.stream().allMatch(String::isBlank)) continue;
            List<String> errors = new ArrayList<>();
            Map<String, Object> body = new LinkedHashMap<>();
            User raiser = null;
            String userId = r.get(0);
            if (userId.isBlank()) errors.add("User ID is empty.");
            else {
                raiser = users.findByTrUserId(userId).orElse(null);
                if (raiser == null) errors.add("No login has User ID " + userId + ".");
            }
            if (k == Kind.ISSUE) checkIssue(r, body, errors); else checkFeedback(r, body, errors);
            for (String cell : r) if (SECRET_LIKE.matcher(cell).find()) { errors.add("A cell looks like a password, OTP, PIN or account number. Remove it."); break; }
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("row", i + 2);
            line.put("user_id", userId);
            line.put("title", r.get(k == Kind.ISSUE ? 2 : 3));
            line.put("ok", errors.isEmpty());
            line.put("errors", errors);
            report.add(line);
            if (errors.isEmpty()) good.add(Map.entry(raiser, body));
        }
        if (report.isEmpty()) throw new SupportException(400, "SUP-030", "The first sheet has no rows from row 2.");
        if (report.size() > MAX_ROWS) throw new SupportException(400, "SUP-031", "At most " + MAX_ROWS + " rows per file; this one has " + report.size() + ".");
        long bad = report.stream().filter(l -> !Boolean.TRUE.equals(l.get("ok"))).count();
        List<String> refs = new ArrayList<>();
        if (commit && bad == 0) {
            for (Map.Entry<User, Map<String, Object>> g : good) {
                Map<String, Object> made = k == Kind.ISSUE ? desk.createIssue(actor, g.getKey(), g.getValue()) : desk.createFeedback(actor, g.getKey(), g.getValue());
                refs.add(String.valueOf(made.get("ref_no")));
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rows", report);
        out.put("total", report.size());
        out.put("errors", bad);
        out.put("imported", refs.size());
        out.put("refs", refs);
        out.put("committed", commit && bad == 0);
        return out;
    }

    private static void checkIssue(List<String> r, Map<String, Object> b, List<String> errors) {
        String module = r.get(1), title = r.get(2), description = r.get(3), impact = r.get(4), observed = r.get(5);
        if (!SupportDeskService.MODULES.contains(module)) errors.add(module.isBlank() ? "Module is empty." : "Module \"" + module + "\" is not in the list.");
        if (title.isBlank()) errors.add("Title is empty."); else if (title.length() > 160) errors.add("Title is longer than 160 characters.");
        if (description.isBlank()) errors.add("Description is empty."); else if (description.length() > 5000) errors.add("Description is longer than 5,000 characters.");
        String code = SupportDeskService.IMPACT_LABELS.get(impact);
        if (code == null) errors.add(impact.isBlank() ? "Impact is empty." : "Impact \"" + impact + "\" is not in the list.");
        LocalDateTime at = null;
        if (observed.isBlank()) errors.add("Observed On is empty.");
        else {
            try { at = LocalDateTime.parse(observed, OBSERVED); } catch (Exception e) { errors.add("Observed On must be DD-MM-YYYY HH:MM, for example 15-12-2026 10:05."); }
            if (at != null && at.isAfter(LocalDateTime.now(SupportSla.IST).plusMinutes(5))) errors.add("Observed On is in the future.");
        }
        b.put("module", module);
        b.put("title", title);
        String err = r.get(7);
        b.put("description", err.isBlank() ? description : description + "\n\nError message: " + err);
        b.put("impact", code);
        b.put("observedAt", at == null ? observed : at.toString().replace('T', ' '));
        b.put("steps", r.get(6));
        b.put("clientInfo", r.get(8));
    }

    private static void checkFeedback(List<String> r, Map<String, Object> b, List<String> errors) {
        String category = r.get(1), module = r.get(2), title = r.get(3), description = r.get(4), rating = r.get(5);
        if (!SupportDeskService.CATEGORIES.contains(category)) errors.add(category.isBlank() ? "Category is empty." : "Category \"" + category + "\" is not in the list.");
        if (!SupportDeskService.MODULES.contains(module)) errors.add(module.isBlank() ? "Module is empty." : "Module \"" + module + "\" is not in the list.");
        if (title.isBlank()) errors.add("Title is empty."); else if (title.length() > 160) errors.add("Title is longer than 160 characters.");
        if (description.isBlank()) errors.add("Description is empty."); else if (description.length() > 5000) errors.add("Description is longer than 5,000 characters.");
        int score = 0;
        try { score = (int) Double.parseDouble(rating); } catch (Exception ignored) { }
        if (score < 1 || score > 5 || !rating.matches("[1-5](\\.0+)?")) errors.add("Rating must be a whole number from 1 to 5.");
        b.put("category", category);
        b.put("module", module);
        b.put("title", title);
        b.put("description", description);
        b.put("rating", score);
        b.put("suggestion", r.get(6));
    }

    /** The first sheet, from row 2, as text. The header row must match the template exactly (no renamed or moved columns). */
    static List<List<String>> read(byte[] file, List<String> headers) {
        try (Workbook book = WorkbookFactory.create(new ByteArrayInputStream(file))) {
            Sheet sheet = book.getSheetAt(0);
            DataFormatter fmt = new DataFormatter(Locale.ENGLISH);
            Row head = sheet.getRow(0);
            for (int c = 0; c < headers.size(); c++) {
                String got = head == null ? "" : fmt.formatCellValue(head.getCell(c)).trim();
                if (!headers.get(c).equalsIgnoreCase(got))
                    throw new SupportException(400, "SUP-032", "Column " + (char) ('A' + c) + " should be \"" + headers.get(c) + "\" but is \"" + got + "\". Use the template without renaming or moving columns.");
            }
            List<List<String>> rows = new ArrayList<>();
            for (int i = 1; i <= Math.min(sheet.getLastRowNum(), MAX_ROWS + 1); i++) {
                Row row = sheet.getRow(i);
                List<String> cells = new ArrayList<>();
                for (int c = 0; c < headers.size(); c++) {
                    Cell cell = row == null ? null : row.getCell(c);
                    String v;
                    if (cell != null && cell.getCellType() == CellType.NUMERIC && DateUtil.isCellDateFormatted(cell))
                        v = cell.getLocalDateTimeCellValue().format(OBSERVED);
                    else v = cell == null ? "" : fmt.formatCellValue(cell);
                    cells.add(v.trim());
                }
                rows.add(cells);
            }
            while (!rows.isEmpty() && rows.get(rows.size() - 1).stream().allMatch(String::isBlank)) rows.remove(rows.size() - 1);
            return rows;
        } catch (SupportException e) {
            throw e;
        } catch (Exception e) {
            throw new SupportException(400, "SUP-033", "This is not a readable .xlsx file.");
        }
    }

    /** The desk's queue, in the template's column order plus what the system set. */
    public byte[] export(User actor, Kind k) throws IOException {
        Map<String, Object> data = k == Kind.ISSUE ? desk.issueDesk(actor) : desk.feedbackDesk(actor);
        @SuppressWarnings("unchecked") List<Map<String, Object>> rows = (List<Map<String, Object>>) data.get("rows");
        try (XSSFWorkbook book = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet s = book.createSheet(k == Kind.ISSUE ? "System Issues" : "Feedback");
            List<String> cols = k == Kind.ISSUE
                ? List.of("Ref", "Priority", "Status", "Module", "Title", "Raised by", "Owner", "Raised on", "Response due", "Resolution due", "Time left (min)", "Breached", "Sample")
                : List.of("Ref", "Status", "Category", "Module", "Title", "Rating", "Raised by", "Owner", "Raised on", "Sample");
            CellStyle bold = book.createCellStyle();
            Font f = book.createFont(); f.setBold(true); bold.setFont(f);
            Row h = s.createRow(0);
            for (int c = 0; c < cols.size(); c++) { Cell cell = h.createCell(c); cell.setCellValue(cols.get(c)); cell.setCellStyle(bold); }
            int i = 1;
            for (Map<String, Object> r : rows) {
                Row row = s.createRow(i++);
                List<Object> v = k == Kind.ISSUE
                    ? Arrays.asList(r.get("ref_no"), r.get("priority"), SupportDeskService.label(SupportDeskService.str(r.get("status"))), r.get("module"), r.get("title"),
                        r.get("raised_by_name"), r.get("assigned_name"), r.get("created_at"), r.get("response_due"), r.get("resolution_due"), r.get("minutes_left"),
                        Boolean.TRUE.equals(r.get("breached")) ? "Yes" : "No", Boolean.TRUE.equals(r.get("is_sample")) ? "Yes" : "No")
                    : Arrays.asList(r.get("ref_no"), SupportDeskService.label(SupportDeskService.str(r.get("status"))), r.get("category"), r.get("module"), r.get("title"),
                        r.get("rating"), r.get("raised_by_name"), r.get("assigned_name"), r.get("created_at"), Boolean.TRUE.equals(r.get("is_sample")) ? "Yes" : "No");
                for (int c = 0; c < v.size(); c++) {
                    Object o = v.get(c);
                    if (o instanceof Number n) row.createCell(c).setCellValue(n.doubleValue());
                    else row.createCell(c).setCellValue(o == null ? "" : String.valueOf(o));
                }
            }
            for (int c = 0; c < cols.size(); c++) s.setColumnWidth(c, 18 * 256);
            book.write(out);
            return out.toByteArray();
        }
    }
}
