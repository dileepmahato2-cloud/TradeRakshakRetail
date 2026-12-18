package com.traderakshak.service.insights;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Every number on the Application Insights page, defined once. A number is a {@link Metric}: a base (which
 * table, which columns its list shows) and a condition. The count and the list are both built from
 * {@link #from} and {@link #where}, so the number on a card and the rows behind it cannot disagree.
 *
 * <p>Pure: no database. The service runs the SQL; the tests check the definitions.
 */
public final class InsightCatalog {

    /** One column of a drill-down list. mask: none, name, email, mobile, ip. */
    public record Col(String key, String label, String expr, String mask) {}

    /** A table the page counts and lists. userJoin: users are joined as {@code u} (scope applies through them). */
    public record Base(String name, String from, boolean userJoin, String instituteCol, boolean instituteRows,
                       boolean platformOnly, List<Col> cols, String defaultSort, List<String> search, String rowUser) {}

    /** A number: count = SELECT COUNT(*) FROM base WHERE scope AND filters AND cond. since: the oldest row's time. */
    public record Metric(String key, String param, String base, String label, String cond, List<Object> args, String since) {}

    /** A risk rule as the Super Admin set it. */
    public record Rule(String key, String segment, String label, String owner, String nextStep, Integer paramDays,
                       int mediumFrom, int highFrom, boolean enabled, int sortOrder) {}

    public record Filters(LocalDate from, LocalDate to, LocalDate asOf, Long institute, String category, String status) {}

    public static final List<String> STATUSES = List.of("active", "pending", "locked", "inactive", "suspended", "deleted");
    public static final Map<String, List<String>> CATEGORIES = new LinkedHashMap<>();
    static {
        CATEGORIES.put("RETAIL", List.of("RETAIL"));
        CATEGORIES.put("DISTRIBUTOR", List.of("DISTRIBUTOR"));
        CATEGORIES.put("INSTITUTE", List.of("INSTITUTE", "FACILITATOR", "STUDENT"));
        CATEGORIES.put("INSTITUTE_ADMIN", List.of("INSTITUTE"));
        CATEGORIES.put("FACILITATOR", List.of("FACILITATOR"));
        CATEGORIES.put("STUDENT", List.of("STUDENT"));
        CATEGORIES.put("EMPLOYEE", List.of("STAFF", "ADMIN"));
        CATEGORIES.put("SUPER_ADMIN", List.of("SUPER_ADMIN"));
    }
    /** Feature groups for "most used": audit actions each one writes. */
    public static final Map<String, String> FEATURES = new LinkedHashMap<>();
    static {
        FEATURES.put("chart", "Chart");
        FEATURES.put("strategy", "Qualified Stocks strategies");
        FEATURES.put("upload", "File uploads");
        FEATURES.put("alerts", "Telegram alerts");
        FEATURES.put("export", "Exports");
        FEATURES.put("permissions", "Access changes");
    }
    static String featureCond(String f) {
        return switch (f) {
            case "chart" -> "t.action LIKE 'CHART\\_%'";
            case "strategy" -> "t.action LIKE 'QS\\_STRATEGY\\_%'";
            case "upload" -> "(t.action IN ('QS_UPLOAD','STOCK_UPLOAD') OR t.action LIKE '%UPLOAD%')";
            case "alerts" -> "(t.action LIKE 'TELEGRAM\\_%' OR t.action LIKE 'CHART\\_ALERT\\_%' OR t.action = 'QS_TELEGRAM_POSTED')";
            case "export" -> "t.action LIKE '%EXPORT%'";
            case "permissions" -> "(t.action LIKE '%PERMISSION%' OR t.action LIKE '%CEILING%' OR t.action LIKE 'TEMPLATE%' OR t.action = 'USER_INSTITUTES_SET')";
            default -> throw new IllegalArgumentException("Unknown feature: " + f);
        };
    }

    // ── SQL pieces ─────────────────────────────────────────────────────────────

    /** The account's status as the Accounts screen shows it; a lock that is still running counts as locked. */
    public static final String ST = "(CASE WHEN u.deleted_at IS NOT NULL THEN 'deleted' "
        + "WHEN lower(COALESCE(u.status,'active')) = 'active' AND insight_ts(u.lockout_until) > (now() AT TIME ZONE 'Asia/Kolkata') THEN 'locked' "
        + "ELSE lower(COALESCE(u.status,'active')) END)";
    static final String CREATED = "insight_ts(u.created_at)";
    static final String LAST_SIGN_IN = "GREATEST(insight_ts(u.last_login), (u.last_active_at AT TIME ZONE 'Asia/Kolkata'))";
    static final String INST_EXPIRY = "COALESCE(insight_ts(i.subscription_expiry), insight_ts(i.plan_expiry))";
    public static final String T_CREATED = "insight_ts(t.created_at)";
    public static final String AUDIT_AT = "(t.at AT TIME ZONE 'Asia/Kolkata')";
    public static final String LOGIN_AT = "(t.login_at AT TIME ZONE 'Asia/Kolkata')";
    public static final String DM_CREATED = "(t.created_at AT TIME ZONE 'Asia/Kolkata')";
    public static final List<String> DEMO_STATUSES = List.of("REQUESTED", "CONFIRMED", "COMPLETED", "NO_SHOW", "CANCELLED");
    /** A user created after the booking with the same email or the same 10-digit mobile. */
    static final String DM_CONVERTED = "EXISTS (SELECT 1 FROM users cu WHERE cu.deleted_at IS NULL AND insight_ts(cu.created_at) > " + "(t.created_at AT TIME ZONE 'Asia/Kolkata')"
        + " AND (lower(cu.email) = lower(t.email) OR (length(regexp_replace(COALESCE(cu.mobile,''),'\\D','','g')) >= 10"
        + " AND right(regexp_replace(COALESCE(cu.mobile,''),'\\D','','g'),10) = right(regexp_replace(t.mobile,'\\D','','g'),10))))";
    static final String OPEN_TICKET = "(t.merged_into IS NULL AND upper(COALESCE(t.status,'NEW')) NOT IN ('RESOLVED','CLOSED'))";
    static final String MOBILE_DEVICE = "(COALESCE(t.device,'') ~* '(mobile|android|iphone|ipad)')";

    static final String USER_COLS_NAME = "COALESCE(u.name, u.username, u.email)";

    public static final Map<String, Base> BASES = new LinkedHashMap<>();
    static {
        BASES.put("users", new Base("users", "users u LEFT JOIN institutions ui ON ui.id = u.institution_id", true, "u.institution_id", false, false, List.of(
            new Col("id", "ID", "u.id", "none"),
            new Col("user_code", "User ID", "u.tr_user_id", "none"),
            new Col("name", "Name", USER_COLS_NAME, "name"),
            new Col("email", "Email", "u.email", "email"),
            new Col("mobile", "Mobile", "u.mobile", "mobile"),
            new Col("role", "Category", "u.role_code", "none"),
            new Col("institute", "Institute", "ui.name", "none"),
            new Col("status", "Status", ST, "none"),
            new Col("created", "Joined", CREATED, "none"),
            new Col("last_sign_in", "Last sign-in", LAST_SIGN_IN, "none"),
            new Col("sign_ins", "Sign-ins", "COALESCE(u.login_count,0)", "none"),
            new Col("plan_expiry", "Plan ends", "insight_ts(u.plan_expiry)", "none")),
            "created", List.of("u.name", "u.email", "u.tr_user_id", "u.mobile", "ui.name"), "u.id"));
        BASES.put("tickets", new Base("tickets", "support_tickets t JOIN users u ON u.id = t.user_id LEFT JOIN institutions ui ON ui.id = t.institution_id "
            + "LEFT JOIN users a ON a.id = t.assigned_to", true, "t.institution_id", false, false, List.of(
            new Col("id", "ID", "t.id", "none"),
            new Col("ref", "Reference", "t.ref_no", "none"),
            new Col("title", "Issue", "COALESCE(t.title, t.subject)", "none"),
            new Col("name", "User", USER_COLS_NAME, "name"),
            new Col("role", "Category", "u.role_code", "none"),
            new Col("institute", "Institute", "ui.name", "none"),
            new Col("category", "Screen", "t.category", "none"),
            new Col("status", "Status", "upper(COALESCE(t.status,'NEW'))", "none"),
            new Col("priority", "Priority", "t.priority", "none"),
            new Col("assigned", "Assigned to", "a.name", "none"),
            new Col("created", "Created", T_CREATED, "none"),
            new Col("updated", "Updated", "insight_ts(t.updated_at)", "none")),
            "created", List.of("t.ref_no", "t.title", "t.subject", "u.name", "ui.name", "t.category"), "u.id"));
        BASES.put("feedback", new Base("feedback", "feedback t JOIN users u ON u.id = t.user_id LEFT JOIN institutions ui ON ui.id = t.institution_id "
            + "LEFT JOIN users a ON a.id = t.assigned_to", true, "t.institution_id", false, false, List.of(
            new Col("id", "ID", "t.id", "none"),
            new Col("ref", "Reference", "t.ref_no", "none"),
            new Col("title", "Feedback", "COALESCE(t.title, t.message)", "none"),
            new Col("name", "User", USER_COLS_NAME, "name"),
            new Col("role", "Category", "u.role_code", "none"),
            new Col("institute", "Institute", "ui.name", "none"),
            new Col("category", "Type", "t.category", "none"),
            new Col("status", "Status", "upper(COALESCE(t.status,'SUBMITTED'))", "none"),
            new Col("rating", "Rating", "t.rating", "none"),
            new Col("assigned", "Assigned to", "a.name", "none"),
            new Col("created", "Created", T_CREATED, "none")),
            "created", List.of("t.ref_no", "t.title", "t.message", "u.name", "ui.name", "t.category"), "u.id"));
        BASES.put("logins", new Base("logins", "login_activity t JOIN users u ON u.id = t.user_id", true, "u.institution_id", false, false, List.of(
            new Col("id", "ID", "t.id", "none"),
            new Col("at", "Time", LOGIN_AT, "none"),
            new Col("name", "User", USER_COLS_NAME, "name"),
            new Col("role", "Category", "u.role_code", "none"),
            new Col("result", "Result", "CASE WHEN t.success THEN 'Signed in' ELSE 'Refused' END", "none"),
            new Col("reason", "Reason", "t.reason", "none"),
            new Col("device", "Device", "CASE WHEN " + MOBILE_DEVICE + " THEN 'Mobile' ELSE 'Laptop' END", "none"),
            new Col("ip", "IP address", "t.ip", "ip")),
            "at", List.of("u.name", "t.reason", "t.device"), "u.id"));
        BASES.put("audit", new Base("audit", "audit_log t LEFT JOIN users u ON u.id = t.actor_id", true, "t.institution_id", false, false, List.of(
            new Col("id", "ID", "t.id", "none"),
            new Col("at", "Time", AUDIT_AT, "none"),
            new Col("name", "Done by", "COALESCE(u.name, t.actor_name)", "name"),
            new Col("role", "Category", "COALESCE(u.role_code, t.actor_role)", "none"),
            new Col("action", "Action", "t.action", "none"),
            new Col("record", "Record", "t.target_name", "none")),
            "at", List.of("t.action", "t.actor_name", "t.target_name"), "u.id"));
        BASES.put("telegram", new Base("telegram", "notification_delivery_log t LEFT JOIN users u ON u.id = t.user_id LEFT JOIN institutions ui ON ui.id = t.institute_id",
            false, "t.institute_id", false, false, List.of(
            new Col("id", "ID", "t.id", "none"),
            new Col("created", "Time", T_CREATED, "none"),
            new Col("institute", "Institute", "COALESCE(ui.name, 'Platform channel')", "none"),
            new Col("subject", "Message", "t.subject", "none"),
            new Col("status", "Status", "t.status", "none"),
            new Col("attempts", "Attempts", "COALESCE(t.attempts,1)", "none"),
            new Col("error", "Error", "t.error_message", "none")),
            "created", List.of("t.subject", "t.status", "ui.name"), null));
        BASES.put("institutes", new Base("institutes", "institutions i", false, "i.id", true, false, List.of(
            new Col("id", "ID", "i.id", "none"),
            new Col("name", "Institute", "i.name", "none"),
            new Col("status", "Status", "lower(COALESCE(i.status,'active'))", "none"),
            new Col("plan_end", "Plan ends", INST_EXPIRY, "none"),
            new Col("students", "Students", "(SELECT COUNT(*) FROM users s WHERE s.institution_id = i.id AND s.role_code = 'STUDENT' AND s.deleted_at IS NULL)", "none"),
            new Col("seats", "Student seats", "i.max_students", "none"),
            new Col("admins", "Active admins", "(SELECT COUNT(*) FROM users s WHERE s.institution_id = i.id AND s.role_code = 'INSTITUTE' AND s.deleted_at IS NULL AND lower(COALESCE(s.status,'active')) = 'active')", "none")),
            "name", List.of("i.name", "i.short_code", "i.city"), null));
        BASES.put("permissions", new Base("permissions", "acl_user_permissions t JOIN users u ON u.id = t.user_id LEFT JOIN acl_permissions p ON p.code = t.permission_code",
            true, "u.institution_id", false, false, List.of(
            new Col("id", "User ID", "u.id", "none"),
            new Col("name", "User", USER_COLS_NAME, "name"),
            new Col("role", "Category", "u.role_code", "none"),
            new Col("permission", "Extra permission", "COALESCE(p.module_label, t.permission_code)", "none"),
            new Col("updated", "Given on", "(t.updated_at AT TIME ZONE 'Asia/Kolkata')", "none")),
            "updated", List.of("u.name", "t.permission_code", "p.module_label"), "u.id"));
        BASES.put("uploads", new Base("uploads", "qsw_upload t JOIN users u ON u.id = t.owner_id", true, "t.institute_id", false, false, List.of(
            new Col("id", "ID", "t.id", "none"),
            new Col("at", "Uploaded", "(t.uploaded_at AT TIME ZONE 'Asia/Kolkata')", "none"),
            new Col("name", "User", USER_COLS_NAME, "name"),
            new Col("file", "File", "t.file_name", "none"),
            new Col("rows", "Rows read", "t.rows_read", "none"),
            new Col("saved", "Rows saved", "t.rows_saved", "none"),
            new Col("skipped", "Rows skipped", "t.rows_skipped", "none")),
            "at", List.of("t.file_name", "u.name"), "u.id"));
        BASES.put("data_views", new Base("data_views", "data_use_log t JOIN users u ON u.id = t.user_id", true, "t.institution_id", false, false, List.of(
            new Col("id", "ID", "t.id", "none"),
            new Col("at", "Time", "(t.read_at AT TIME ZONE 'Asia/Kolkata')", "none"),
            new Col("name", "User", USER_COLS_NAME, "name"),
            new Col("role", "Category", "u.role_code", "none"),
            new Col("screen", "Screen", "t.screen", "none"),
            new Col("lag", "Lag (days)", "t.lag_days", "none")),
            "at", List.of("t.screen", "u.name"), "u.id"));
        BASES.put("enquiries", new Base("enquiries", "inst_enquiries t LEFT JOIN institutions ui ON ui.id = t.institution_id", false, "t.institution_id", false, false, List.of(
            new Col("id", "ID", "t.id", "none"),
            new Col("created", "Received", T_CREATED, "none"),
            new Col("name", "Name", "t.enquirer_name", "name"),
            new Col("email", "Email", "t.email", "email"),
            new Col("phone", "Mobile", "t.phone", "mobile"),
            new Col("institute", "Institute", "ui.name", "none"),
            new Col("status", "Status", "lower(COALESCE(t.status,'new'))", "none"),
            new Col("converted", "Converted", "insight_ts(t.converted_at)", "none")),
            "created", List.of("t.enquirer_name", "t.status", "ui.name", "t.source"), null));
        BASES.put("commissions", new Base("commissions", "agent_commissions t LEFT JOIN users u ON u.id = t.agent_user_id", false, null, false, true, List.of(
            new Col("id", "ID", "t.id", "none"),
            new Col("created", "Created", T_CREATED, "none"),
            new Col("name", "Distributor", USER_COLS_NAME, "name"),
            new Col("plan", "Plan", "t.plan_name", "none"),
            new Col("amount", "Sale amount", "COALESCE(t.payment_amount, t.plan_amount)", "none"),
            new Col("commission", "Commission", "COALESCE(t.total_commission, t.commission_amount)", "none"),
            new Col("status", "Status", "lower(COALESCE(t.status,'pending'))", "none")),
            "created", List.of("u.name", "t.plan_name", "t.status"), "u.id"));
        BASES.put("referrals", new Base("referrals", "referrals t LEFT JOIN users u ON u.id = t.referrer_user_id LEFT JOIN users r ON r.id = t.referred_user_id",
            false, null, false, true, List.of(
            new Col("id", "ID", "t.id", "none"),
            new Col("at", "Referred", "insight_ts(t.referred_at)", "none"),
            new Col("name", "Distributor", USER_COLS_NAME, "name"),
            new Col("referred", "Referred user", "COALESCE(r.name, r.email)", "name"),
            new Col("status", "Status", "t.status", "none")),
            "at", List.of("u.name", "r.name", "t.status"), "r.id"));
        BASES.put("feed", new Base("feed", "(SELECT insight_ts(MAX(trade_date)) AS last_at FROM broker_market_candles) t", false, null, false, true, List.of(
            new Col("last", "Latest market day stored", "t.last_at", "none")), "last", List.of(), null));
        BASES.put("demos", new Base("demos", "demo_booking t LEFT JOIN users a ON a.id = t.assigned_to", false, null, false, true, List.of(
            new Col("id", "ID", "t.id", "none"),
            new Col("ref", "Reference", "t.ref_no", "none"),
            new Col("created", "Booked", DM_CREATED, "none"),
            new Col("slot", "Demo time (IST)", "t.slot_at", "none"),
            new Col("name", "Name", "t.full_name", "name"),
            new Col("email", "Email", "t.email", "email"),
            new Col("mobile", "Mobile", "t.mobile", "mobile"),
            new Col("mode", "Mode", "CASE t.mode WHEN 'IN_PERSON' THEN 'In person' ELSE 'Online' END", "none"),
            new Col("status", "Status", "t.status", "none"),
            new Col("assigned", "Assigned to", "a.name", "none"),
            new Col("verified", "Verified by", "t.verified_by", "none"),
            new Col("outcome", "Outcome note", "t.outcome_note", "none")),
            "slot", List.of("t.ref_no", "t.full_name", "t.status", "a.name"), null));
        BASES.put("setting", new Base("setting", "(SELECT CAST(? AS INTEGER) AS lag_days) t", false, null, false, true, List.of(
            new Col("lag", "Institute price lag (days)", "t.lag_days", "none")), "lag", List.of(), null));
    }

    private final InsightScope scope;
    private final Filters f;
    private final LocalDateTime now;
    private final Map<String, Rule> rules;
    private final int instituteLagDays;

    public InsightCatalog(InsightScope scope, Filters f, LocalDateTime now, Map<String, Rule> rules, int instituteLagDays) {
        this.scope = scope;
        this.f = f;
        this.now = now;
        this.rules = rules;
        this.instituteLagDays = instituteLagDays;
    }

    public LocalDateTime now() { return now; }
    public Filters filters() { return f; }

    private LocalDateTime dayStart() { return now.toLocalDate().atStartOfDay(); }
    private LocalDateTime weekStart() { return now.toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).atStartOfDay(); }
    private LocalDateTime monthStart() { return now.toLocalDate().withDayOfMonth(1).atStartOfDay(); }
    private LocalDateTime rangeFrom() { return (f.from() != null ? f.from() : now.toLocalDate().minusDays(29)).atStartOfDay(); }
    private LocalDateTime rangeTo() { return (f.to() != null ? f.to() : now.toLocalDate()).plusDays(1).atStartOfDay(); }
    private int days(String rule, int fallback) {
        Rule r = rules.get(rule);
        return r == null || r.paramDays() == null ? fallback : r.paramDays();
    }

    private static Metric m(String key, String param, String base, String label, String cond, List<Object> args, String since) {
        return new Metric(key, param, base, label, cond, args, since);
    }
    private static List<Object> a(Object... v) { return new ArrayList<>(List.of(v)); }

    /** The number called {@code key} (with its parameter, if it takes one). Unknown keys are refused. */
    public Metric metric(String key, String p) {
        String param = p == null ? "" : p.trim();
        LocalDateTime rf = rangeFrom(), rt = rangeTo();
        return switch (key) {
            // ── Users by category ──
            case "u.total" -> m(key, param, "users", "All users", "TRUE", a(), CREATED);
            case "u.cat" -> m(key, param, "users", cat(param).label, cat(param).cond, a(), CREATED);
            case "u.cat_status" -> {
                String[] parts = param.split(":", 2);
                if (parts.length != 2 || !STATUSES.contains(parts[1])) throw new IllegalArgumentException("Unknown status");
                Cat c = cat(parts[0]);
                List<Object> args = a(parts[1]);
                yield m(key, param, "users", c.label + " > " + label(parts[1]), c.cond + " AND " + ST + " = ?", args, CREATED);
            }
            case "u.status" -> {
                if (!STATUSES.contains(param)) throw new IllegalArgumentException("Unknown status");
                yield m(key, param, "users", label(param), ST + " = ?", a(param), CREATED);
            }
            case "u.new_week" -> m(key, param, "users", "New this week", CREATED + " >= ?", a(weekStart()), CREATED);
            case "u.new_month" -> m(key, param, "users", "New this month", CREATED + " >= ?", a(monthStart()), CREATED);
            case "u.new_range" -> m(key, param, "users", "Joined in the selected dates", CREATED + " >= ? AND " + CREATED + " < ?", a(rf, rt), CREATED);
            case "u.active7" -> m(key, param, "users", "Signed in, last 7 days", LAST_SIGN_IN + " >= ?", a(dayStart().minusDays(6)), LAST_SIGN_IN);
            case "u.active30" -> m(key, param, "users", "Signed in, last 30 days", LAST_SIGN_IN + " >= ?", a(dayStart().minusDays(29)), LAST_SIGN_IN);
            case "u.never" -> m(key, param, "users", "Never signed in", "COALESCE(u.login_count,0) = 0 AND " + LAST_SIGN_IN + " IS NULL AND u.deleted_at IS NULL", a(), CREATED);
            case "u.until" -> {
                LocalDate d = LocalDate.parse(param);
                yield m(key, param, "users", "Users on " + d, CREATED + " < ? AND (u.deleted_at IS NULL OR u.deleted_at >= ?)",
                    a(d.plusDays(1).atStartOfDay(), d.plusDays(1).atStartOfDay()), CREATED);
            }
            // ── Risks: accounts ──
            case "acc_locked" -> m(key, param, "users", rl(key), ST + " = 'locked'", a(), "insight_ts(u.lockout_until)");
            case "acc_suspended" -> m(key, param, "users", rl(key), ST + " = 'suspended'", a(), "u.status_changed_at");
            case "acc_failed_signins" -> m(key, param, "users", rl(key), "u.deleted_at IS NULL AND COALESCE(u.failed_login_count,0) >= 3", a(), LAST_SIGN_IN);
            case "acc_no_admin" -> m(key, param, "users", rl(key), "u.deleted_at IS NULL AND u.role_code IN ('FACILITATOR','STUDENT') AND u.institution_id IS NOT NULL "
                + "AND NOT EXISTS (SELECT 1 FROM users ad WHERE ad.institution_id = u.institution_id AND ad.role_code = 'INSTITUTE' "
                + "AND ad.deleted_at IS NULL AND lower(COALESCE(ad.status,'active')) = 'active')", a(), CREATED);
            case "acc_dormant" -> m(key, param, "users", rl(key), "u.deleted_at IS NULL AND " + ST + " = 'active' AND COALESCE(" + LAST_SIGN_IN + ", " + CREATED + ") < ?",
                a(now.minusDays(days(key, 60))), "COALESCE(" + LAST_SIGN_IN + ", " + CREATED + ")");
            // ── Risks: institutes ──
            case "inst_expiring" -> m(key, param, "institutes", rl(key), INST_EXPIRY + " < ?", a(now.plusDays(days(key, 60))), INST_EXPIRY);
            case "inst_seats" -> m(key, param, "institutes", rl(key), "COALESCE(i.max_students,0) > 0 AND (SELECT COUNT(*) FROM users s WHERE s.institution_id = i.id "
                + "AND s.role_code = 'STUDENT' AND s.deleted_at IS NULL) >= 0.9 * i.max_students", a(), "insight_ts(i.created_at)");
            case "inst_no_admin" -> m(key, param, "institutes", rl(key), "lower(COALESCE(i.status,'active')) <> 'deleted' AND NOT EXISTS (SELECT 1 FROM users s "
                + "WHERE s.institution_id = i.id AND s.role_code = 'INSTITUTE' AND s.deleted_at IS NULL AND lower(COALESCE(s.status,'active')) = 'active')", a(), "insight_ts(i.created_at)");
            case "inst_suspended" -> m(key, param, "institutes", rl(key), "lower(COALESCE(i.status,'active')) = 'suspended'", a(), "insight_ts(i.updated_at)");
            // ── Risks: Retail and Distributor ──
            case "rd_expiring" -> m(key, param, "users", rl(key), "u.role_code IN ('RETAIL','DISTRIBUTOR') AND u.deleted_at IS NULL "
                + "AND insight_ts(u.plan_expiry) >= ? AND insight_ts(u.plan_expiry) < ?", a(now, now.plusDays(days(key, 15))), "insight_ts(u.plan_expiry)");
            case "rd_overdue" -> m(key, param, "users", rl(key), "u.role_code IN ('RETAIL','DISTRIBUTOR') AND " + ST + " = 'active' AND insight_ts(u.plan_expiry) < ?",
                a(now), "insight_ts(u.plan_expiry)");
            case "rd_commission" -> m(key, param, "commissions", rl(key), "lower(COALESCE(t.status,'pending')) = 'pending' AND " + T_CREATED + " < ?",
                a(now.minusDays(days(key, 30))), T_CREATED);
            case "rd_approvals" -> m(key, param, "users", rl(key), ST + " = 'pending' AND " + CREATED + " < ?", a(now.minusDays(days(key, 3))), CREATED);
            // ── Risks: access control ──
            case "ac_extra_perms" -> m(key, param, "permissions", rl(key), "t.allowed AND NOT EXISTS (SELECT 1 FROM acl_role_permissions rp "
                + "WHERE rp.role_code = u.role_code AND rp.permission_code = t.permission_code)", a(), "(t.updated_at AT TIME ZONE 'Asia/Kolkata')");
            case "ac_extra_super" -> m(key, param, "users", rl(key), "u.role_code = 'SUPER_ADMIN' AND u.deleted_at IS NULL "
                + "AND u.id <> (SELECT MIN(s.id) FROM users s WHERE s.role_code = 'SUPER_ADMIN' AND s.deleted_at IS NULL)", a(), CREATED);
            case "ac_staff_wide" -> m(key, param, "users", rl(key), "u.role_code = 'STAFF' AND u.deleted_at IS NULL AND (SELECT COUNT(*) FROM acl_permissions ap WHERE "
                + "(EXISTS (SELECT 1 FROM acl_role_permissions rp WHERE rp.role_code = u.role_code AND rp.permission_code = ap.code) "
                + "AND NOT EXISTS (SELECT 1 FROM acl_user_permissions d WHERE d.user_id = u.id AND d.permission_code = ap.code AND NOT d.allowed)) "
                + "OR EXISTS (SELECT 1 FROM acl_user_permissions g WHERE g.user_id = u.id AND g.permission_code = ap.code AND g.allowed)) >= ?",
                a(days(key, 10)), CREATED);
            case "ac_changes" -> m(key, param, "audit", rl(key), featureCond("permissions") + " AND " + AUDIT_AT + " >= ?", a(now.minusDays(days(key, 7))), AUDIT_AT);
            // ── Risks: alerts and data ──
            case "al_tg_failed" -> m(key, param, "telegram", rl(key), "t.channel = 'TELEGRAM' AND t.status = 'FAILED' AND " + T_CREATED + " >= ?",
                a(now.minusDays(days(key, 7))), T_CREATED);
            case "al_tg_retries" -> m(key, param, "telegram", rl(key), "t.channel = 'TELEGRAM' AND COALESCE(t.attempts,1) > 1 AND " + T_CREATED + " >= ?",
                a(now.minusDays(days(key, 7))), T_CREATED);
            case "al_feed_late" -> m(key, param, "feed", rl(key), "(t.last_at IS NULL OR t.last_at < ?)", a(workingDaysBack(days(key, 2))), "t.last_at");
            case "al_lag_off" -> m(key, param, "setting", rl(key), "t.lag_days < ?", a(days(key, 30)), null);
            case "al_uploads" -> m(key, param, "uploads", rl(key), "t.deleted_at IS NULL AND COALESCE(t.rows_skipped,0) > 0 AND (t.uploaded_at AT TIME ZONE 'Asia/Kolkata') >= ?",
                a(now.minusDays(days(key, 30))), "(t.uploaded_at AT TIME ZONE 'Asia/Kolkata')");
            // ── Risks: compliance ──
            case "co_words" -> m(key, param, "audit", rl(key), "t.action = 'WORDS_REJECTED' AND " + AUDIT_AT + " >= ?", a(now.minusDays(days(key, 30))), AUDIT_AT);
            case "co_enquiries" -> m(key, param, "enquiries", rl(key), "t.converted_at IS NULL AND lower(COALESCE(t.status,'new')) IN ('new','open','pending') "
                + "AND " + T_CREATED + " < ?", a(now.minusDays(days(key, 2))), T_CREATED);
            case "co_old_issues" -> m(key, param, "tickets", rl(key), OPEN_TICKET + " AND " + T_CREATED + " < ?", a(now.minusDays(days(key, 7))), T_CREATED);
            // ── Risks: security ──
            case "se_pw_resets" -> m(key, param, "audit", rl(key), "t.action = 'PASSWORD_RESET' AND " + AUDIT_AT + " >= ?", a(now.minusDays(days(key, 7))), AUDIT_AT);
            case "se_2fa_fail" -> m(key, param, "logins", rl(key), "NOT t.success AND COALESCE(t.reason,'') ~* '(two|2fa|mfa|code|otp)' AND " + LOGIN_AT + " >= ?",
                a(now.minusDays(days(key, 7))), LOGIN_AT);
            case "se_admin_others" -> m(key, param, "audit", rl(key), "(t.action LIKE '%VIEW\\_OTHERS%' OR t.action IN ('INSIGHTS_USER_OPEN','INSIGHTS_EXPORT')) AND " + AUDIT_AT + " >= ?",
                a(now.minusDays(days(key, 7))), AUDIT_AT);
            // ── Reported issues and feedback ──
            case "s.open" -> m(key, param, "tickets", "Open issues", OPEN_TICKET, a(), T_CREATED);
            case "s.new_today" -> m(key, param, "tickets", "New issues today", T_CREATED + " >= ?", a(dayStart()), T_CREATED);
            case "s.overdue" -> m(key, param, "tickets", "Overdue issues", OPEN_TICKET + " AND ((t.resolution_due IS NOT NULL AND t.resolution_due < ?) "
                + "OR (t.first_response_at IS NULL AND t.response_due IS NOT NULL AND t.response_due < ?))", a(nowTz(), nowTz()), T_CREATED);
            case "s.replied" -> m(key, param, "tickets", "Issues with a first reply (selected dates)", "t.first_response_at IS NOT NULL AND " + T_CREATED + " >= ? AND " + T_CREATED + " < ?",
                a(rf, rt), T_CREATED);
            case "s.resolved" -> m(key, param, "tickets", "Resolved issues (selected dates)", "t.resolved_at IS NOT NULL AND " + T_CREATED + " >= ? AND " + T_CREATED + " < ?",
                a(rf, rt), T_CREATED);
            case "s.all" -> m(key, param, "tickets", "Issues (selected dates)", T_CREATED + " >= ? AND " + T_CREATED + " < ?", a(rf, rt), T_CREATED);
            case "s.cat" -> m(key, param, "tickets", "Issues: " + (param.isEmpty() ? "No screen" : param), "COALESCE(t.category,'') = ? AND " + T_CREATED + " >= ? AND " + T_CREATED + " < ?",
                a(param, rf, rt), T_CREATED);
            case "s.inst" -> instParam(key, param, "tickets", "Issues", "t.institution_id", T_CREATED + " >= ? AND " + T_CREATED + " < ?", a(rf, rt));
            case "s.status" -> m(key, param, "tickets", "Issues: " + label(param), "upper(COALESCE(t.status,'NEW')) = ?", a(param.toUpperCase()), T_CREATED);
            case "f.all" -> m(key, param, "feedback", "Feedback (selected dates)", T_CREATED + " >= ? AND " + T_CREATED + " < ?", a(rf, rt), T_CREATED);
            case "f.rated" -> m(key, param, "feedback", "Rated feedback (selected dates)", "t.rating IS NOT NULL AND " + T_CREATED + " >= ? AND " + T_CREATED + " < ?", a(rf, rt), T_CREATED);
            case "f.open" -> m(key, param, "feedback", "Open feedback", "upper(COALESCE(t.status,'SUBMITTED')) NOT IN ('CLOSED','RELEASED','DECLINED')", a(), T_CREATED);
            case "f.cat" -> m(key, param, "feedback", "Feedback: " + (param.isEmpty() ? "No type" : param), "COALESCE(t.category,'') = ? AND " + T_CREATED + " >= ? AND " + T_CREATED + " < ?",
                a(param, rf, rt), T_CREATED);
            case "f.inst" -> instParam(key, param, "feedback", "Feedback", "t.institution_id", T_CREATED + " >= ? AND " + T_CREATED + " < ?", a(rf, rt));
            // ── Usage ──
            case "g.feature" -> {
                if (!FEATURES.containsKey(param)) throw new IllegalArgumentException("Unknown feature");
                yield m(key, param, "audit", FEATURES.get(param) + " (selected dates)", featureCond(param) + " AND " + AUDIT_AT + " >= ? AND " + AUDIT_AT + " < ?", a(rf, rt), AUDIT_AT);
            }
            case "g.feature_day" -> {
                String[] parts = param.split(":", 2);
                if (parts.length != 2 || !FEATURES.containsKey(parts[0])) throw new IllegalArgumentException("Unknown feature");
                LocalDate d = LocalDate.parse(parts[1]);
                yield m(key, param, "audit", FEATURES.get(parts[0]) + " on " + d, featureCond(parts[0]) + " AND " + AUDIT_AT + " >= ? AND " + AUDIT_AT + " < ?",
                    a(d.atStartOfDay(), d.plusDays(1).atStartOfDay()), AUDIT_AT);
            }
            case "g.data_views" -> m(key, param, "data_views", "Delayed-data screens opened (selected dates)", "(t.read_at AT TIME ZONE 'Asia/Kolkata') >= ? AND (t.read_at AT TIME ZONE 'Asia/Kolkata') < ?",
                a(rf, rt), "(t.read_at AT TIME ZONE 'Asia/Kolkata')");
            case "g.signins" -> m(key, param, "logins", "Sign-ins (selected dates)", "t.success AND " + LOGIN_AT + " >= ? AND " + LOGIN_AT + " < ?", a(rf, rt), LOGIN_AT);
            case "g.refused" -> m(key, param, "logins", "Refused sign-ins (selected dates)", "NOT t.success AND " + LOGIN_AT + " >= ? AND " + LOGIN_AT + " < ?", a(rf, rt), LOGIN_AT);
            case "g.heat" -> {
                String[] parts = param.split(":", 2);
                int dow = Integer.parseInt(parts[0]), hour = Integer.parseInt(parts[1]);
                if (dow < 1 || dow > 7 || hour < 0 || hour > 23) throw new IllegalArgumentException("Unknown day or hour");
                yield m(key, param, "logins", "Sign-ins on " + DayOfWeek.of(dow).getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH) + "s at " + String.format("%02d:00", hour),
                    "t.success AND " + LOGIN_AT + " >= ? AND " + LOGIN_AT + " < ? AND EXTRACT(ISODOW FROM " + LOGIN_AT + ") = ? AND EXTRACT(HOUR FROM " + LOGIN_AT + ") = ?",
                    a(rf, rt, dow, hour), LOGIN_AT);
            }
            case "g.device" -> {
                if (!Set.of("mobile", "laptop").contains(param)) throw new IllegalArgumentException("Unknown device");
                yield m(key, param, "logins", ("mobile".equals(param) ? "Mobile" : "Laptop") + " sign-ins (selected dates)",
                    "t.success AND " + LOGIN_AT + " >= ? AND " + LOGIN_AT + " < ? AND " + ("mobile".equals(param) ? "" : "NOT ") + MOBILE_DEVICE, a(rf, rt), LOGIN_AT);
            }
            case "t.sent" -> m(key, param, "telegram", "Telegram posts sent (selected dates)", "t.channel = 'TELEGRAM' AND t.status = 'SENT' AND " + T_CREATED + " >= ? AND " + T_CREATED + " < ?", a(rf, rt), T_CREATED);
            case "t.failed" -> m(key, param, "telegram", "Telegram posts failed (selected dates)", "t.channel = 'TELEGRAM' AND t.status = 'FAILED' AND " + T_CREATED + " >= ? AND " + T_CREATED + " < ?", a(rf, rt), T_CREATED);
            case "t.all" -> m(key, param, "telegram", "Telegram posts (selected dates)", "t.channel = 'TELEGRAM' AND " + T_CREATED + " >= ? AND " + T_CREATED + " < ?", a(rf, rt), T_CREATED);
            case "t.inst_status" -> {
                String[] parts = param.split(":", 2);
                if (parts.length != 2 || !Set.of("SENT", "FAILED").contains(parts[1])) throw new IllegalArgumentException("Unknown status");
                Metric base = instParam(key, parts[0], "telegram", "Telegram posts " + parts[1].toLowerCase(), "t.institute_id",
                    "t.channel = 'TELEGRAM' AND t.status = ? AND " + T_CREATED + " >= ? AND " + T_CREATED + " < ?", a(parts[1], rf, rt));
                yield m(key, param, base.base(), base.label(), base.cond(), base.args(), T_CREATED);
            }
            case "t.inst" -> instParam(key, param, "telegram", "Telegram posts", "t.institute_id", "t.channel = 'TELEGRAM' AND " + T_CREATED + " >= ? AND " + T_CREATED + " < ?", a(rf, rt));
            // ── Enquiries and distributors ──
            case "e.all" -> m(key, param, "enquiries", "Enquiries (selected dates)", T_CREATED + " >= ? AND " + T_CREATED + " < ?", a(rf, rt), T_CREATED);
            case "e.new" -> m(key, param, "enquiries", "New enquiries (selected dates)", "lower(COALESCE(t.status,'new')) = 'new' AND " + T_CREATED + " >= ? AND " + T_CREATED + " < ?", a(rf, rt), T_CREATED);
            case "e.converted" -> m(key, param, "enquiries", "Converted enquiries (selected dates)", "t.converted_at IS NOT NULL AND " + T_CREATED + " >= ? AND " + T_CREATED + " < ?", a(rf, rt), T_CREATED);
            case "d.referrals" -> m(key, param, "referrals", "Referred users", "t.referrer_user_id = ?", a(Long.parseLong(param)), "insight_ts(t.referred_at)");
            case "d.sales" -> m(key, param, "commissions", "Sales", "t.agent_user_id = ?", a(Long.parseLong(param)), T_CREATED);
            // ── Demo bookings ──
            case "dm.all" -> m(key, param, "demos", "Demo bookings (selected dates)", DM_CREATED + " >= ? AND " + DM_CREATED + " < ?", a(rf, rt), DM_CREATED);
            case "dm.status" -> {
                if (!DEMO_STATUSES.contains(param)) throw new IllegalArgumentException("Unknown status");
                yield m(key, param, "demos", "Demos: " + label(param) + " (selected dates)", "t.status = ? AND " + DM_CREATED + " >= ? AND " + DM_CREATED + " < ?", a(param, rf, rt), DM_CREATED);
            }
            case "dm.upcoming" -> m(key, param, "demos", "Demos in the next 7 days", "t.status IN ('REQUESTED','CONFIRMED') AND t.slot_at >= ? AND t.slot_at < ?",
                a(now, now.plusDays(7)), "t.slot_at");
            case "dm.mode" -> {
                if (!Set.of("ONLINE", "IN_PERSON").contains(param)) throw new IllegalArgumentException("Unknown mode");
                yield m(key, param, "demos", "Demos: " + ("ONLINE".equals(param) ? "Online" : "In person") + " (selected dates)", "t.mode = ? AND " + DM_CREATED + " >= ? AND " + DM_CREATED + " < ?", a(param, rf, rt), DM_CREATED);
            }
            case "dm.assigned" -> {
                if (param.isEmpty() || "none".equals(param))
                    yield m(key, "none", "demos", "Demos not assigned (selected dates)", "t.assigned_to IS NULL AND " + DM_CREATED + " >= ? AND " + DM_CREATED + " < ?", a(rf, rt), DM_CREATED);
                yield m(key, param, "demos", "Demos assigned to employee " + param + " (selected dates)", "t.assigned_to = ? AND " + DM_CREATED + " >= ? AND " + DM_CREATED + " < ?",
                    a(Long.parseLong(param), rf, rt), DM_CREATED);
            }
            case "dm.day" -> {
                LocalDate d = LocalDate.parse(param);
                yield m(key, param, "demos", "Demos booked on " + d, DM_CREATED + " >= ? AND " + DM_CREATED + " < ?", a(d.atStartOfDay(), d.plusDays(1).atStartOfDay()), DM_CREATED);
            }
            case "dm.converted" -> m(key, param, "demos", "Demos followed by a registration (selected dates)", DM_CONVERTED + " AND " + DM_CREATED + " >= ? AND " + DM_CREATED + " < ?", a(rf, rt), DM_CREATED);
            case "dm_unconfirmed" -> m(key, param, "demos", rl(key), "t.status = 'REQUESTED' AND " + DM_CREATED + " < ?", a(now.minusDays(days(key, 1))), DM_CREATED);
            default -> throw new IllegalArgumentException("Unknown number: " + key);
        };
    }

    private Metric instParam(String key, String param, String base, String what, String col, String cond, List<Object> args) {
        if (param.isEmpty() || "none".equals(param))
            return m(key, "none", base, what + ": platform (no institute)", col + " IS NULL AND " + cond, args, null);
        List<Object> all = a(Long.parseLong(param));
        all.addAll(args);
        return m(key, param, base, what + ": institute " + param, col + " = ? AND " + cond, all, null);
    }

    /** Start of the day {@code n} weekdays before today, so a weekend never reads as a late feed. */
    LocalDateTime workingDaysBack(int n) {
        LocalDate d = now.toLocalDate();
        for (int i = 0; i < n; ) { d = d.minusDays(1); if (d.getDayOfWeek().getValue() <= 5) i++; }
        return d.atStartOfDay();
    }

    private java.time.OffsetDateTime nowTz() { return now.atZone(java.time.ZoneId.of("Asia/Kolkata")).toOffsetDateTime(); }

    private String rl(String key) {
        Rule r = rules.get(key);
        return r == null ? key : r.label();
    }

    record Cat(String label, String cond) {}

    static Cat cat(String c) {
        List<String> roles = CATEGORIES.get(c);
        if (roles == null) throw new IllegalArgumentException("Unknown category");
        return new Cat(catLabel(c), "u.role_code IN ('" + String.join("','", roles) + "')");
    }

    public static String catLabel(String c) {
        return switch (c) {
            case "RETAIL" -> "Retail"; case "DISTRIBUTOR" -> "Distributor"; case "INSTITUTE" -> "Institute";
            case "INSTITUTE_ADMIN" -> "Institute Admins"; case "FACILITATOR" -> "Facilitators"; case "STUDENT" -> "Students";
            case "EMPLOYEE" -> "Employees"; case "SUPER_ADMIN" -> "Super Admins"; default -> c;
        };
    }

    public static String label(String s) {
        if (s == null || s.isEmpty()) return "";
        String t = s.replace('_', ' ').toLowerCase();
        return Character.toUpperCase(t.charAt(0)) + t.substring(1);
    }

    // ── The SQL every count and list shares ─────────────────────────────────────

    /** FROM clause of the metric's base. */
    public String from(Metric mt) { return BASES.get(mt.base()).from(); }

    /** WHERE clause (without the word) and its arguments, appended to {@code args}: scope, page filters, then the metric. */
    public String where(Metric mt, List<Object> args) {
        Base b = BASES.get(mt.base());
        List<String> parts = new ArrayList<>();
        if ("setting".equals(b.name())) args.add(instituteLagDays);   // the derived table's own placeholder comes first
        if (b.platformOnly() && !scope.platform()) parts.add("FALSE");
        // Demos: an Employee sees only the demos assigned to them; Admins and the Super Admin see all.
        if ("demos".equals(b.name()) && "STAFF".equals(scope.role())) { parts.add("t.assigned_to = ?"); args.add(scope.viewerId()); }
        if (b.userJoin()) {
            parts.add(scope.users(args));
        } else if (b.instituteRows()) {
            parts.add(scope.instituteRows(b.instituteCol(), args));
        } else if (b.instituteCol() != null) {
            parts.add(scope.institutes(b.instituteCol(), args));
            if (!scope.platform() && !scope.allInstitutes() && scope.instituteIds().isEmpty()) parts.add("FALSE");
        }
        // Page filters: institute and category wherever there is an institute or a user; status and the
        // past date on users only. Risks and support counts are "now"; their own dates are in the condition.
        if (f.institute() != null && b.instituteCol() != null) { parts.add(b.instituteCol() + " = ?"); args.add(f.institute()); }
        if (f.category() != null && !f.category().isEmpty() && b.userJoin()) parts.add(cat(f.category()).cond());
        if ("users".equals(b.name())) {
            if (f.status() != null && !f.status().isEmpty()) {
                if (!STATUSES.contains(f.status())) throw new IllegalArgumentException("Unknown status");
                parts.add(ST + " = ?"); args.add(f.status());
            }
            if (f.asOf() != null) {
                LocalDateTime end = f.asOf().plusDays(1).atStartOfDay();
                parts.add("(" + CREATED + " IS NULL OR " + CREATED + " < ?) AND (u.deleted_at IS NULL OR u.deleted_at >= ?)");
                args.add(end); args.add(end);
            }
        }
        parts.add("(" + mt.cond() + ")");
        args.addAll(mt.args());
        return String.join(" AND ", parts);
    }

    /** Columns of a list, with the sort and search columns it accepts. */
    public static Base base(String name) { return BASES.get(name); }

    public Map<String, Rule> rules() { return rules; }
}
