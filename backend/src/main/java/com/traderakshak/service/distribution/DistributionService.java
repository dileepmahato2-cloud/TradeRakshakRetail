package com.traderakshak.service.distribution;

import com.traderakshak.entity.User;
import com.traderakshak.security.PermissionService;
import com.traderakshak.service.AuditLog;
import com.traderakshak.service.support.NotificationCenterService;
import com.traderakshak.service.support.SupportException;
import com.traderakshak.util.DateUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.util.*;

/**
 * Phase 9: distributor network (levels 1 to 3) and income.
 *
 * <p>A sale walks up the chain from the selling distributor: each node earns what the rule for its own level says
 * (percent of the sale or a fixed amount, capped), held for the rule's hold days. Entries are never changed; a
 * correction is a reversal entry. A statement collects every released, not-yet-stated entry up to its end date and
 * takes TDS by the rule in force on that date, counting the whole financial year towards the threshold.</p>
 */
@Service
@lombok.extern.slf4j.Slf4j
@RequiredArgsConstructor
public class DistributionService {

    public static final String VIEW = "distributor.view", EDIT = "distribution.edit", APPROVE = "distribution.approve";
    static final Set<String> EVENTS = Set.of("SALE", "RENEWAL");
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String CODE_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    private final JdbcTemplate jdbc;
    private final PermissionService permissions;
    private final AuditLog audit;
    private final NotificationCenterService notices;

    void require(User u, String perm) {
        if (!permissions.of(u).contains(perm)) throw new SupportException(403, "DST-403", "This is not open to this login.");
    }

    Map<String, Object> one(String sql, Object... args) { return rows(sql, args).stream().findFirst().orElse(null); }

    /** Rows with DATE columns as YYYY-MM-DD and timestamps as ISO text, so screens never see epoch milliseconds. */
    List<Map<String, Object>> rows(String sql, Object... args) {
        List<Map<String, Object>> list = jdbc.queryForList(sql, args);
        for (Map<String, Object> m : list) m.replaceAll((k, v) -> v instanceof java.sql.Date d ? d.toLocalDate().toString()
            : v instanceof java.sql.Timestamp t ? t.toInstant().toString() : v);
        return list;
    }

    // ── Pure rules (unit-tested) ────────────────────────────────────────────

    /** What one rule pays on a sale: percent of the amount or the fixed amount, never above the cap, in paise. */
    public static BigDecimal ruleAmount(String basis, BigDecimal value, BigDecimal cap, BigDecimal saleAmount) {
        BigDecimal raw = "FIXED".equals(basis) ? value : saleAmount.multiply(value).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
        if (cap != null && raw.compareTo(cap) > 0) raw = cap;
        return raw.setScale(2, RoundingMode.HALF_UP);
    }

    /** Indian financial year of a date, e.g. 2026-27 for 16 Dec 2026 and 2025-26 for 31 Mar 2026. */
    public static String fy(LocalDate d) {
        int start = d.getMonthValue() >= 4 ? d.getYear() : d.getYear() - 1;
        return start + "-" + String.format("%02d", (start + 1) % 100);
    }

    /**
     * TDS on a statement. Nothing is deducted while the year's income (earlier statements plus this one) stays at or
     * under the threshold; once over it, everything of the year not yet taxed is taxed, rounded to the rupee.
     * @return {base, tds}
     */
    public static BigDecimal[] tds(BigDecimal fyGrossBefore, BigDecimal fyBaseBefore, BigDecimal gross, BigDecimal threshold, BigDecimal ratePct) {
        BigDecimal cumulative = fyGrossBefore.add(gross);
        if (cumulative.compareTo(threshold) <= 0) return new BigDecimal[]{BigDecimal.ZERO.setScale(2), BigDecimal.ZERO.setScale(2)};
        BigDecimal base = cumulative.subtract(fyBaseBefore).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
        BigDecimal tax = base.multiply(ratePct).divide(BigDecimal.valueOf(100), 0, RoundingMode.HALF_UP).setScale(2);
        return new BigDecimal[]{base, tax};
    }

    static String referralCode() {
        StringBuilder sb = new StringBuilder("D");
        for (int i = 0; i < 7; i++) sb.append(CODE_CHARS.charAt(RANDOM.nextInt(CODE_CHARS.length())));
        return sb.toString();
    }

    static BigDecimal money(Object o, String label) {
        try {
            BigDecimal v = new BigDecimal(String.valueOf(o).trim()).setScale(2, RoundingMode.HALF_UP);
            if (v.compareTo(BigDecimal.ZERO) <= 0 || v.compareTo(new BigDecimal("100000000")) > 0) throw new NumberFormatException();
            return v;
        } catch (Exception e) { throw new SupportException(400, "DST-010", label + " must be an amount above 0."); }
    }

    static LocalDate day(Object o, String label, LocalDate dflt) {
        String s = o == null ? "" : String.valueOf(o).trim();
        if (s.isEmpty()) { if (dflt != null) return dflt; throw new SupportException(400, "DST-011", label + " is required."); }
        try { return LocalDate.parse(s); } catch (Exception e) { throw new SupportException(400, "DST-011", label + " must be a date (YYYY-MM-DD)."); }
    }

    static String product(Object o) {
        String p = o == null ? "" : String.valueOf(o).trim().toUpperCase(Locale.ROOT);
        if (!p.matches("[A-Z0-9_-]{2,40}")) throw new SupportException(400, "DST-012", "The product code is 2 to 40 letters, digits, _ or -.");
        return p;
    }

    static String text(Object o, int max, String label, boolean required) {
        String v = o == null ? "" : String.valueOf(o).replaceAll("[\\p{Cntrl}&&[^\n]]", "").trim();
        if (required && v.isEmpty()) throw new SupportException(400, "DST-013", label + " is required.");
        if (v.length() > max) throw new SupportException(400, "DST-014", label + " may be at most " + max + " characters.");
        return v;
    }

