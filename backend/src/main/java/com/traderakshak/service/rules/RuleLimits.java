package com.traderakshak.service.rules;

import com.traderakshak.entity.User;
import com.traderakshak.security.AccessGuard;
import com.traderakshak.security.PermissionService;
import com.traderakshak.service.AuditLog;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What each role may do with rules and the Scanner. The Super Admin sets them (rule_role_limits, V126 and V130);
 * a role with no row gets the smallest set. Time and memory limits of one calculation are fixed here and are the
 * same for everyone. The server checks these on every scan, backtest, marker and alert, not only the screen.
 */
@Service
@RequiredArgsConstructor
public class RuleLimits {

    /** Per calculation: candles read, milliseconds allowed, groups inside groups. */
    public static final int MAX_CANDLES = 30000, MAX_MILLIS = 4000, MAX_DEPTH = 3;
    public static final List<String> SEGMENTS = List.of("CASH", "FUTURES");
    static final Limits FALLBACK = new Limits("?", 10, 5, 3, 200, 10, 2, null, null, 30, 365);

    private static final String COLUMNS = "role_code, max_rules, max_clauses, max_active_markers, max_stocks_per_scan, min_seconds_between_scans, "
        + "max_scan_alerts, allowed_timeframes, allowed_segments, backtest_days_intraday, backtest_days_daily";

    private final JdbcTemplate jdbc;
    private final AuditLog audit;
    /** When each person last ran a scan, for the run-frequency limit (this server only; a restart forgets it). */
    private final Map<Long, Long> lastScan = new ConcurrentHashMap<>();

