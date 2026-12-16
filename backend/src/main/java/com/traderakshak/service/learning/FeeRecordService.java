package com.traderakshak.service.learning;

import com.traderakshak.entity.User;
import com.traderakshak.security.PermissionService;
import com.traderakshak.service.AuditLog;
import com.traderakshak.service.support.SupportException;
import com.traderakshak.util.DateUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * Phase 7 manual fee records (design section 17): no payment gateway. The institute records what it received, gets a
 * receipt number, and can list and export by student and batch. A wrong entry is voided with a reason, never edited
 * or deleted, so the record stays whole for a gateway to attach to later.
 */
@Service
@RequiredArgsConstructor
public class FeeRecordService {

    static final Set<String> MODES = Set.of("CASH", "BANK", "UPI", "CHEQUE", "OTHER");

    private final JdbcTemplate jdbc;
    private final PermissionService permissions;
    private final AuditLog audit;

    void require(User u) {
        if (!permissions.of(u).contains("fees.edit")) throw new SupportException(403, "FEE-403", "Fee records are open to the Institute Admin only.");
    }

    static long inst(User u) { return u.getInstitutionId() == null ? 1L : u.getInstitutionId(); }

    public Map<String, Object> list(User u, Long student, Long batch) {
        require(u);
        List<Object> args = new ArrayList<>(List.of(inst(u)));
        StringBuilder where = new StringBuilder("f.institution_id = ?");
        if (student != null) { where.append(" AND f.student_user_id = ?"); args.add(student); }
        if (batch != null) { where.append(" AND f.batch_id = ?"); args.add(batch); }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rows", jdbc.queryForList("SELECT f.id, f.receipt_no, f.payment_date, f.amount, f.fee_due, f.payment_mode, f.payment_ref, f.fee_type, f.notes, f.is_void, f.void_reason, "
            + "f.student_user_id, su.name AS student, su.tr_user_id, f.batch_id, b.name AS batch, pu.name AS recorded_by, f.created_at FROM student_fee_payments f "
            + "LEFT JOIN users su ON su.id = f.student_user_id LEFT JOIN batches b ON b.id = f.batch_id LEFT JOIN users pu ON pu.id = f.paid_by "
            + "WHERE " + where + " ORDER BY f.id DESC LIMIT 1000", args.toArray()));
        out.put("balances", jdbc.queryForList("SELECT f.student_user_id, su.name AS student, f.batch_id, b.name AS batch, "
            + "ROUND(CAST(SUM(CASE WHEN f.is_void THEN 0 ELSE f.amount END) AS numeric), 2) AS paid, "
            + "ROUND(CAST(MAX(f.fee_due) AS numeric), 2) AS fee_due FROM student_fee_payments f LEFT JOIN users su ON su.id = f.student_user_id LEFT JOIN batches b ON b.id = f.batch_id "
            + "WHERE " + where + " GROUP BY f.student_user_id, su.name, f.batch_id, b.name ORDER BY su.name", args.toArray()));
        out.put("students", jdbc.queryForList("SELECT id, name, tr_user_id FROM users WHERE institution_id = ? AND role_code = 'STUDENT' AND status = 'active' ORDER BY name", inst(u)));
        out.put("batches", jdbc.queryForList("SELECT id, name, fee FROM batches WHERE institution_id = ? ORDER BY id DESC", inst(u)));
        out.put("modes", MODES.stream().sorted().toList());
        return out;
    }

    @Transactional
    public Map<String, Object> record(User u, Map<String, Object> b) {
        require(u);
        long student = LearningService.num(b.get("student_id"));
        if (jdbc.queryForList("SELECT id FROM users WHERE id = ? AND institution_id = ? AND role_code = 'STUDENT'", student, inst(u)).isEmpty())
            throw new SupportException(400, "FEE-010", "Choose a student of this institute.");
        Long batch = LearningService.num(b.get("batch_id")) > 0 ? (long) LearningService.num(b.get("batch_id")) : null;
        if (batch != null && jdbc.queryForList("SELECT id FROM batches WHERE id = ? AND institution_id = ?", batch, inst(u)).isEmpty())
            throw new SupportException(400, "FEE-011", "That batch is not in this institute.");
        double amount = LearningService.dbl(b.get("amount"));
        if (!(amount > 0) || amount > 10_000_000) throw new SupportException(400, "FEE-012", "Enter the amount received (more than 0).");
        double due = LearningService.dbl(b.get("fee_due"));
        if (due < 0) throw new SupportException(400, "FEE-013", "The total fee cannot be negative.");
        String mode = String.valueOf(b.getOrDefault("mode", "")).toUpperCase(Locale.ROOT);
        if (!MODES.contains(mode)) throw new SupportException(400, "FEE-014", "Choose how it was paid.");
        String date = LearningService.date(b.get("date"), "Payment date");
        if (date == null) date = DateUtil.todayDate().toString();
        if (date.compareTo(DateUtil.todayDate().toString()) > 0) throw new SupportException(400, "FEE-015", "The payment date cannot be in the future.");
        int year = Integer.parseInt(date.substring(0, 4));
        Integer n = jdbc.queryForObject("INSERT INTO fee_receipt_counter (institution_id, year, last_no) VALUES (?,?,1) "
            + "ON CONFLICT (institution_id, year) DO UPDATE SET last_no = fee_receipt_counter.last_no + 1 RETURNING last_no", Integer.class, inst(u), year);
        String receipt = "RCPT-" + year + "-" + String.format("%05d", n == null ? 1 : n);
        Long id = jdbc.queryForObject("INSERT INTO student_fee_payments (institution_id, student_user_id, amount, payment_mode, payment_ref, payment_date, fee_type, notes, paid_by, created_at, "
            + "batch_id, receipt_no, fee_due) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?) RETURNING id", Long.class,
            inst(u), student, amount, mode, LearningService.text(b.get("reference"), 80, "Reference", false), date, LearningService.text(b.get("fee_type"), 60, "Fee type", false),
            LearningService.text(b.get("notes"), 500, "Notes", false), u.getId(), DateUtil.now(), batch, receipt, due > 0 ? due : null);
        audit.record(u, "FEE_RECORDED", "student_fee_payment", id, receipt, inst(u), Map.of("amount", amount, "mode", mode, "student", student));
        return receipt(u, id);
    }

    @Transactional
    public Map<String, Object> voidIt(User u, long id, String reason) {
        require(u);
        String r = LearningService.text(reason, 300, "Reason", true);
        if (r.length() < 5) throw new SupportException(400, "FEE-016", "Give the reason (at least 5 characters).");
        if (jdbc.update("UPDATE student_fee_payments SET is_void = TRUE, void_reason = ? WHERE id = ? AND institution_id = ? AND is_void = FALSE", r, id, inst(u)) == 0)
            throw new SupportException(404, "FEE-404", "That record was not found or is already void.");
        audit.record(u, "FEE_VOIDED", "student_fee_payment", id, null, inst(u), Map.of("reason", r));
        return receipt(u, id);
    }

    /** What a printed receipt shows; the balance counts every non-void payment for the same student and batch. */
    public Map<String, Object> receipt(User u, long id) {
        require(u);
        Map<String, Object> f = jdbc.queryForList("SELECT f.*, su.name AS student, su.tr_user_id, b.name AS batch, i.name AS institute, i.address, i.gst_number, pu.name AS recorded_by "
            + "FROM student_fee_payments f LEFT JOIN users su ON su.id = f.student_user_id LEFT JOIN batches b ON b.id = f.batch_id LEFT JOIN institutions i ON i.id = f.institution_id "
            + "LEFT JOIN users pu ON pu.id = f.paid_by WHERE f.id = ? AND f.institution_id = ?", id, inst(u)).stream().findFirst()
            .orElseThrow(() -> new SupportException(404, "FEE-404", "That record was not found."));
        Double paid = jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM student_fee_payments WHERE institution_id = ? AND student_user_id = ? AND is_void = FALSE "
            + "AND COALESCE(batch_id, 0) = COALESCE(?, 0) AND id <= ?", Double.class, inst(u), f.get("student_user_id"), f.get("batch_id"), id);
        Object due = f.get("fee_due");
        f.put("paid_to_date", paid);
        f.put("balance", due instanceof Number d ? Math.round((d.doubleValue() - (paid == null ? 0 : paid)) * 100) / 100.0 : null);
        return f;
    }

    /** CSV of the list as filtered. Cells that start with = + - @ are prefixed so spreadsheets do not run them. */
    public String csv(User u, Long student, Long batch) {
        @SuppressWarnings("unchecked") List<Map<String, Object>> rows = (List<Map<String, Object>>) list(u, student, batch).get("rows");
        StringBuilder sb = new StringBuilder("Receipt,Date,Student,User ID,Batch,Amount,Total fee,Mode,Reference,Fee type,Notes,Void,Void reason,Recorded by\n");
        for (Map<String, Object> r : rows) {
            Object[] v = {r.get("receipt_no"), r.get("payment_date"), r.get("student"), r.get("tr_user_id"), r.get("batch"), r.get("amount"), r.get("fee_due"), r.get("payment_mode"),
                r.get("payment_ref"), r.get("fee_type"), r.get("notes"), Boolean.TRUE.equals(r.get("is_void")) ? "Yes" : "No", r.get("void_reason"), r.get("recorded_by")};
            for (int i = 0; i < v.length; i++) sb.append(i == 0 ? "" : ",").append(cell(v[i]));
            sb.append('\n');
        }
        return sb.toString();
    }

    static String cell(Object o) {
        String s = o == null ? "" : String.valueOf(o);
        if (!s.isEmpty() && "=+-@\t\r".indexOf(s.charAt(0)) >= 0 && !(o instanceof Number)) s = "'" + s;
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }
}