    // ── Admin: network ──────────────────────────────────────────────────────

    public Map<String, Object> overview(User u) {
        require(u, EDIT);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("nodes", rows("SELECT n.id, n.user_id, u.name, u.tr_user_id, n.level, n.parent_id, pu.name AS parent, n.referral_code, n.status, n.pan_verified, "
            + "(SELECT COUNT(*) FROM distributor_node c WHERE c.parent_id = n.id) AS direct, "
            + "(SELECT COALESCE(SUM(amount), 0) FROM income_entry e WHERE e.node_id = n.id AND e.statement_id IS NULL) AS unstated "
            + "FROM distributor_node n JOIN users u ON u.id = n.user_id LEFT JOIN distributor_node pn ON pn.id = n.parent_id LEFT JOIN users pu ON pu.id = pn.user_id ORDER BY n.level, u.name"));
        out.put("rules", rows("SELECT * FROM income_rule ORDER BY product_code, event, level, valid_from DESC"));
        out.put("tds_rules", rows("SELECT * FROM tds_rule ORDER BY valid_from DESC"));
        out.put("other_income", rows("SELECT o.*, u.name, ru.name AS requested_by_name, du.name AS decided_by_name FROM other_income o JOIN distributor_node n ON n.id = o.node_id "
            + "JOIN users u ON u.id = n.user_id LEFT JOIN users ru ON ru.id = o.requested_by LEFT JOIN users du ON du.id = o.decided_by ORDER BY o.id DESC LIMIT 200"));
        out.put("entries", entries(null));
        out.put("statements", rows("SELECT s.id, s.statement_no, s.period_from, s.period_to, s.fy, s.gross, s.tds, s.net, s.entry_count, s.created_at, u.name "
            + "FROM income_statement s JOIN distributor_node n ON n.id = s.node_id JOIN users u ON u.id = n.user_id ORDER BY s.id DESC LIMIT 200"));
        out.put("products", jdbc.queryForList("SELECT DISTINCT product_code FROM income_rule ORDER BY 1", String.class));
        out.put("me_id", u.getId());
        out.put("can_approve", permissions.of(u).contains(APPROVE));
        return out;
    }

    List<Map<String, Object>> entries(Long nodeId) {
        return rows("SELECT e.id, e.node_id, u.name, n.level, e.kind, e.product_code, e.sale_ref, e.sale_amount, e.amount, e.earned_on, e.hold_until, e.reverses_id, "
            + "e.note, e.statement_id, s.statement_no, su.name AS seller, (SELECT r.id FROM income_entry r WHERE r.reverses_id = e.id) AS reversed_by "
            + "FROM income_entry e JOIN distributor_node n ON n.id = e.node_id JOIN users u ON u.id = n.user_id LEFT JOIN income_statement s ON s.id = e.statement_id "
            + "LEFT JOIN distributor_node sn ON sn.id = e.seller_node_id LEFT JOIN users su ON su.id = sn.user_id "
            + (nodeId == null ? "" : "WHERE e.node_id = ? ") + "ORDER BY e.id DESC LIMIT 500", nodeId == null ? new Object[0] : new Object[]{nodeId});
    }

    /** Logins that may become distributors: Distributor logins without a node, and retail subscribers. */
    public List<Map<String, Object>> candidates(User u) {
        require(u, EDIT);
        return rows("SELECT id, name, tr_user_id, role_code FROM users WHERE role_code IN ('DISTRIBUTOR', 'RETAIL') AND COALESCE(status, 'active') = 'active' "
            + "AND id NOT IN (SELECT user_id FROM distributor_node) ORDER BY role_code, name LIMIT 500");
    }

    @Transactional
    public Map<String, Object> addNode(User u, Map<String, Object> b) {
        require(u, EDIT);
        long userId = ((Number) Optional.ofNullable(b.get("user_id")).orElseThrow(() -> new SupportException(400, "DST-020", "Choose the login."))).longValue();
        Map<String, Object> user = one("SELECT id, name, role_code, user_type FROM users WHERE id = ?", userId);
        if (user == null || !Set.of("DISTRIBUTOR", "RETAIL").contains(String.valueOf(user.get("role_code"))))
            throw new SupportException(400, "DST-021", "Only Distributor logins and retail subscribers can join the network.");
        if (one("SELECT id FROM distributor_node WHERE user_id = ?", userId) != null) throw new SupportException(409, "DST-022", "This login is already in the network.");
        Long parent = b.get("parent_id") instanceof Number n ? n.longValue() : null;
        int level = 1;
        if (parent != null) {
            Map<String, Object> p = one("SELECT id, level, status FROM distributor_node WHERE id = ?", parent);
            if (p == null) throw new SupportException(400, "DST-023", "That upline was not found.");
            if (((Number) p.get("level")).intValue() >= 3) throw new SupportException(409, "DST-024", "A level 3 distributor cannot have a downline.");
            if (!"ACTIVE".equals(p.get("status"))) throw new SupportException(409, "DST-025", "The upline is not active.");
            level = ((Number) p.get("level")).intValue() + 1;
        }
        String code = referralCode();
        while (one("SELECT id FROM distributor_node WHERE referral_code = ?", code) != null) code = referralCode();
        Long id = jdbc.queryForObject("INSERT INTO distributor_node (user_id, parent_id, level, referral_code, created_by) VALUES (?,?,?,?,?) RETURNING id",
            Long.class, userId, parent, level, code, u.getId());
        if ("RETAIL".equals(user.get("role_code")))
            jdbc.update("UPDATE users SET role = 'distributor', user_type = CASE WHEN NULLIF(trim(user_type), '') IS NULL THEN user_type ELSE 'distributor' END WHERE id = ?", userId);
        audit.record(u, "DISTRIBUTOR_ADDED", "distributor_node", id, String.valueOf(user.get("name")), null, Map.of("level", level, "parent", parent == null ? "none" : parent, "was", user.get("role_code")));
        notices.notify(userId, "DISTRIBUTOR_JOINED", "You are a level " + level + " distributor", "Your referral code is " + code + ". Open My Network & Income.", "/distributor");
        return overview(u);
    }