    /**
     * @param allowedTimeframes null = every timeframe with data
     * @param allowedSegments   null = both segments
     */
    public record Limits(String role, int maxRules, int maxClauses, int maxActiveMarkers, int maxStocks, int minSecondsBetweenScans,
                         int maxScanAlerts, Set<String> allowedTimeframes, Set<String> allowedSegments, int backtestDaysIntraday, int backtestDaysDaily) {

        /** The V126 limits only, with the Scanner limits at their widest (tests and old callers). */
        public Limits(String role, int maxRules, int maxClauses, int maxActiveMarkers) {
            this(role, maxRules, maxClauses, maxActiveMarkers, 500, 0, maxActiveMarkers, null, null, 60, 1096);
        }

        public boolean timeframeAllowed(String code) { return allowedTimeframes == null || allowedTimeframes.contains(code); }
        public boolean segmentAllowed(String seg) { return allowedSegments == null || allowedSegments.contains(seg); }
        public int backtestDays(boolean intraday) { return intraday ? backtestDaysIntraday : backtestDaysDaily; }

        /** What the engine is told. */
        public Map<String, Object> engine() {
            return Map.of("maxClauses", maxClauses, "maxDepth", MAX_DEPTH, "maxCandles", MAX_CANDLES, "maxMillis", MAX_MILLIS);
        }
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("role", role);
            m.put("max_rules", maxRules);
            m.put("max_clauses", maxClauses);
            m.put("max_active_markers", maxActiveMarkers);
            m.put("max_candles", MAX_CANDLES);
            m.put("max_depth", MAX_DEPTH);
            m.put("max_stocks_per_scan", maxStocks);
            m.put("min_seconds_between_scans", minSecondsBetweenScans);
            m.put("max_scan_alerts", maxScanAlerts);
            m.put("allowed_timeframes", allowedTimeframes == null ? null : new ArrayList<>(allowedTimeframes));
            m.put("allowed_segments", allowedSegments == null ? null : new ArrayList<>(allowedSegments));
            m.put("backtest_days_intraday", backtestDaysIntraday);
            m.put("backtest_days_daily", backtestDaysDaily);
            return m;
        }
    }

    private static final RowMapper<Limits> ROW = (r, i) -> new Limits(r.getString(1), r.getInt(2), r.getInt(3), r.getInt(4), r.getInt(5), r.getInt(6),
        r.getInt(7), csv(r.getString(8)), csv(r.getString(9)), r.getInt(10), r.getInt(11));

    static Set<String> csv(String s) {
        if (s == null || s.isBlank()) return null;
        Set<String> out = new LinkedHashSet<>();
        for (String x : s.split(",")) if (!x.isBlank()) out.add(x.trim());
        return out.isEmpty() ? null : Collections.unmodifiableSet(out);
    }

    public Limits of(User u) { return ofRole(PermissionService.roleOf(u)); }

    public Limits ofRole(String role) {
        return jdbc.query("SELECT " + COLUMNS + " FROM rule_role_limits WHERE role_code = ?", ROW, role).stream().findFirst()
            .orElse(new Limits(role, FALLBACK.maxRules, FALLBACK.maxClauses, FALLBACK.maxActiveMarkers, FALLBACK.maxStocks, FALLBACK.minSecondsBetweenScans,
                FALLBACK.maxScanAlerts, null, null, FALLBACK.backtestDaysIntraday, FALLBACK.backtestDaysDaily));
    }

    /**
     * The run-frequency limit: refuses a person's scan that comes sooner than their role allows after the last one,
     * then remembers this one. Alerts are timed by their schedule and do not pass through here.
     */
    public void takeScanTurn(User u, Limits lim) {
        if (lim.minSecondsBetweenScans() <= 0) return;
        long now = System.currentTimeMillis();
        long[] wait = {0};
        lastScan.compute(u.getId(), (k, last) -> {
            long due = last == null ? 0 : last + lim.minSecondsBetweenScans() * 1000L;
            if (now < due) { wait[0] = (due - now + 999) / 1000; return last; }
            return now;
        });
        if (wait[0] > 0) throw new IllegalArgumentException("Your role allows one scan every " + lim.minSecondsBetweenScans()
            + " seconds. Try again in " + wait[0] + " second" + (wait[0] == 1 ? "" : "s") + ".");
    }

    // ── Super Admin ──────────────────────────────────────────────────────────

    public List<Map<String, Object>> all(User u) {
        requireSuper(u);
        return jdbc.query("SELECT " + COLUMNS + " FROM rule_role_limits ORDER BY role_code", ROW).stream().map(Limits::toMap).toList();
    }

    /** Saves one role's limits. Fields left out keep their stored value; a new role starts from the smallest set. */
    public List<Map<String, Object>> set(User u, String role, Map<String, Object> body) {
        requireSuper(u);
        if (role == null || !role.matches("[A-Z_]{2,30}")) throw new IllegalArgumentException("Unknown role.");
        Limits cur = ofRole(role);
        Map<String, Object> b = body == null ? Map.of() : body;
        int rules = number(b, "max_rules", 0, 500, cur.maxRules()), clauses = number(b, "max_clauses", 1, 40, cur.maxClauses());
        int markers = number(b, "max_active_markers", 0, 20, cur.maxActiveMarkers()), stocks = number(b, "max_stocks_per_scan", 1, 2000, cur.maxStocks());
        int gap = number(b, "min_seconds_between_scans", 0, 3600, cur.minSecondsBetweenScans()), alerts = number(b, "max_scan_alerts", 0, 50, cur.maxScanAlerts());
        int btIntra = number(b, "backtest_days_intraday", 1, 60, cur.backtestDaysIntraday()), btDaily = number(b, "backtest_days_daily", 1, 1096, cur.backtestDaysDaily());
        String tfs = b.containsKey("allowed_timeframes") ? timeframes(b.get("allowed_timeframes")) : join(cur.allowedTimeframes());
        String segs = b.containsKey("allowed_segments") ? segments(b.get("allowed_segments")) : join(cur.allowedSegments());
        jdbc.update("INSERT INTO rule_role_limits (" + COLUMNS + ", updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now()) "
            + "ON CONFLICT (role_code) DO UPDATE SET max_rules = EXCLUDED.max_rules, max_clauses = EXCLUDED.max_clauses, "
            + "max_active_markers = EXCLUDED.max_active_markers, max_stocks_per_scan = EXCLUDED.max_stocks_per_scan, "
            + "min_seconds_between_scans = EXCLUDED.min_seconds_between_scans, max_scan_alerts = EXCLUDED.max_scan_alerts, "
            + "allowed_timeframes = EXCLUDED.allowed_timeframes, allowed_segments = EXCLUDED.allowed_segments, "
            + "backtest_days_intraday = EXCLUDED.backtest_days_intraday, backtest_days_daily = EXCLUDED.backtest_days_daily, updated_at = now()",
            role, rules, clauses, markers, stocks, gap, alerts, tfs, segs, btIntra, btDaily);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("max_rules", rules); d.put("max_clauses", clauses); d.put("max_active_markers", markers); d.put("max_stocks_per_scan", stocks);
        d.put("min_seconds_between_scans", gap); d.put("max_scan_alerts", alerts); d.put("allowed_timeframes", tfs == null ? "all" : tfs);
        d.put("allowed_segments", segs == null ? "both" : segs); d.put("backtest_days_intraday", btIntra); d.put("backtest_days_daily", btDaily);
        audit.record(u, "RULE_LIMITS_SET", "rule_role_limits", null, role, null, d);
        return all(u);
    }

    /** A list of timeframe codes (array or comma text); empty or "all" means every timeframe with data. */
    static String timeframes(Object v) {
        List<String> codes = list(v);
        if (codes.isEmpty() || (codes.size() == 1 && "all".equalsIgnoreCase(codes.get(0)))) return null;
        Set<String> out = new LinkedHashSet<>();
        for (String c : codes) {
            if (!RuleEngine.knownTimeframe(c)) throw new IllegalArgumentException("\"" + c + "\" is not a timeframe the platform knows.");
            out.add(c);
        }
        if (out.size() > 40) throw new IllegalArgumentException("At most 40 timeframes can be listed.");
        return String.join(",", out);
    }

    /** CASH, FUTURES or both; empty means both. */
    static String segments(Object v) {
        Set<String> out = new TreeSet<>();
        for (String s : list(v)) {
            String x = s.toUpperCase(Locale.ROOT);
            if (!SEGMENTS.contains(x)) throw new IllegalArgumentException("A segment is CASH or FUTURES.");
            out.add(x);
        }
        return out.isEmpty() || out.size() == SEGMENTS.size() ? null : String.join(",", out);
    }

    private static List<String> list(Object v) {
        List<String> out = new ArrayList<>();
        if (v == null) return out;
        if (v instanceof Collection<?> c) { for (Object o : c) if (o != null && !String.valueOf(o).isBlank()) out.add(String.valueOf(o).trim()); }
        else for (String s : String.valueOf(v).split(",")) if (!s.isBlank()) out.add(s.trim());
        return out;
    }

    private static String join(Set<String> s) { return s == null ? null : String.join(",", s); }

    private static int number(Map<String, Object> body, String key, int min, int max, int keep) {
        if (!body.containsKey(key)) return keep;
        Object v = body.get(key);
        try {
            int n = Integer.parseInt(String.valueOf(v).trim());
            if (n < min || n > max) throw new NumberFormatException();
            return n;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(key.replace('_', ' ') + " must be a whole number from " + min + " to " + max + ".");
        }
    }

    static void requireSuper(User u) {
        if (!"SUPER_ADMIN".equals(PermissionService.roleOf(u))) throw AccessGuard.denied();
    }
}
