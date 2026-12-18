package com.traderakshak.service.insights;

import com.traderakshak.entity.User;
import com.traderakshak.security.AccessGuard;
import com.traderakshak.security.PermissionService;
import com.traderakshak.service.AuditLog;
import com.traderakshak.service.DataLagService;
import com.traderakshak.service.insights.InsightCatalog.Base;
import com.traderakshak.service.insights.InsightCatalog.Col;
import com.traderakshak.service.insights.InsightCatalog.Filters;
import com.traderakshak.service.insights.InsightCatalog.Metric;
import com.traderakshak.service.insights.InsightCatalog.Rule;
import com.traderakshak.service.support.SupportDeskService;
import com.traderakshak.service.support.SupportDeskService.Kind;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Application Insights: users by category, risks by segment, reported issues and feedback, usage, enquiries,
 * demos and distributors. Every number comes from {@link InsightCatalog}; the list behind a number runs the same
 * FROM and WHERE, so the two always agree. Scope (whose rows) is decided here from the signed-in account.
 */
@Service
@RequiredArgsConstructor
public class InsightsService {

    public static final int PAGE = 10;
    static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    static final String VIEW = "insights.view", EXPORT = "insights.export", USER = "insights_user.view", REPLY = "insights_reply.edit";
    static final List<String> SECTIONS = List.of("users", "risks", "support", "usage", "sales");
    static final List<String> HEAD_CATS = List.of("RETAIL", "DISTRIBUTOR", "INSTITUTE", "EMPLOYEE", "SUPER_ADMIN");
    static final List<String> INSTITUTE_PARTS = List.of("INSTITUTE_ADMIN", "FACILITATOR", "STUDENT");

    private final JdbcTemplate jdbc;
    private final PermissionService permissions;
    private final AuditLog audit;
    private final DataLagService lag;
    private final SupportDeskService desk;

    // ── Who may see what ───────────────────────────────────────────────────────

    private void requireViewer(User u) {
        if (u == null || InsightScope.NO_INSIGHTS.contains(PermissionService.roleOf(u)) || !permissions.can(u, VIEW)) throw AccessGuard.denied();
    }

    private void requireSection(User u, String section) {
        requireViewer(u);
        if (!permissions.can(u, "insights_" + section + ".view")) throw AccessGuard.denied();
    }

    /** Which section a number belongs to; its section permission is checked for every count, list and export. */
    static String sectionOf(String key) {
        if (key.startsWith("u.")) return "users";
        if (key.startsWith("s.") || key.startsWith("f.")) return "support";
        if (key.startsWith("g.") || key.startsWith("t.")) return "usage";
        if (key.startsWith("e.") || key.startsWith("d.") || key.startsWith("dm.")) return "sales";
        return "risks";
    }

    public Map<String, Object> me(User u) {
        requireViewer(u);
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Boolean> sections = new LinkedHashMap<>();
        for (String s : SECTIONS) sections.put(s, permissions.can(u, "insights_" + s + ".view"));
        out.put("sections", sections);
        out.put("export", permissions.can(u, EXPORT));
        out.put("openUser", permissions.can(u, USER));
        out.put("reply", permissions.can(u, REPLY));
        out.put("editRules", isSuper(u));
        out.put("role", PermissionService.roleOf(u));
        InsightScope sc = InsightScope.of(u, jdbc);
        List<Object> args = new ArrayList<>();
        String cond = sc.instituteRows("i.id", args);
        out.put("institutes", jdbc.queryForList("SELECT i.id, i.name FROM institutions i WHERE " + cond + " ORDER BY i.name", args.toArray()));
        Map<String, String> cats = new LinkedHashMap<>();
        for (String c : InsightCatalog.CATEGORIES.keySet()) cats.put(c, InsightCatalog.catLabel(c));
        out.put("categories", cats);
        out.put("statuses", InsightCatalog.STATUSES);
        out.put("today", today().toString());
        return out;
    }

    static boolean isSuper(User u) { return "SUPER_ADMIN".equals(PermissionService.roleOf(u)); }

    // ── Building blocks ────────────────────────────────────────────────────────

    LocalDateTime now() { return LocalDateTime.now(IST); }
    LocalDate today() { return LocalDate.now(IST); }

    public static Filters filters(String from, String to, String asOf, Long institute, String category, String status) {
        LocalDate f = date(from), t = date(to), a = date(asOf);
        if (f != null && t != null && f.isAfter(t)) throw new IllegalArgumentException("The start date is after the end date.");
        if (f != null && t != null && ChronoUnit.DAYS.between(f, t) > 731) throw new IllegalArgumentException("Choose up to two years at a time.");
        if (a != null && a.isAfter(LocalDate.now(IST))) throw new IllegalArgumentException("The past date cannot be in the future.");
        String c = blank(category) ? null : category.trim().toUpperCase();
        if (c != null && !InsightCatalog.CATEGORIES.containsKey(c)) throw new IllegalArgumentException("Unknown category.");
        String s = blank(status) ? null : status.trim().toLowerCase();
        if (s != null && !InsightCatalog.STATUSES.contains(s)) throw new IllegalArgumentException("Unknown status.");
        return new Filters(f, t, a, institute, c, s);
    }

    private static LocalDate date(String s) {
        if (blank(s)) return null;
        try { return LocalDate.parse(s.trim()); } catch (Exception e) { throw new IllegalArgumentException("Dates are written YYYY-MM-DD."); }
    }

    private static boolean blank(String s) { return s == null || s.isBlank(); }