    @Transactional
    public Map<String, Object> updateNode(User u, long id, Map<String, Object> b) {
        require(u, EDIT);
        Map<String, Object> n = one("SELECT * FROM distributor_node WHERE id = ?", id);
        if (n == null) throw new SupportException(404, "DST-404", "That distributor was not found.");
        if (b.containsKey("status")) {
            String s = String.valueOf(b.get("status"));
            if (!Set.of("ACTIVE", "SUSPENDED", "CLOSED").contains(s)) throw new SupportException(400, "DST-026", "Status is Active, Suspended or Closed.");
            jdbc.update("UPDATE distributor_node SET status = ? WHERE id = ?", s, id);
        }
        if (b.get("pan_verified") instanceof Boolean pv) jdbc.update("UPDATE distributor_node SET pan_verified = ? WHERE id = ?", pv, id);
        audit.record(u, "DISTRIBUTOR_CHANGED", "distributor_node", id, null, null, b);
        return overview(u);
    }

    // ── Admin: rules ────────────────────────────────────────────────────────

    @Transactional
    public Map<String, Object> addRule(User u, Map<String, Object> b) {
        require(u, EDIT);
        String product = product(b.get("product_code"));
        String event = String.valueOf(b.getOrDefault("event", "SALE"));
        if (!EVENTS.contains(event)) throw new SupportException(400, "DST-030", "Event is Sale or Renewal.");
        int level = b.get("level") instanceof Number n ? n.intValue() : 0;
        if (level < 1 || level > 3) throw new SupportException(400, "DST-031", "Level is 1, 2 or 3.");
        String basis = String.valueOf(b.getOrDefault("basis", "PERCENT"));
        if (!Set.of("PERCENT", "FIXED").contains(basis)) throw new SupportException(400, "DST-032", "Basis is percent or fixed.");
        BigDecimal value = money(b.get("value"), "The rate");
        if ("PERCENT".equals(basis) && value.compareTo(BigDecimal.valueOf(100)) > 0) throw new SupportException(400, "DST-033", "A percent is at most 100.");
        String capRaw = b.get("cap_amount") == null ? "" : String.valueOf(b.get("cap_amount")).trim();
        BigDecimal cap = capRaw.isEmpty() ? null : money(capRaw, "The cap");
        int hold = b.get("hold_days") instanceof Number n ? n.intValue() : 0;
        if (hold < 0 || hold > 365) throw new SupportException(400, "DST-034", "Hold days are 0 to 365.");
        LocalDate from = day(b.get("valid_from"), "Start date", null);
        LocalDate to = b.get("valid_to") == null || String.valueOf(b.get("valid_to")).isBlank() ? null : day(b.get("valid_to"), "End date", null);
        if (to != null && to.isBefore(from)) throw new SupportException(400, "DST-035", "The end date is before the start date.");
        // One rule per product, event and level at any date.
        Integer clash = jdbc.queryForObject("SELECT COUNT(*) FROM income_rule WHERE product_code = ? AND event = ? AND level = ? "
            + "AND valid_from <= COALESCE(?::date, DATE '9999-12-31') AND COALESCE(valid_to, DATE '9999-12-31') >= ?::date", Integer.class,
            product, event, level, to == null ? null : to.toString(), from.toString());
        if (clash != null && clash > 0) throw new SupportException(409, "DST-036", "A rule for this product, event and level already covers part of these dates. Close it first.");
        // Percent rules of the three levels together may not pass 100% of the sale on any date.
        if ("PERCENT".equals(basis)) {
            BigDecimal others = jdbc.queryForObject("SELECT COALESCE(SUM(m), 0) FROM (SELECT level, MAX(value) AS m FROM income_rule WHERE product_code = ? AND event = ? AND basis = 'PERCENT' "
                + "AND level <> ? AND valid_from <= COALESCE(?::date, DATE '9999-12-31') AND COALESCE(valid_to, DATE '9999-12-31') >= ?::date GROUP BY level) t", BigDecimal.class,
                product, event, level, to == null ? null : to.toString(), from.toString());
            if (others != null && others.add(value).compareTo(BigDecimal.valueOf(100)) > 0)
                throw new SupportException(409, "DST-037", "The three levels together would pay more than 100% of the sale.");
        }
        Long id = jdbc.queryForObject("INSERT INTO income_rule (product_code, event, level, basis, value, cap_amount, hold_days, valid_from, valid_to, note, created_by) "
            + "VALUES (?,?,?,?,?,?,?,?,?,?,?) RETURNING id", Long.class, product, event, level, basis, value, cap, hold, java.sql.Date.valueOf(from),
            to == null ? null : java.sql.Date.valueOf(to), text(b.get("note"), 300, "Note", false), u.getId());
        audit.record(u, "INCOME_RULE_ADDED", "income_rule", id, product + " L" + level, null, b);
        return overview(u);
    }

    /** A rule is only ever closed: its end date may not fall before income already earned under it. */
    @Transactional
    public Map<String, Object> closeRule(User u, long id, Object validTo) {
        require(u, EDIT);
        Map<String, Object> r = one("SELECT * FROM income_rule WHERE id = ?", id);
        if (r == null) throw new SupportException(404, "DST-404", "That rule was not found.");
        LocalDate to = day(validTo, "End date", null);
        LocalDate from = LocalDate.parse(String.valueOf(r.get("valid_from")));
        if (to.isBefore(from)) throw new SupportException(400, "DST-035", "The end date is before the start date.");
        if (r.get("valid_to") != null && !to.isBefore(LocalDate.parse(String.valueOf(r.get("valid_to"))))) throw new SupportException(409, "DST-038", "A rule can only be closed earlier, not extended.");
        java.sql.Date last = jdbc.queryForObject("SELECT MAX(earned_on) FROM income_entry WHERE rule_id = ?", java.sql.Date.class, id);
        if (last != null && to.isBefore(last.toLocalDate())) throw new SupportException(409, "DST-039", "Income was earned under this rule on " + last + "; it cannot end before that.");
        jdbc.update("UPDATE income_rule SET valid_to = ? WHERE id = ?", java.sql.Date.valueOf(to), id);
        audit.record(u, "INCOME_RULE_CLOSED", "income_rule", id, null, null, Map.of("valid_to", to.toString()));
        return overview(u);
    }

    @Transactional
    public Map<String, Object> addTdsRule(User u, Map<String, Object> b) {
        require(u, EDIT);
        String section = text(b.get("section"), 12, "Section", true).toUpperCase(Locale.ROOT);
        BigDecimal rate = pct(b.get("rate_pct"), "The rate"), noPan = pct(b.get("rate_no_pan_pct"), "The rate without PAN");
        String thrRaw = b.get("threshold_fy") == null ? "0" : String.valueOf(b.get("threshold_fy")).trim();
        BigDecimal threshold;
        try { threshold = new BigDecimal(thrRaw.isEmpty() ? "0" : thrRaw).setScale(2, RoundingMode.HALF_UP); } catch (Exception e) { throw new SupportException(400, "DST-041", "The yearly threshold must be an amount."); }
        if (threshold.signum() < 0) throw new SupportException(400, "DST-041", "The yearly threshold cannot be negative.");
        LocalDate from = day(b.get("valid_from"), "Start date", null);
        Integer clash = jdbc.queryForObject("SELECT COUNT(*) FROM tds_rule WHERE COALESCE(valid_to, DATE '9999-12-31') >= ?::date", Integer.class, from.toString());
        if (clash != null && clash > 0) throw new SupportException(409, "DST-042", "A TDS rule already covers this start date. Close it first, the day before.");
        Long id = jdbc.queryForObject("INSERT INTO tds_rule (section, rate_pct, rate_no_pan_pct, threshold_fy, valid_from, note, created_by) VALUES (?,?,?,?,?,?,?) RETURNING id",
            Long.class, section, rate, noPan, threshold, java.sql.Date.valueOf(from), text(b.get("note"), 300, "Note", false), u.getId());
        audit.record(u, "TDS_RULE_ADDED", "tds_rule", id, section, null, b);
        return overview(u);
    }

    @Transactional
    public Map<String, Object> closeTdsRule(User u, long id, Object validTo) {
        require(u, EDIT);
        Map<String, Object> r = one("SELECT * FROM tds_rule WHERE id = ?", id);
        if (r == null) throw new SupportException(404, "DST-404", "That TDS rule was not found.");
        LocalDate to = day(validTo, "End date", null);
        if (to.isBefore(LocalDate.parse(String.valueOf(r.get("valid_from"))))) throw new SupportException(400, "DST-035", "The end date is before the start date.");
        if (r.get("valid_to") != null) throw new SupportException(409, "DST-038", "This rule is already closed.");
        java.sql.Date last = jdbc.queryForObject("SELECT MAX(period_to) FROM income_statement WHERE tds_rule_id = ?", java.sql.Date.class, id);
        if (last != null && to.isBefore(last.toLocalDate())) throw new SupportException(409, "DST-039", "A statement to " + last + " used this rule; it cannot end before that.");
        jdbc.update("UPDATE tds_rule SET valid_to = ? WHERE id = ?", java.sql.Date.valueOf(to), id);
        audit.record(u, "TDS_RULE_CLOSED", "tds_rule", id, null, null, Map.of("valid_to", to.toString()));
        return overview(u);
    }

    static BigDecimal pct(Object o, String label) {
        try {
            BigDecimal v = new BigDecimal(String.valueOf(o).trim()).setScale(2, RoundingMode.HALF_UP);
            if (v.signum() < 0 || v.compareTo(BigDecimal.valueOf(100)) > 0) throw new NumberFormatException();
            return v;
        } catch (Exception e) { throw new SupportException(400, "DST-040", label + " must be a percent from 0 to 100."); }
    }

    // ── Calculator and sales ────────────────────────────────────────────────

    /** The chain from the seller upwards: seller, upline, upline's upline. */
    List<Map<String, Object>> chain(long sellerNodeId) {
        List<Map<String, Object>> out = new ArrayList<>();
        Long id = sellerNodeId;
        while (id != null && out.size() < 3) {
            Map<String, Object> n = one("SELECT n.id, n.level, n.parent_id, n.status, n.user_id, u.name FROM distributor_node n JOIN users u ON u.id = n.user_id WHERE n.id = ?", id);
            if (n == null) break;
            out.add(n);
            id = n.get("parent_id") == null ? null : ((Number) n.get("parent_id")).longValue();
        }
        return out;
    }