    InsightCatalog catalog(User u, Filters f) {
        return new InsightCatalog(InsightScope.of(u, jdbc), f, now(), rules(), lag.instituteLagDays());
    }

    Map<String, Rule> rules() {
        Map<String, Rule> out = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT * FROM insight_risk_rule ORDER BY sort_order")) {
            out.put((String) r.get("rule_key"), new Rule((String) r.get("rule_key"), (String) r.get("segment"), (String) r.get("label"),
                (String) r.get("owner"), (String) r.get("next_step"), r.get("param_days") == null ? null : ((Number) r.get("param_days")).intValue(),
                ((Number) r.get("medium_from")).intValue(), ((Number) r.get("high_from")).intValue(), Boolean.TRUE.equals(r.get("enabled")),
                ((Number) r.get("sort_order")).intValue()));
        }
        return out;
    }

    /** COUNT(*) of a number, the same FROM and WHERE its list uses. */
    public long count(InsightCatalog c, Metric m) {
        List<Object> args = new ArrayList<>();
        String sql = "SELECT COUNT(*) FROM " + c.from(m) + " WHERE " + c.where(m, args);
        Long n = jdbc.queryForObject(sql, Long.class, args.toArray());
        return n == null ? 0 : n;
    }

    private Map<String, Object> countSince(InsightCatalog c, Metric m) {
        List<Object> args = new ArrayList<>();
        String sql = "SELECT COUNT(*) AS n, " + (m.since() == null ? "NULL" : "MIN(" + m.since() + ")") + " AS since FROM " + c.from(m) + " WHERE " + c.where(m, args);
        return jdbc.queryForMap(sql, args.toArray());
    }

    private Map<String, Object> num(InsightCatalog c, String key, String param) {
        Metric m = c.metric(key, param);
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("key", key);
        o.put("param", m.param());
        o.put("label", m.label());
        o.put("count", count(c, m));
        return o;
    }

    /** Rows grouped by an expression, over the same FROM/WHERE as {@code m}: one count per group. */
    private List<Map<String, Object>> grouped(InsightCatalog c, Metric m, String expr, String extra) {
        List<Object> args = new ArrayList<>();
        String sql = "SELECT " + expr + " AS g" + (extra == null ? "" : ", " + extra) + ", COUNT(*) AS n FROM " + c.from(m) + " WHERE " + c.where(m, args)
            + " GROUP BY " + expr + (extra == null ? "" : ", " + extra.replaceAll(" AS \\w+", "")) + " ORDER BY n DESC";
        return jdbc.queryForList(sql, args.toArray());
    }

    private static Metric any(String base) { return new Metric("any", "", base, "", "TRUE", List.of(), null); }

    // ── Users ──────────────────────────────────────────────────────────────────

    public Map<String, Object> summary(User u, Filters f) {
        requireSection(u, "users");
        InsightCatalog c = catalog(u, f);
        Metric total = c.metric("u.total", "");
        Map<String, Map<String, Long>> byRole = new HashMap<>();
        for (Map<String, Object> r : grouped(c, total, "u.role_code", InsightCatalog.ST + " AS st")) {
            byRole.computeIfAbsent(String.valueOf(r.get("g")), k -> new HashMap<>()).merge(String.valueOf(r.get("st")), ((Number) r.get("n")).longValue(), Long::sum);
        }
        List<Map<String, Object>> cards = new ArrayList<>();
        for (String cat : HEAD_CATS) {
            Map<String, Object> card = card(cat, byRole);
            if ("INSTITUTE".equals(cat)) {
                List<Map<String, Object>> parts = new ArrayList<>();
                for (String p : INSTITUTE_PARTS) parts.add(card(p, byRole));
                card.put("parts", parts);
            }
            cards.add(card);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> head = new ArrayList<>();
        head.add(num(c, "u.total", ""));
        head.add(withLabel(num(c, "u.status", "active"), "Active users"));
        head.add(withLabel(num(c, "u.status", "inactive"), "Inactive users"));
        out.put("headline", head);
        out.put("cards", cards);
        List<Map<String, Object>> activity = new ArrayList<>();
        for (String k : List.of("u.new_week", "u.new_month", "u.new_range", "u.active7", "u.active30", "u.never")) activity.add(num(c, k, ""));
        out.put("activity", activity);
        out.put("trend", trend(c));
        return out;
    }

    private static Map<String, Object> withLabel(Map<String, Object> n, String label) { n.put("label", label); return n; }

    private Map<String, Object> card(String cat, Map<String, Map<String, Long>> byRole) {
        Map<String, Long> st = new LinkedHashMap<>();
        for (String s : InsightCatalog.STATUSES) st.put(s, 0L);
        long total = 0;
        for (String role : InsightCatalog.CATEGORIES.get(cat)) {
            Map<String, Long> r = byRole.getOrDefault(role, Map.of());
            for (Map.Entry<String, Long> e : r.entrySet()) { st.merge(e.getKey(), e.getValue(), Long::sum); total += e.getValue(); }
        }
        Map<String, Object> card = new LinkedHashMap<>();
        card.put("category", cat);
        card.put("label", InsightCatalog.catLabel(cat));
        card.put("count", total);
        card.put("statuses", st);
        return card;
    }

    /** User count at the end of each day (≤62 days) or week, from the same condition as the "Users on" list. */
    private List<Map<String, Object>> trend(InsightCatalog c) {
        LocalDate from = c.filters().from() != null ? c.filters().from() : today().minusDays(29);
        LocalDate to = c.filters().to() != null ? c.filters().to() : today();
        long days = ChronoUnit.DAYS.between(from, to);
        int step = days <= 62 ? 1 : days <= 62 * 7 ? 7 : 30;
        List<Map<String, Object>> out = new ArrayList<>();
        for (LocalDate d = to; !d.isBefore(from) && out.size() < 64; d = d.minusDays(step)) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("date", d.toString());
            p.put("count", count(c, c.metric("u.until", d.toString())));
            out.add(0, p);
        }
        return out;
    }

    // ── Risks ──────────────────────────────────────────────────────────────────

    public Map<String, Object> risks(User u, Filters f) {
        requireSection(u, "risks");
        InsightCatalog c = catalog(u, f);
        InsightScope sc = InsightScope.of(u, jdbc);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Rule r : c.rules().values()) {
            if (!r.enabled()) continue;
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("key", r.key());
            o.put("segment", r.segment());
            o.put("label", r.label());
            o.put("owner", r.owner());
            o.put("next_step", r.nextStep());
            o.put("medium_from", r.mediumFrom());
            o.put("high_from", r.highFrom());
            if ("co_minors".equals(r.key())) {
                // No date of birth or parental consent is recorded anywhere, so the count is unknown, not zero.
                o.put("status", "NOT_RECORDED");
                o.put("count", null);
                o.put("level", null);
                o.put("note", "Date of birth and parental consent are not recorded, so this cannot be counted.");
                rows.add(o);
                continue;
            }
            Metric m = c.metric(r.key(), "");
            Base b = InsightCatalog.base(m.base());
            if (b.platformOnly() && !sc.platform()) continue;                       // not this viewer's business
            if (b.instituteRows() && !sc.allInstitutes() && sc.instituteIds().isEmpty()) continue;
            Map<String, Object> cs = countSince(c, m);
            long n = ((Number) cs.get("n")).longValue();
            o.put("status", "COUNTED");
            o.put("count", n);
            o.put("since", n == 0 ? null : cs.get("since"));
            o.put("level", level(n, r));
            rows.add(o);
        }
        return Map.of("risks", rows);
    }

    static String level(long n, Rule r) {
        if (n >= r.highFrom()) return "HIGH";
        if (n >= r.mediumFrom()) return "MEDIUM";
        return "LOW";
    }

    public List<Map<String, Object>> ruleList(User u) {
        requireSection(u, "risks");
        return jdbc.queryForList("SELECT rule_key, segment, label, owner, next_step, param_days, medium_from, high_from, enabled, sort_order, updated_at "
            + "FROM insight_risk_rule ORDER BY sort_order");
    }

    public Map<String, Object> saveRule(User u, String key, Map<String, Object> b) {
        requireViewer(u);
        if (!isSuper(u)) throw AccessGuard.denied();
        Map<String, Object> before = jdbc.queryForList("SELECT * FROM insight_risk_rule WHERE rule_key = ?", key).stream().findFirst()
            .orElseThrow(() -> new IllegalArgumentException("Unknown rule."));
        String label = text(b.get("label"), 160, "label"), owner = text(b.get("owner"), 60, "owner"), next = text(b.get("next_step"), 300, "next step");
        Integer days = b.get("param_days") == null || String.valueOf(b.get("param_days")).isBlank() ? null : intOf(b.get("param_days"));
        if (days != null && (days < 1 || days > 3650)) throw new IllegalArgumentException("Days must be between 1 and 3650.");
        if (before.get("param_days") == null) days = null;                          // rules without a period keep none
        else if (days == null) throw new IllegalArgumentException("This rule needs a number of days.");
        int medium = intOf(b.get("medium_from")), high = intOf(b.get("high_from"));
        if (medium < 1 || high < medium) throw new IllegalArgumentException("Medium starts at 1 or more, and High at Medium or more.");
        boolean enabled = !Boolean.FALSE.equals(b.get("enabled"));
        jdbc.update("UPDATE insight_risk_rule SET label = ?, owner = ?, next_step = ?, param_days = ?, medium_from = ?, high_from = ?, enabled = ?, "
            + "updated_by = ?, updated_at = now() WHERE rule_key = ?", label, owner, next, days, medium, high, enabled, u.getId(), key);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("before", Map.of("label", before.get("label"), "param_days", String.valueOf(before.get("param_days")),
            "medium_from", before.get("medium_from"), "high_from", before.get("high_from"), "enabled", before.get("enabled")));
        detail.put("after", Map.of("label", label, "param_days", String.valueOf(days), "medium_from", medium, "high_from", high, "enabled", enabled));
        audit.record(u, "INSIGHT_RULE_SAVED", "insight_risk_rule", null, key, null, detail);
        return jdbc.queryForMap("SELECT * FROM insight_risk_rule WHERE rule_key = ?", key);
    }

    private static String text(Object v, int max, String what) {
        String s = v == null ? "" : String.valueOf(v).trim();
        if (s.isEmpty() || s.length() > max) throw new IllegalArgumentException("Write the " + what + " (up to " + max + " characters).");
        return s;
    }

    private static int intOf(Object v) {
        try { return v instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(v).trim()); }
        catch (Exception e) { throw new IllegalArgumentException("Numbers only."); }
    }

    // ── Reported issues and feedback ───────────────────────────────────────────

    public Map<String, Object> support(User u, Filters f) {
        requireSection(u, "support");
        InsightCatalog c = catalog(u, f);
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> head = new ArrayList<>();
        for (String k : List.of("s.open", "s.new_today", "s.overdue", "s.all", "f.all", "f.open")) head.add(num(c, k, ""));
        out.put("numbers", head);
        out.put("avg_first_reply_hours", avg(c, c.metric("s.replied", ""), "EXTRACT(EPOCH FROM (insight_ts(t.first_response_at) - " + InsightCatalog.T_CREATED + ")) / 3600.0"));
        out.put("replied", num(c, "s.replied", ""));
        out.put("avg_resolution_hours", avg(c, c.metric("s.resolved", ""), "EXTRACT(EPOCH FROM (insight_ts(t.resolved_at) - " + InsightCatalog.T_CREATED + ")) / 3600.0"));
        out.put("resolved", num(c, "s.resolved", ""));
        out.put("rating_avg", avg(c, c.metric("f.rated", ""), "t.rating"));
        out.put("rated", num(c, "f.rated", ""));
        out.put("issues_by_category", groups(c, c.metric("s.all", ""), "COALESCE(t.category,'')", "s.cat", null));
        out.put("issues_by_institute", groups(c, c.metric("s.all", ""), "t.institution_id", "s.inst", "institute"));
        out.put("issues_by_status", groups(c, any("tickets"), "upper(COALESCE(t.status,'NEW'))", "s.status", null));
        out.put("feedback_by_category", groups(c, c.metric("f.all", ""), "COALESCE(t.category,'')", "f.cat", null));
        out.put("feedback_by_institute", groups(c, c.metric("f.all", ""), "t.institution_id", "f.inst", "institute"));
        return out;
    }

    private Double avg(InsightCatalog c, Metric m, String expr) {
        List<Object> args = new ArrayList<>();
        Number n = jdbc.queryForObject("SELECT AVG(" + expr + ") FROM " + c.from(m) + " WHERE " + c.where(m, args), Number.class, args.toArray());
        return n == null ? null : Math.round(n.doubleValue() * 10) / 10.0;
    }

    /** Groups that click through: param is the group value (an institute id, "none" for platform rows). */
    private List<Map<String, Object>> groups(InsightCatalog c, Metric m, String expr, String key, String kind) {
        List<Map<String, Object>> out = new ArrayList<>();
        Map<Long, String> names = "institute".equals(kind) ? instituteNames() : Map.of();
        for (Map<String, Object> r : grouped(c, m, expr, null)) {
            Object g = r.get("g");
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("key", key);
            if ("institute".equals(kind)) {
                o.put("param", g == null ? "none" : String.valueOf(((Number) g).longValue()));
                o.put("label", g == null ? "Platform (no institute)" : names.getOrDefault(((Number) g).longValue(), "Institute " + g));
            } else {
                o.put("param", g == null ? "" : String.valueOf(g));
                o.put("label", g == null || String.valueOf(g).isEmpty() ? "Not given" : InsightCatalog.label(String.valueOf(g)));
            }
            o.put("count", ((Number) r.get("n")).longValue());
            out.add(o);
        }
        return out;
    }

    private Map<Long, String> instituteNames() {
        Map<Long, String> m = new HashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT id, name FROM institutions")) m.put(((Number) r.get("id")).longValue(), String.valueOf(r.get("name")));
        return m;
    }

    // ── Usage ──────────────────────────────────────────────────────────────────

    public Map<String, Object> usage(User u, Filters f) {
        requireSection(u, "usage");
        InsightCatalog c = catalog(u, f);
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> features = new ArrayList<>();
        for (String k : InsightCatalog.FEATURES.keySet()) {
            Map<String, Object> n = num(c, "g.feature", k);
            n.put("label", InsightCatalog.FEATURES.get(k));
            List<Map<String, Object>> days = new ArrayList<>();
            for (Map<String, Object> r : grouped(c, c.metric("g.feature", k), "CAST(" + InsightCatalog.AUDIT_AT + " AS DATE)", null)) {
                days.add(Map.of("date", String.valueOf(r.get("g")), "count", ((Number) r.get("n")).longValue(), "param", k + ":" + r.get("g")));
            }
            days.sort(Comparator.comparing(d -> String.valueOf(d.get("date"))));
            n.put("days", days);
            features.add(n);
        }
        out.put("features", features);
        out.put("signins", num(c, "g.signins", ""));
        out.put("refused", num(c, "g.refused", ""));
        out.put("data_views", num(c, "g.data_views", ""));
        out.put("devices", List.of(num(c, "g.device", "laptop"), num(c, "g.device", "mobile")));
        List<Map<String, Object>> heat = new ArrayList<>();
        for (Map<String, Object> r : grouped(c, c.metric("g.signins", ""), "EXTRACT(ISODOW FROM " + InsightCatalog.LOGIN_AT + ")::int",
                "EXTRACT(HOUR FROM " + InsightCatalog.LOGIN_AT + ")::int AS h")) {
            heat.add(Map.of("dow", ((Number) r.get("g")).intValue(), "hour", ((Number) r.get("h")).intValue(), "count", ((Number) r.get("n")).longValue()));
        }
        out.put("heat", heat);
        out.put("telegram", List.of(num(c, "t.all", ""), num(c, "t.sent", ""), num(c, "t.failed", "")));
        Map<Long, String> names = instituteNames();
        Map<String, Map<String, Object>> byInst = new LinkedHashMap<>();
        for (Map<String, Object> r : grouped(c, c.metric("t.all", ""), "t.institute_id", "t.status AS st")) {
            Object g = r.get("g");
            String p = g == null ? "none" : String.valueOf(((Number) g).longValue());
            Map<String, Object> o = byInst.computeIfAbsent(p, k -> {
                Map<String, Object> x = new LinkedHashMap<>();
                x.put("param", k);
                x.put("label", g == null ? "Platform channel" : names.getOrDefault(((Number) g).longValue(), "Institute " + g));
                x.put("all", 0L); x.put("SENT", 0L); x.put("FAILED", 0L);
                return x;
            });
            long n = ((Number) r.get("n")).longValue();
            o.put("all", (Long) o.get("all") + n);
            String st = String.valueOf(r.get("st"));
            if (o.containsKey(st)) o.put(st, (Long) o.get(st) + n);
        }
        out.put("telegram_by_institute", new ArrayList<>(byInst.values()));
        return out;
    }

    // ── Enquiries, demos and distributors ──────────────────────────────────────

    public Map<String, Object> sales(User u, Filters f) {
        requireSection(u, "sales");
        InsightCatalog c = catalog(u, f);
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> all = num(c, "e.all", ""), conv = num(c, "e.converted", "");
        out.put("enquiries", List.of(all, num(c, "e.new", ""), conv));
        out.put("enquiry_conversion_pct", pct((Long) conv.get("count"), (Long) all.get("count")));
        out.put("demos", demos(u, c));
        boolean open = permissions.can(u, USER);
        Map<Long, Map<String, Object>> dist = new LinkedHashMap<>();
        for (Map<String, Object> r : grouped(c, any("referrals"), "t.referrer_user_id", null)) distRow(dist, r.get("g")).put("referrals", ((Number) r.get("n")).longValue());
        List<Object> args = new ArrayList<>();
        Metric sales = any("commissions");
        for (Map<String, Object> r : jdbc.queryForList("SELECT t.agent_user_id AS g, COUNT(*) AS n, SUM(COALESCE(t.payment_amount, t.plan_amount, 0)) AS amt FROM "
                + c.from(sales) + " WHERE " + c.where(sales, args) + " GROUP BY t.agent_user_id", args.toArray())) {
            Map<String, Object> o = distRow(dist, r.get("g"));
            o.put("sales", ((Number) r.get("n")).longValue());
            o.put("amount", r.get("amt") == null ? 0 : Math.round(((Number) r.get("amt")).doubleValue() * 100) / 100.0);
        }
        if (!dist.isEmpty()) {
            List<Object> ids = new ArrayList<>(dist.keySet().stream().filter(Objects::nonNull).toList());
            if (!ids.isEmpty()) for (Map<String, Object> r : jdbc.queryForList("SELECT id, COALESCE(name, username, email) AS name FROM users WHERE id IN ("
                    + InsightScope.marks(ids.size()) + ")", ids.toArray())) {
                Map<String, Object> o = dist.get(((Number) r.get("id")).longValue());
                if (o != null) o.put("name", Mask.name(String.valueOf(r.get("name")), open));
            }
        }
        out.put("distributors", new ArrayList<>(dist.values()));
        return out;
    }

    private static Map<String, Object> distRow(Map<Long, Map<String, Object>> dist, Object g) {
        Long id = g == null ? null : ((Number) g).longValue();
        return dist.computeIfAbsent(id, k -> {
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("id", k == null ? "none" : String.valueOf(k));
            o.put("name", k == null ? "No distributor" : "User " + k);
            o.put("referrals", 0L); o.put("sales", 0L); o.put("amount", 0);
            return o;
        });
    }

    static Double pct(long part, long whole) { return whole == 0 ? null : Math.round(part * 1000.0 / whole) / 10.0; }

    private Map<String, Object> demos(User u, InsightCatalog c) {
        Map<String, Object> d = new LinkedHashMap<>();
        if (jdbc.queryForObject("SELECT to_regclass('demo_booking') IS NOT NULL", Boolean.class) != Boolean.TRUE) {
            d.put("available", false);
            return d;
        }
        d.put("available", true);
        Map<String, Object> all = num(c, "dm.all", "");
        long total = (Long) all.get("count");
        List<Map<String, Object>> statuses = new ArrayList<>();
        for (String s : InsightCatalog.DEMO_STATUSES) {
            Map<String, Object> n = num(c, "dm.status", s);
            n.put("label", InsightCatalog.label(s));
            n.put("pct", pct((Long) n.get("count"), total));
            statuses.add(n);
        }
        d.put("all", all);
        d.put("statuses", statuses);
        d.put("upcoming", num(c, "dm.upcoming", ""));
        d.put("unconfirmed", num(c, "dm_unconfirmed", ""));
        Map<String, Object> conv = num(c, "dm.converted", "");
        conv.put("pct", pct((Long) conv.get("count"), total));
        d.put("converted", conv);
        d.put("modes", List.of(withLabel(num(c, "dm.mode", "ONLINE"), "Online"), withLabel(num(c, "dm.mode", "IN_PERSON"), "In person")));
        Map<Long, String> names = new HashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT id, COALESCE(name, email) AS name FROM users WHERE role_code IN ('SUPER_ADMIN','ADMIN','STAFF')"))
            names.put(((Number) r.get("id")).longValue(), String.valueOf(r.get("name")));
        List<Map<String, Object>> by = new ArrayList<>();
        for (Map<String, Object> r : grouped(c, c.metric("dm.all", ""), "t.assigned_to", null)) {
            Object g = r.get("g");
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("key", "dm.assigned");
            o.put("param", g == null ? "none" : String.valueOf(((Number) g).longValue()));
            o.put("label", g == null ? "Not assigned" : names.getOrDefault(((Number) g).longValue(), "Employee " + g));
            o.put("count", ((Number) r.get("n")).longValue());
            by.add(o);
        }
        d.put("by_assigned", by);
        List<Map<String, Object>> days = new ArrayList<>();
        for (Map<String, Object> r : grouped(c, c.metric("dm.all", ""), "CAST(" + InsightCatalog.DM_CREATED + " AS DATE)", null))
            days.add(Map.of("date", String.valueOf(r.get("g")), "count", ((Number) r.get("n")).longValue(), "param", String.valueOf(r.get("g"))));
        days.sort(Comparator.comparing(x -> String.valueOf(x.get("date"))));
        d.put("days", days);
        return d;
    }

    /** One demo booking and its track (audit rows in time order). Same scope as the demo list. */
    public Map<String, Object> demo(User u, long id) {
        requireSection(u, "sales");
        InsightCatalog c = catalog(u, new Filters(null, null, null, null, null, null));
        Metric one = new Metric("dm.one", "", "demos", "", "t.id = ?", List.of(id), null);
        List<Object> args = new ArrayList<>();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT t.id, t.ref_no, t.full_name, t.email, t.mobile, t.mode, t.slot_at, t.status, t.verified_by, "
            + "a.name AS assigned, t.outcome_note, t.reminder_day_at, t.reminder_hour_at, t.created_at, t.updated_at FROM " + c.from(one) + " WHERE " + c.where(one, args), args.toArray());
        if (rows.isEmpty()) throw AccessGuard.denied();
        Map<String, Object> b = new LinkedHashMap<>(rows.get(0));
        boolean full = permissions.can(u, USER);
        b.put("full_name", Mask.name((String) b.get("full_name"), full));
        b.put("email", full ? b.get("email") : Mask.email((String) b.get("email")));
        b.put("mobile", full ? b.get("mobile") : Mask.mobile((String) b.get("mobile")));
        if (full) audit.record(u, "INSIGHTS_DEMO_OPEN", "demo_booking", id, (String) b.get("ref_no"), null, Map.of());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("booking", b);
        out.put("track", jdbc.queryForList("SELECT t.at, t.action, COALESCE(t.actor_name, 'The visitor') AS by_name, t.detail::text AS detail FROM audit_log t "
            + "WHERE t.target_type = 'demo_booking' AND t.target_id = ? ORDER BY t.at, t.id", id));
        return out;
    }

    // ── Lists behind every number ──────────────────────────────────────────────

    public record ListQuery(String key, String param, int page, String search, String sort, String dir) {}

    public Map<String, Object> list(User u, Filters f, ListQuery q) {
        requireSection(u, sectionOf(q.key()));
        InsightCatalog c = catalog(u, f);
        Metric m = c.metric(q.key(), q.param());
        Base b = InsightCatalog.base(m.base());
        boolean open = permissions.can(u, USER);
        List<Object> args = new ArrayList<>();
        String where = c.where(m, args) + search(b, q.search(), args);
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM " + c.from(m) + " WHERE " + where, Long.class, args.toArray());
        int page = Math.max(1, q.page());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(PAGE);
        pageArgs.add((page - 1) * PAGE);
        List<Map<String, Object>> raw = jdbc.queryForList(select(b) + " FROM " + c.from(m) + " WHERE " + where + order(b, q.sort(), q.dir()) + " LIMIT ? OFFSET ?", pageArgs.toArray());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("key", q.key());
        out.put("param", m.param());
        out.put("label", m.label());
        out.put("section", sectionOf(q.key()));
        out.put("base", b.name());
        out.put("total", total == null ? 0 : total);
        out.put("page", page);
        out.put("page_size", PAGE);
        out.put("columns", b.cols().stream().map(col -> Map.of("key", col.key(), "label", col.label())).toList());
        out.put("rows", raw.stream().map(r -> row(b, r, open)).toList());
        out.put("open_user", open && b.rowUser() != null);
        return out;
    }

    /** CSV of a list: the same rows, masked as on screen, at most 10,000. */
    public String export(User u, Filters f, ListQuery q, List<String> wanted) {
        requireSection(u, sectionOf(q.key()));
        if (!permissions.can(u, EXPORT)) throw AccessGuard.denied();
        InsightCatalog c = catalog(u, f);
        Metric m = c.metric(q.key(), q.param());
        Base b = InsightCatalog.base(m.base());
        boolean open = permissions.can(u, USER);
        List<Object> args = new ArrayList<>();
        String where = c.where(m, args) + search(b, q.search(), args);
        List<Map<String, Object>> raw = jdbc.queryForList(select(b) + " FROM " + c.from(m) + " WHERE " + where + order(b, q.sort(), q.dir()) + " LIMIT 10000", args.toArray());
        List<Col> cols = b.cols().stream().filter(col -> wanted == null || wanted.isEmpty() || wanted.contains(col.key())).toList();
        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(m.label()).append(" - TradeRakshak Application Insights, for education and administration only\n");
        sb.append(String.join(",", cols.stream().map(col -> csv(col.label())).toList())).append('\n');
        for (Map<String, Object> r : raw) {
            Map<String, Object> row = row(b, r, open);
            sb.append(String.join(",", cols.stream().map(col -> csv(row.get(col.key()))).toList())).append('\n');
        }
        audit.record(u, "INSIGHTS_EXPORT", "insights", null, m.label(), null, Map.of("number", q.key(), "param", m.param(), "rows", raw.size()));
        return sb.toString();
    }

    static String csv(Object v) {
        String s = v == null ? "" : String.valueOf(v);
        if (!s.isEmpty() && "=+-@\t\r".indexOf(s.charAt(0)) >= 0) s = "'" + s;             // never a formula in a spreadsheet
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }

    private static String select(Base b) {
        StringBuilder sb = new StringBuilder("SELECT ");
        for (int i = 0; i < b.cols().size(); i++) {
            Col col = b.cols().get(i);
            sb.append(i == 0 ? "" : ", ").append(col.expr()).append(" AS c_").append(col.key());
        }
        if (b.rowUser() != null) sb.append(", ").append(b.rowUser()).append(" AS c__user");
        return sb.toString();
    }

    private static String search(Base b, String q, List<Object> args) {
        if (blank(q) || b.search().isEmpty()) return "";
        String like = "%" + q.trim().toLowerCase().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        List<String> ors = new ArrayList<>();
        for (String s : b.search()) { ors.add("lower(CAST(" + s + " AS TEXT)) LIKE ?"); args.add(like); }
        return " AND (" + String.join(" OR ", ors) + ")";
    }

    /** ORDER BY from the base's own column list only; anything else falls back to the default. */
    static String order(Base b, String sort, String dir) {
        Col col = b.cols().stream().filter(c -> c.key().equals(sort)).findFirst()
            .orElse(b.cols().stream().filter(c -> c.key().equals(b.defaultSort())).findFirst().orElse(b.cols().get(0)));
        boolean asc = "asc".equalsIgnoreCase(dir) || (dir == null && "name".equals(col.key()));
        return " ORDER BY " + col.expr() + (asc ? " ASC" : " DESC") + " NULLS LAST, " + b.cols().get(0).expr() + " DESC";
    }

    private static Map<String, Object> row(Base b, Map<String, Object> r, boolean open) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Col col : b.cols()) {
            Object v = r.get("c_" + col.key());
            out.put(col.key(), switch (col.mask()) {
                case "name" -> Mask.name(v == null ? null : String.valueOf(v), open);
                case "email" -> Mask.email(v == null ? null : String.valueOf(v));
                case "mobile" -> Mask.mobile(v == null ? null : String.valueOf(v));
                case "ip" -> Mask.ip(v == null ? null : String.valueOf(v));
                default -> when(v);
            });
        }
        if (open && b.rowUser() != null) out.put("_user", r.get("c__user"));
        if ("demos".equals(b.name())) out.put("_demo", r.get("c_id"));
        return out;
    }

    /** Times in lists and CSV as India-time text ("2026-12-18 14:05"), not milliseconds. */
    static Object when(Object v) {
        if (v instanceof java.sql.Timestamp t) return t.toLocalDateTime().toString().replace('T', ' ').substring(0, 16);
        if (v instanceof java.time.OffsetDateTime o) return o.atZoneSameInstant(IST).toLocalDateTime().toString().replace('T', ' ').substring(0, 16);
        if (v instanceof java.sql.Date d) return d.toString();
        return v;
    }

    // ── One user's details ─────────────────────────────────────────────────────

    public Map<String, Object> user(User v, long id) {
        requireViewer(v);
        if (!permissions.can(v, USER)) throw AccessGuard.denied();
        InsightScope sc = InsightScope.of(v, jdbc);
        List<Object> args = new ArrayList<>();
        args.add(id);
        String cond = sc.users(args);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT u.id, u.tr_user_id, COALESCE(u.name, u.username) AS name, u.username, u.email, u.mobile, u.role_code, "
            + InsightCatalog.ST + " AS status, u.status_reason, ui.name AS institute, u.plan, " + InsightCatalog.CREATED + " AS joined, "
            + InsightCatalog.LAST_SIGN_IN + " AS last_sign_in, COALESCE(u.login_count,0) AS sign_ins, COALESCE(u.failed_login_count,0) AS failed_sign_ins, "
            + "insight_ts(u.plan_expiry) AS plan_expiry, u.consent_accepted_at, COALESCE(u.otp_enabled,0) = 1 AS two_step "
            + "FROM users u LEFT JOIN institutions ui ON ui.id = u.institution_id WHERE u.id = ? AND " + cond, args.toArray());
        if (rows.isEmpty()) throw AccessGuard.denied();
        Map<String, Object> p = new LinkedHashMap<>(rows.get(0));
        p.put("role_label", roleLabel((String) p.get("role_code")));
        p.put("under_18_consent", "Not recorded: date of birth and parental consent are not collected.");
        audit.record(v, "INSIGHTS_USER_OPEN", "user", id, (String) p.get("name"), null, Map.of("screen", "Application Insights"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("profile", p);
        out.put("features", jdbc.queryForList("SELECT t.action, COUNT(*) AS n, MAX(" + InsightCatalog.AUDIT_AT + ") AS last_at FROM audit_log t "
            + "WHERE t.actor_id = ? AND t.at >= now() - interval '90 days' GROUP BY t.action ORDER BY n DESC LIMIT 30", id));
        out.put("sign_ins", jdbc.queryForList("SELECT " + InsightCatalog.LOGIN_AT + " AS at, t.success, t.reason, "
            + "CASE WHEN COALESCE(t.device,'') ~* '(mobile|android|iphone|ipad)' THEN 'Mobile' ELSE 'Laptop' END AS device FROM login_activity t "
            + "WHERE t.user_id = ? ORDER BY t.login_at DESC LIMIT 10", id));
        boolean issueDesk = desk.has(v, SupportDeskService.deskPerm(Kind.ISSUE)), fbDesk = desk.has(v, SupportDeskService.deskPerm(Kind.FEEDBACK));
        out.put("issues", items("support_tickets", Kind.ISSUE, id, issueDesk));
        out.put("feedback", items("feedback", Kind.FEEDBACK, id, fbDesk));
        out.put("history", jdbc.queryForList("SELECT " + InsightCatalog.AUDIT_AT + " AS at, t.action, t.actor_name, t.target_name FROM audit_log t "
            + "WHERE (t.target_type = 'user' AND t.target_id = ?) OR t.actor_id = ? ORDER BY t.at DESC LIMIT 50", id, id));
        return out;
    }

    private String roleLabel(String code) {
        return jdbc.queryForList("SELECT label FROM acl_roles WHERE code = ?", String.class, code).stream().findFirst().orElse(code);
    }

    private List<Map<String, Object>> items(String table, Kind k, long userId, boolean staff) {
        String cols = k == Kind.ISSUE ? "t.id, t.ref_no, COALESCE(t.title, t.subject) AS title, t.category, upper(COALESCE(t.status,'NEW')) AS status, t.priority, t.created_at, t.updated_at"
                                      : "t.id, t.ref_no, COALESCE(t.title, t.message) AS title, t.category, upper(COALESCE(t.status,'SUBMITTED')) AS status, t.rating, t.created_at, t.updated_at";
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT " + cols + " FROM " + table + " t WHERE t.user_id = ? ORDER BY t.id DESC LIMIT 30", (int) userId)) {
            Map<String, Object> o = new LinkedHashMap<>(r);
            o.put("kind", k.name());
            o.put("replies", messages(k, ((Number) r.get("id")).longValue(), staff));
            list.add(o);
        }
        return list;
    }

    /** Thread of one issue or feedback; staff notes only for the desk that owns them. */
    private List<Map<String, Object>> messages(Kind k, long id, boolean staff) {
        return jdbc.queryForList("SELECT m.id, m.message, COALESCE(m.is_internal,0) = 1 AS internal, m.created_at, su.name AS sender, su.role_code AS sender_role "
            + "FROM ticket_messages m LEFT JOIN users su ON su.id = m.sender_id WHERE m.parent_type = ? AND m.ticket_id = ? "
            + (staff ? "" : "AND COALESCE(m.is_internal,0) = 0 ") + "ORDER BY m.id", k.name(), (int) id);
    }

    // ── Thread and reply (through the existing support desk) ───────────────────

    private void requireTicketInScope(User v, Kind k, long id) {
        InsightScope sc = InsightScope.of(v, jdbc);
        List<Object> args = new ArrayList<>();
        args.add((int) id);
        String table = k == Kind.ISSUE ? "support_tickets" : "feedback";
        String cond = sc.users(args);
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " t JOIN users u ON u.id = t.user_id WHERE t.id = ? AND " + cond, Integer.class, args.toArray());
        if (n == null || n == 0) throw AccessGuard.denied();
    }

    public Map<String, Object> thread(User v, String kind, long id) {
        requireSection(v, "support");
        Kind k = kind(kind);
        requireTicketInScope(v, k, id);
        boolean staff = desk.has(v, SupportDeskService.deskPerm(k));
        String table = k == Kind.ISSUE ? "support_tickets" : "feedback";
        Map<String, Object> t = jdbc.queryForMap("SELECT t.*, u.name AS user_name, u.role_code AS user_role, ui.name AS institute, a.name AS assigned_name FROM " + table
            + " t JOIN users u ON u.id = t.user_id LEFT JOIN institutions ui ON ui.id = t.institution_id LEFT JOIN users a ON a.id = t.assigned_to WHERE t.id = ?", id);
        t.remove("screenshot_path");
        t.put("user_name", Mask.name((String) t.get("user_name"), permissions.can(v, USER)));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", k.name());
        out.put("ticket", t);
        out.put("messages", messages(k, id, staff));
        out.put("timeline", jdbc.queryForList("SELECT h.from_status, h.to_status, h.reason, h.changed_at, cu.name AS changed_by_name FROM support_status_history h "
            + "LEFT JOIN users cu ON cu.id = h.changed_by WHERE h.parent_type = ? AND h.parent_id = ? ORDER BY h.id", k.name(), id));
        out.put("staff", staff);
        out.put("may_reply", permissions.can(v, REPLY));
        out.put("desk_link", staff ? (k == Kind.ISSUE ? "/admin/issue-desk?open=" : "/admin/feedback-desk?open=") + id : null);
        return out;
    }

    /** Reply or staff note: the support desk writes it, sends the bell and outbox notice, and applies its rules. */
    public Map<String, Object> reply(User v, String kind, long id, String body, boolean internal) {
        requireSection(v, "support");
        if (!permissions.can(v, REPLY)) throw AccessGuard.denied();
        Kind k = kind(kind);
        requireTicketInScope(v, k, id);
        desk.comment(v, k, id, body, internal);
        return thread(v, kind, id);
    }

    static Kind kind(String k) {
        return switch (k == null ? "" : k.toLowerCase()) {
            case "issue" -> Kind.ISSUE;
            case "feedback" -> Kind.FEEDBACK;
            default -> throw new IllegalArgumentException("Unknown request type.");
        };
    }
}