    /**
     * What a sale would pay, writing nothing. With a seller, the real chain is used; with only a level, the split for
     * a seller of that level (and its upline levels) is shown.
     */
    public Map<String, Object> calculate(User u, Map<String, Object> b) {
        boolean admin = permissions.of(u).contains(EDIT);
        if (!admin) require(u, VIEW);
        String product = product(b.get("product_code"));
        String event = String.valueOf(b.getOrDefault("event", "SALE"));
        if (!EVENTS.contains(event)) throw new SupportException(400, "DST-030", "Event is Sale or Renewal.");
        BigDecimal amount = money(b.get("amount"), "The sale amount");
        LocalDate on = day(b.get("date"), "Sale date", DateUtil.todayDate());
        List<Map<String, Object>> chain;
        if (!admin) {
            Map<String, Object> me = one("SELECT id FROM distributor_node WHERE user_id = ?", u.getId());
            if (me == null) throw new SupportException(404, "DST-404", "This login is not in the network yet.");
            chain = chain(((Number) me.get("id")).longValue());
        } else if (b.get("seller_node_id") instanceof Number n) {
            chain = chain(n.longValue());
            if (chain.isEmpty()) throw new SupportException(404, "DST-404", "That distributor was not found.");
        } else {
            int level = b.get("level") instanceof Number n ? n.intValue() : 3;
            if (level < 1 || level > 3) throw new SupportException(400, "DST-031", "Level is 1, 2 or 3.");
            chain = new ArrayList<>();
            for (int l = level; l >= 1; l--) chain.add(new LinkedHashMap<>(Map.of("level", l, "status", "ACTIVE", "name", "Level " + l)));
        }
        return split(product, event, amount, on, chain, admin);
    }

    Map<String, Object> split(String product, String event, BigDecimal amount, LocalDate on, List<Map<String, Object>> chain, boolean showNames) {
        List<Map<String, Object>> rows = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (Map<String, Object> n : chain) {
            int level = ((Number) n.get("level")).intValue();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("level", level);
            row.put("node_id", n.get("id"));
            row.put("name", showNames || n.get("id") == null ? n.get("name") : (n == chain.get(0) ? "You" : "Upline (level " + level + ")"));
            Map<String, Object> r = rule(product, event, level, on);
            if (r == null) { row.put("amount", null); row.put("reason", "No rule for level " + level + " on " + on + "."); }
            else if (!"ACTIVE".equals(n.get("status"))) { row.put("amount", null); row.put("reason", "Not active: earns nothing."); }
            else {
                BigDecimal cap = (BigDecimal) r.get("cap_amount"), value = (BigDecimal) r.get("value");
                BigDecimal a = ruleAmount((String) r.get("basis"), value, cap, amount);
                row.put("rule_id", r.get("id"));
                row.put("basis", r.get("basis"));
                row.put("value", value);
                row.put("cap", cap);
                row.put("capped", cap != null && ruleAmount((String) r.get("basis"), value, null, amount).compareTo(cap) > 0);
                row.put("amount", a);
                row.put("hold_until", on.plusDays(((Number) r.get("hold_days")).intValue()).toString());
                total = total.add(a);
            }
            rows.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("product_code", product);
        out.put("event", event);
        out.put("amount", amount);
        out.put("date", on.toString());
        out.put("rows", rows);
        out.put("total", total);
        out.put("note", "A preview: nothing is saved.");
        return out;
    }

    Map<String, Object> rule(String product, String event, int level, LocalDate on) {
        return one("SELECT * FROM income_rule WHERE product_code = ? AND event = ? AND level = ? AND valid_from <= ?::date AND COALESCE(valid_to, DATE '9999-12-31') >= ?::date",
            product, event, level, on.toString(), on.toString());
    }

    /** Books a sale or renewal: one entry per node of the chain that has a rule and is active. */
    @Transactional
    public Map<String, Object> recordSale(User u, Map<String, Object> b) {
        require(u, EDIT);
        String product = product(b.get("product_code"));
        String event = String.valueOf(b.getOrDefault("event", "SALE"));
        if (!EVENTS.contains(event)) throw new SupportException(400, "DST-030", "Event is Sale or Renewal.");
        BigDecimal amount = money(b.get("amount"), "The sale amount");
        LocalDate on = day(b.get("date"), "Sale date", DateUtil.todayDate());
        if (on.isAfter(DateUtil.todayDate())) throw new SupportException(400, "DST-050", "The sale date cannot be in the future.");
        String ref = text(b.get("sale_ref"), 80, "Sale reference", true);
        Map<String, Object> seller;
        String code = b.get("referral_code") == null ? "" : String.valueOf(b.get("referral_code")).trim().toUpperCase(Locale.ROOT);
        if (!code.isEmpty()) seller = one("SELECT id FROM distributor_node WHERE referral_code = ?", code);
        else seller = b.get("seller_node_id") instanceof Number n ? one("SELECT id FROM distributor_node WHERE id = ?", n.longValue()) : null;
        if (seller == null) throw new SupportException(400, "DST-051", "Choose the selling distributor or give the referral code.");
        if (booked(ref)) throw new SupportException(409, "DST-052", "Sale " + ref + " is already booked.");
        Map<String, Object> plan = book(u.getId(), ((Number) seller.get("id")).longValue(), product, event, amount, on, ref, true);
        int booked = ((Number) plan.get("booked")).intValue();
        if (booked == 0) throw new SupportException(409, "DST-053", "No income rule covers this product, event and date for anyone in the chain; nothing was booked.");
        audit.record(u, "SALE_BOOKED", "income_entry", null, ref, null, Map.of("product", product, "amount", amount, "entries", booked));
        plan.put("note", booked + " entr" + (booked == 1 ? "y" : "ies") + " booked.");
        return plan;
    }

    private boolean booked(String ref) {
        Integer dup = jdbc.queryForObject("SELECT COUNT(*) FROM income_entry WHERE sale_ref = ? AND kind IN ('SALE', 'RENEWAL')", Integer.class, ref);
        return dup != null && dup > 0;
    }

    /** One entry per node of the seller's chain that a rule covers; the plan with "booked" set. */
    private Map<String, Object> book(Long createdBy, long sellerNodeId, String product, String event, BigDecimal amount, LocalDate on, String ref, boolean names) {
        Map<String, Object> plan = split(product, event, amount, on, chain(sellerNodeId), names);
        int booked = 0;
        @SuppressWarnings("unchecked") List<Map<String, Object>> rows = (List<Map<String, Object>>) plan.get("rows");
        for (Map<String, Object> r : rows) {
            if (r.get("amount") == null || ((BigDecimal) r.get("amount")).signum() == 0) continue;
            jdbc.update("INSERT INTO income_entry (node_id, kind, rule_id, seller_node_id, product_code, sale_ref, sale_amount, amount, earned_on, hold_until, created_by) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                r.get("node_id"), event, r.get("rule_id"), sellerNodeId, product, ref, amount, r.get("amount"), java.sql.Date.valueOf(on),
                java.sql.Date.valueOf(LocalDate.parse((String) r.get("hold_until"))), createdBy);
            booked++;
        }
        plan.put("booked", booked);
        return plan;
    }

    // ── Automatic booking from payments, and the referral code at sign-up ────────

    /** The product code a plan's income rules use: the plan name in capitals, other characters as _ ("Pro Plus" is PRO_PLUS). */
    public static String planProduct(String planName) {
        String p = planName == null ? "" : planName.trim().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9_-]+", "_").replaceAll("^_+|_+$", "");
        return p.length() > 40 ? p.substring(0, 40) : p;
    }

    /** The active distributor node a sign-up code names, or null. Codes are compared in capitals. */
    public Long activeNodeByCode(String code) {
        if (code == null || code.isBlank()) return null;
        Map<String, Object> n = one("SELECT id FROM distributor_node WHERE referral_code = ? AND status = 'ACTIVE'", code.trim().toUpperCase(Locale.ROOT));
        return n == null ? null : ((Number) n.get("id")).longValue();
    }

    /**
     * Books the income for one successful payment, after the payment itself has committed (design v5 section 13:
     * the base is the amount received after discount, excluding GST). The customer's first paid payment is a SALE,
     * any later one a RENEWAL. Nothing is booked when the customer has no referral code, the code's distributor is not
     * active, the payment is already booked, or no rule covers the plan; each of those is logged, never thrown, so a
     * payment never fails because of commission.
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public Map<String, Object> bookPayment(long customerId, String planName, BigDecimal base, String paymentRef, LocalDate on, int earlierPaidPayments) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ref", paymentRef);
        try {
            String code = jdbc.queryForList("SELECT referred_by_code FROM users WHERE id = ?", String.class, customerId).stream().findFirst().orElse(null);
            Long seller = activeNodeByCode(code);
            String product = planProduct(planName);
            String event = earlierPaidPayments > 0 ? "RENEWAL" : "SALE";
            if (seller == null) { out.put("booked", 0); out.put("why", code == null || code.isBlank() ? "no referral code" : "the code's distributor is not active"); return out; }
            if (base == null || base.signum() <= 0 || product.length() < 2) { out.put("booked", 0); out.put("why", "no amount or plan"); return out; }
            if (booked(paymentRef)) { out.put("booked", 0); out.put("why", "already booked"); return out; }
            Map<String, Object> plan = book(customerId, seller, product, event, base.setScale(2, java.math.RoundingMode.HALF_UP), on, paymentRef, false);
            int n = ((Number) plan.get("booked")).intValue();
            out.put("booked", n);
            out.put("event", event);
            out.put("product", product);
            if (n == 0) out.put("why", "no income rule for " + product + " (" + event + ") on " + on);
            audit.record(null, n > 0 ? "SALE_BOOKED_AUTO" : "SALE_NOT_BOOKED", "income_entry", null, paymentRef, null,
                Map.of("product", product, "event", event, "amount", base, "entries", n, "customer", customerId));
            if (n > 0) {
                @SuppressWarnings("unchecked") List<Map<String, Object>> rows = (List<Map<String, Object>>) plan.get("rows");
                for (Map<String, Object> r : rows) {
                    if (r.get("amount") == null || ((BigDecimal) r.get("amount")).signum() == 0) continue;
                    Map<String, Object> node = one("SELECT user_id FROM distributor_node WHERE id = ?", ((Number) r.get("node_id")).longValue());
                    if (node != null) notices.notify(((Number) node.get("user_id")).longValue(), "COMMISSION_BOOKED",
                        "Income booked: ₹" + r.get("amount"), ("SALE".equals(event) ? "A new sale" : "A renewal") + " of " + product + ". It shows in your next statement.", "/distributor");
                }
            }
        } catch (Exception e) {
            log.warn("[Distribution] Income for payment {} was not booked: {}", paymentRef, e.getMessage());
            out.put("booked", 0);
            out.put("why", e.getMessage());
        }
        return out;
    }

    /** Corrects an entry by adding its opposite; a stated entry is corrected in the next statement. */
    @Transactional
    public Map<String, Object> reverse(User u, long entryId, String reason) {
        require(u, EDIT);
        String why = text(reason, 300, "Reason", true);
        if (why.length() < 5) throw new SupportException(400, "DST-060", "Give the reason (at least 5 characters).");
        Map<String, Object> e = one("SELECT * FROM income_entry WHERE id = ?", entryId);
        if (e == null) throw new SupportException(404, "DST-404", "That entry was not found.");
        if ("REVERSAL".equals(e.get("kind"))) throw new SupportException(409, "DST-061", "A reversal is not reversed; book the entry again instead.");
        if (one("SELECT id FROM income_entry WHERE reverses_id = ?", entryId) != null) throw new SupportException(409, "DST-062", "This entry is already reversed.");
        LocalDate today = DateUtil.todayDate();
        jdbc.update("INSERT INTO income_entry (node_id, kind, rule_id, seller_node_id, product_code, sale_ref, sale_amount, amount, earned_on, hold_until, reverses_id, note, created_by) "
            + "VALUES (?, 'REVERSAL', ?, ?, ?, NULL, ?, ?, ?, ?, ?, ?, ?)", e.get("node_id"), e.get("rule_id"), e.get("seller_node_id"), e.get("product_code"), e.get("sale_amount"),
            ((BigDecimal) e.get("amount")).negate(), java.sql.Date.valueOf(today), java.sql.Date.valueOf(today), entryId, why, u.getId());
        audit.record(u, "INCOME_REVERSED", "income_entry", entryId, null, null, Map.of("reason", why));
        return overview(u);
    }

    // ── Other income (maker and checker) ────────────────────────────────────

    @Transactional
    public Map<String, Object> requestOther(User u, Map<String, Object> b) {
        require(u, EDIT);
        long node = b.get("node_id") instanceof Number n ? n.longValue() : 0;
        if (one("SELECT id FROM distributor_node WHERE id = ?", node) == null) throw new SupportException(400, "DST-070", "Choose the distributor.");
        Long id = jdbc.queryForObject("INSERT INTO other_income (node_id, amount, reason, requested_by) VALUES (?,?,?,?) RETURNING id", Long.class,
            node, money(b.get("amount"), "The amount"), text(b.get("reason"), 500, "Reason", true), u.getId());
        audit.record(u, "OTHER_INCOME_REQUESTED", "other_income", id, null, null, b);
        return overview(u);
    }

    @Transactional
    public Map<String, Object> decideOther(User u, long id, boolean approve, String note) {
        require(u, APPROVE);
        Map<String, Object> o = one("SELECT * FROM other_income WHERE id = ?", id);
        if (o == null) throw new SupportException(404, "DST-404", "That request was not found.");
        if (!"PENDING".equals(o.get("status"))) throw new SupportException(409, "DST-071", "This request is already decided.");
        if (((Number) o.get("requested_by")).longValue() == u.getId()) throw new SupportException(403, "DST-072", "Another person must approve what you requested.");
        String why = text(note, 300, "Note", !approve);
        Long entry = null;
        if (approve) {
            LocalDate today = DateUtil.todayDate();
            entry = jdbc.queryForObject("INSERT INTO income_entry (node_id, kind, amount, earned_on, hold_until, other_income_id, note, created_by) VALUES (?, 'OTHER', ?, ?, ?, ?, ?, ?) RETURNING id",
                Long.class, o.get("node_id"), o.get("amount"), java.sql.Date.valueOf(today), java.sql.Date.valueOf(today), id, o.get("reason"), u.getId());
        }
        jdbc.update("UPDATE other_income SET status = ?, decided_by = ?, decided_at = now(), decision_note = ?, entry_id = ? WHERE id = ?",
            approve ? "APPROVED" : "REJECTED", u.getId(), why, entry, id);
        audit.record(u, approve ? "OTHER_INCOME_APPROVED" : "OTHER_INCOME_REJECTED", "other_income", id, null, null, Map.of("note", why));
        return overview(u);
    }

    // ── Statements ──────────────────────────────────────────────────────────

    @Transactional
    public Map<String, Object> issueStatement(User u, Map<String, Object> b) {
        require(u, EDIT);
        long node = b.get("node_id") instanceof Number n ? n.longValue() : 0;
        Map<String, Object> n = one("SELECT n.*, u.name FROM distributor_node n JOIN users u ON u.id = n.user_id WHERE n.id = ?", node);
        if (n == null) throw new SupportException(400, "DST-080", "Choose the distributor.");
        LocalDate from = day(b.get("period_from"), "Period start", null), to = day(b.get("period_to"), "Period end", null);
        if (to.isBefore(from)) throw new SupportException(400, "DST-081", "The period ends before it starts.");
        if (!to.isBefore(DateUtil.todayDate())) throw new SupportException(400, "DST-082", "A statement covers days that are over: end it yesterday or earlier.");
        if (!fy(from).equals(fy(to))) throw new SupportException(400, "DST-083", "A statement stays inside one financial year (April to March).");
        Integer overlap = jdbc.queryForObject("SELECT COUNT(*) FROM income_statement WHERE node_id = ? AND period_from <= ?::date AND period_to >= ?::date", Integer.class, node, to.toString(), from.toString());
        if (overlap != null && overlap > 0) throw new SupportException(409, "DST-084", "A statement already covers part of this period.");
        Map<String, Object> rule = one("SELECT * FROM tds_rule WHERE valid_from <= ?::date AND COALESCE(valid_to, DATE '9999-12-31') >= ?::date", to.toString(), to.toString());
        if (rule == null) throw new SupportException(409, "DST-085", "No TDS rule is in force on " + to + ". Add it under TDS first.");
        // Everything released by the period end and not yet on a statement, including earlier periods' leftovers.
        List<Long> ids = jdbc.queryForList("SELECT id FROM income_entry WHERE node_id = ? AND statement_id IS NULL AND hold_until <= ?::date AND earned_on <= ?::date ORDER BY id",
            Long.class, node, to.toString(), to.toString());
        if (ids.isEmpty()) throw new SupportException(409, "DST-086", "Nothing is released and unstated for this distributor up to " + to + ".");
        BigDecimal gross = jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM income_entry WHERE node_id = ? AND statement_id IS NULL AND hold_until <= ?::date AND earned_on <= ?::date",
            BigDecimal.class, node, to.toString(), to.toString()).setScale(2, RoundingMode.HALF_UP);
        String fy = fy(to);
        BigDecimal fyGross = jdbc.queryForObject("SELECT COALESCE(SUM(gross), 0) FROM income_statement WHERE node_id = ? AND fy = ?", BigDecimal.class, node, fy);
        BigDecimal fyBase = jdbc.queryForObject("SELECT COALESCE(SUM(tds_base), 0) FROM income_statement WHERE node_id = ? AND fy = ?", BigDecimal.class, node, fy);
        BigDecimal rate = Boolean.TRUE.equals(n.get("pan_verified")) ? (BigDecimal) rule.get("rate_pct") : (BigDecimal) rule.get("rate_no_pan_pct");
        BigDecimal[] t = tds(fyGross, fyBase, gross, (BigDecimal) rule.get("threshold_fy"), rate);
        BigDecimal net = gross.subtract(t[1]);
        Integer no = jdbc.queryForObject("INSERT INTO income_statement_counter (fy, last_no) VALUES (?, 1) ON CONFLICT (fy) DO UPDATE SET last_no = income_statement_counter.last_no + 1 RETURNING last_no",
            Integer.class, fy);
        String number = "IS-" + fy + "-" + String.format("%05d", no == null ? 1 : no);
        Long sid = jdbc.queryForObject("INSERT INTO income_statement (statement_no, node_id, period_from, period_to, fy, gross, tds_rule_id, tds_rate_pct, tds_base, tds, net, entry_count, created_by) "
            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?) RETURNING id", Long.class, number, node, java.sql.Date.valueOf(from), java.sql.Date.valueOf(to), fy, gross, rule.get("id"), rate,
            t[0], t[1], net, ids.size(), u.getId());
        for (Long id : ids) jdbc.update("UPDATE income_entry SET statement_id = ? WHERE id = ? AND statement_id IS NULL", sid, id);
        audit.record(u, "STATEMENT_ISSUED", "income_statement", sid, number, null, Map.of("gross", gross, "tds", t[1], "net", net));
        notices.notify(((Number) n.get("user_id")).longValue(), "DISTRIBUTOR_STATEMENT", "Statement " + number + " issued", "Net ₹" + net + " for " + from + " to " + to + ".", "/distributor");
        return statement(sid);
    }

    Map<String, Object> statement(long id) {
        Map<String, Object> s = one("SELECT s.*, u.name, u.tr_user_id, n.referral_code, n.level, n.pan_verified, r.section, cu.name AS issued_by "
            + "FROM income_statement s JOIN distributor_node n ON n.id = s.node_id JOIN users u ON u.id = n.user_id JOIN tds_rule r ON r.id = s.tds_rule_id "
            + "LEFT JOIN users cu ON cu.id = s.created_by WHERE s.id = ?", id);
        if (s == null) throw new SupportException(404, "DST-404", "That statement was not found.");
        s.put("entries", rows("SELECT e.id, e.kind, e.product_code, e.sale_ref, e.sale_amount, e.amount, e.earned_on, e.hold_until, e.reverses_id, e.note, su.name AS seller "
            + "FROM income_entry e LEFT JOIN distributor_node sn ON sn.id = e.seller_node_id LEFT JOIN users su ON su.id = sn.user_id WHERE e.statement_id = ? ORDER BY e.id", id));
        return s;
    }

    public Map<String, Object> adminStatement(User u, long id) { require(u, EDIT); return statement(id); }

    // ── The distributor's own view ──────────────────────────────────────────

    public Map<String, Object> me(User u) {
        require(u, VIEW);
        Map<String, Object> n = one("SELECT n.id, n.level, n.referral_code, n.status, n.pan_verified, n.created_at, pu.name AS upline FROM distributor_node n "
            + "LEFT JOIN distributor_node p ON p.id = n.parent_id LEFT JOIN users pu ON pu.id = p.user_id WHERE n.user_id = ?", u.getId());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("node", n);
        if (n == null) return out;
        long id = ((Number) n.get("id")).longValue();
        LocalDate today = DateUtil.todayDate();
        out.put("team", rows("SELECT c.id, cu.name, c.level, c.status, c.created_at, (SELECT COUNT(*) FROM distributor_node g WHERE g.parent_id = c.id) AS team "
            + "FROM distributor_node c JOIN users cu ON cu.id = c.user_id WHERE c.parent_id = ? OR c.parent_id IN (SELECT id FROM distributor_node WHERE parent_id = ?) ORDER BY c.level, cu.name", id, id));
        out.put("entries", rows("SELECT e.id, e.kind, e.product_code, e.sale_ref, e.sale_amount, e.amount, e.earned_on, e.hold_until, e.reverses_id, e.note, s.statement_no, "
            + "CASE WHEN e.statement_id IS NOT NULL THEN 'STATED' WHEN e.hold_until > ?::date THEN 'HELD' ELSE 'RELEASED' END AS state "
            + "FROM income_entry e LEFT JOIN income_statement s ON s.id = e.statement_id WHERE e.node_id = ? ORDER BY e.id DESC LIMIT 500", today.toString(), id));
        out.put("totals", one("SELECT COALESCE(SUM(amount) FILTER (WHERE statement_id IS NULL AND hold_until > ?::date), 0) AS held, "
            + "COALESCE(SUM(amount) FILTER (WHERE statement_id IS NULL AND hold_until <= ?::date), 0) AS released, "
            + "COALESCE(SUM(amount) FILTER (WHERE statement_id IS NOT NULL), 0) AS stated FROM income_entry WHERE node_id = ?", today.toString(), today.toString(), id));
        out.put("statements", rows("SELECT id, statement_no, period_from, period_to, gross, tds, net, created_at FROM income_statement WHERE node_id = ? ORDER BY id DESC", id));
        out.put("products", jdbc.queryForList("SELECT DISTINCT product_code FROM income_rule WHERE COALESCE(valid_to, DATE '9999-12-31') >= ?::date ORDER BY 1", String.class, today.toString()));
        return out;
    }

    public Map<String, Object> myStatement(User u, long id) {
        require(u, VIEW);
        Map<String, Object> own = one("SELECT s.id FROM income_statement s JOIN distributor_node n ON n.id = s.node_id WHERE s.id = ? AND n.user_id = ?", id, u.getId());
        if (own == null) throw new SupportException(404, "DST-404", "That statement was not found.");
        return statement(id);
    }
}
