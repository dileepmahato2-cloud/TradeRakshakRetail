package com.traderakshak.service.rules;

import com.traderakshak.entity.User;
import com.traderakshak.service.AuditLog;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The timeframe registry (table timeframe_registry, V128): every timeframe per segment, measured from the
 * stored candles rather than listed in code. A width found in broker_market_candles becomes a STORED row;
 * a DERIVED row (weekly and monthly, built from daily) has data when its source has. When real candles
 * of a derived width are loaded later, the row turns STORED: real data wins.
 *
 * <p>Measured at startup, every morning, and when Super Admin presses "Refresh timeframes". Measuring
 * never switches a row back on that Super Admin switched off.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TimeframeRegistryService {

    public static final List<String> SEGMENTS = List.of("CASH", "FUTURES");
    private static final Pattern CODE = Pattern.compile("^(\\d{1,4})([mh])$");
    /** Widths offered when they can be built from a stored smaller width (a whole number of its candles). */
    static final int[] BUILT_WIDTHS = {3, 5, 10, 15, 30, 60, 75, 120, 180, 240};

    private final JdbcTemplate jdbc;
    private final AuditLog audit;
    private final RuleLimits limits;
    private final AtomicBoolean measuring = new AtomicBoolean(false);

    /** One row of the registry. */
    public record Entry(String segment, String code, String label, int lengthMinutes, String kind, String sourceCode,
                        String firstCandle, String lastCandle, int stocks, long candles, boolean hasData, boolean enabled,
                        String checkedAt) {
        /** Offered to people: data behind it and not switched off. */
        public boolean usable() { return hasData && enabled; }

        public Map<String, Object> toMap(boolean admin) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("segment", segment); m.put("code", code); m.put("label", label); m.put("length_minutes", lengthMinutes);
            m.put("kind", kind); m.put("source", sourceCode); m.put("first", firstCandle); m.put("last", lastCandle);
            m.put("stocks", stocks); m.put("has_data", hasData); m.put("usable", usable());
            if (admin) { m.put("candles", candles); m.put("enabled", enabled); m.put("checked_at", checkedAt); }
            if (!hasData) m.put("note", "No data loaded yet");
            else if (!enabled) m.put("note", "Switched off by Super Admin");
            return m;
        }
    }

    // ------------------------------------------------------------------ reading

    /** Every row of a segment, shortest first. */
    public List<Entry> all(String segment) {
        return jdbc.query("SELECT segment, code, label, length_minutes, kind, source_code, first_candle, last_candle, stocks, candles, "
                + "has_data, enabled, to_char(checked_at AT TIME ZONE 'Asia/Kolkata', 'YYYY-MM-DD HH24:MI') FROM timeframe_registry "
                + "WHERE segment = ? ORDER BY length_minutes, code",
            (rs, i) -> new Entry(rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getString(5), rs.getString(6),
                rs.getString(7), rs.getString(8), rs.getInt(9), rs.getLong(10), rs.getBoolean(11), rs.getBoolean(12), rs.getString(13)),
            segment);
    }

    public Optional<Entry> find(String segment, String code) {
        return all(segment).stream().filter(e -> e.code().equals(code)).findFirst();
    }

    /**
     * What a login sees: rows with data, switched on, and allowed for the login's role (Scanner role limits);
     * Super Admin sees every row, the others marked.
     */
    public List<Map<String, Object>> forUser(User u, String segment) {
        boolean admin = u != null && u.isSuperAdmin();
        if (admin) return all(segment).stream().map(e -> e.toMap(true)).toList();
        RuleLimits.Limits lim = u == null ? null : limits.of(u);
        if (lim != null && !lim.segmentAllowed(segment)) return List.of();
        return all(segment).stream().filter(e -> e.usable() && (lim == null || lim.timeframeAllowed(e.code()))).map(e -> e.toMap(false)).toList();
    }

    // ------------------------------------------------------------------ measuring

    @EventListener(ApplicationReadyEvent.class)
    public void atStartup() {
        Thread t = new Thread(() -> {
            try { refresh(); } catch (Exception e) { log.warn("[Timeframes] Registry check at startup failed: {}", e.getMessage()); }
        }, "timeframe-registry-check");
        t.setDaemon(true);
        t.start();
    }

    /** Every morning before the market opens, so candles loaded overnight are offered without anyone pressing anything. */
    @Scheduled(cron = "0 30 7 * * *", zone = "Asia/Kolkata")
    public void daily() {
        try { refresh(); } catch (Exception e) { log.warn("[Timeframes] Daily registry check failed: {}", e.getMessage()); }
    }

    /** "Refresh timeframes" from the screen: Super Admin only, recorded in the audit log. */
    public Map<String, Object> refreshBy(User u) {
        if (u == null || !u.isSuperAdmin()) throw new SecurityException("Only Super Admin can refresh the timeframes.");
        Map<String, Object> r = refresh();
        audit.record(u, "TIMEFRAME_REGISTRY_REFRESH", "timeframe_registry", null, "Timeframes", null, r);
        return r;
    }

    /** Super Admin switches a timeframe on or off for the platform. */
    public void setEnabled(User u, String segment, String code, boolean on) {
        if (u == null || !u.isSuperAdmin()) throw new SecurityException("Only Super Admin can switch timeframes.");
        if (!SEGMENTS.contains(segment)) throw new IllegalArgumentException("Choose cash or futures.");
        int n = jdbc.update("UPDATE timeframe_registry SET enabled = ? WHERE segment = ? AND code = ?", on, segment, code);
        if (n == 0) throw new IllegalArgumentException("This timeframe is not in the list.");
        audit.record(u, on ? "TIMEFRAME_ENABLED" : "TIMEFRAME_DISABLED", "timeframe_registry", null, segment + " " + code, null,
            Map.of("segment", segment, "code", code));
    }

    /** Measures the stored candles and brings the registry up to date. One measurement at a time. */
    public synchronized Map<String, Object> refresh() {
        if (!measuring.compareAndSet(false, true)) return Map.of("skipped", true);
        try {
            List<Measured> found = measure();
            Set<String> stored = new HashSet<>();
            for (Measured m : found) {
                stored.add(m.segment() + "|" + m.code());
                // A width once derived becomes STORED when its own candles arrive; its source is then cleared.
                jdbc.update("INSERT INTO timeframe_registry (segment, code, label, length_minutes, kind, source_code, first_candle, last_candle, "
                        + "stocks, candles, has_data, checked_at) VALUES (?,?,?,?,'STORED',NULL,?,?,?,?,TRUE,now()) "
                        + "ON CONFLICT (segment, code) DO UPDATE SET kind = 'STORED', source_code = NULL, label = EXCLUDED.label, "
                        + "length_minutes = EXCLUDED.length_minutes, first_candle = EXCLUDED.first_candle, last_candle = EXCLUDED.last_candle, "
                        + "stocks = EXCLUDED.stocks, candles = EXCLUDED.candles, has_data = TRUE, checked_at = now()",
                    m.segment(), m.code(), label(m.code()), lengthMinutes(m.code()), m.first(), m.last(), m.stocks(), m.candles());
            }
            // Widths built from stored smaller ones: 15m and 30m from 5m, 2h from 1h, and daily from intraday when
            // no daily candles are stored. Real data wins: a stored width is never re-labelled as built.
            for (String seg : SEGMENTS) {
                for (Map.Entry<String, String> d : derivedWidths(found.stream().filter(m -> m.segment().equals(seg)).map(Measured::code).toList()).entrySet())
                    jdbc.update("INSERT INTO timeframe_registry (segment, code, label, length_minutes, kind, source_code, has_data, checked_at) "
                            + "VALUES (?,?,?,?,'DERIVED',?,FALSE,now()) ON CONFLICT (segment, code) DO UPDATE SET source_code = EXCLUDED.source_code "
                            + "WHERE timeframe_registry.kind = 'DERIVED'",
                        seg, d.getKey(), label(d.getKey()), lengthMinutes(d.getKey()), d.getValue());
            }
            int gone = 0;
            for (String seg : SEGMENTS) {
                Map<String, String> sources = new HashMap<>();
                for (Entry e : all(seg)) if ("DERIVED".equals(e.kind())) sources.put(e.code(), e.sourceCode());
                for (Entry e : all(seg)) {
                    if (stored.contains(seg + "|" + e.code())) continue;
                    if ("STORED".equals(e.kind())) {
                        // Its candles were removed: kept in the list (Super Admin still sees it) but without data.
                        jdbc.update("UPDATE timeframe_registry SET has_data = FALSE, stocks = 0, candles = 0, checked_at = now() "
                            + "WHERE segment = ? AND code = ?", seg, e.code());
                        gone++;
                        continue;
                    }
                    String root = root(e.code(), sources);
                    Optional<Measured> src = found.stream().filter(m -> m.segment().equals(seg) && m.code().equals(root)).findFirst();
                    if (src.isPresent()) {
                        Measured s = src.get();
                        jdbc.update("UPDATE timeframe_registry SET has_data = TRUE, first_candle = ?, last_candle = ?, stocks = ?, "
                            + "candles = 0, checked_at = now() WHERE segment = ? AND code = ?", s.first(), s.last(), s.stocks(), seg, e.code());
                    } else {
                        jdbc.update("UPDATE timeframe_registry SET has_data = FALSE, first_candle = NULL, last_candle = NULL, stocks = 0, "
                            + "candles = 0, checked_at = now() WHERE segment = ? AND code = ?", seg, e.code());
                    }
                }
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("stored", found.stream().map(m -> m.segment() + " " + m.code()).toList());
            out.put("no_longer_stored", gone);
            log.info("[Timeframes] Registry checked: stored {}.", out.get("stored"));
            return out;
        } finally {
            measuring.set(false);
        }
    }

    record Measured(String segment, String code, String first, String last, int stocks, long candles) {}

    /** Built width -> the stored width it is built from: the largest stored smaller width that divides it. */
    static Map<String, String> derivedWidths(List<String> storedCodes) {
        Set<String> stored = new HashSet<>(storedCodes);
        List<Integer> mins = storedCodes.stream().filter(c -> CODE.matcher(c).matches()).map(TimeframeRegistryService::lengthMinutes).sorted().toList();
        Map<String, String> out = new LinkedHashMap<>();
        for (int w : BUILT_WIDTHS) {
            String code = codeFor(w);
            if (stored.contains(code)) continue;
            mins.stream().filter(b -> b < w && w % b == 0).max(Integer::compare).ifPresent(b -> out.put(code, codeFor(b)));
        }
        if (!stored.contains("1D") && !mins.isEmpty()) out.put("1D", codeFor(mins.get(mins.size() - 1)));
        return out;
    }

    /** The stored width a built one comes from, following built-from-built (weekly from daily from hourly). */
    static String root(String code, Map<String, String> sources) {
        String c = code;
        for (int hop = 0; hop < 4 && sources.containsKey(c); hop++) c = sources.get(c);
        return c;
    }

    /** The stored width whose candles a scan reads for {@code code}: itself when stored, else where it is built from. */
    public String storedRoot(String segment, String code) {
        Map<String, String> sources = new HashMap<>();
        for (Entry e : all(segment)) if ("DERIVED".equals(e.kind())) sources.put(e.code(), e.sourceCode());
        return root(code, sources);
    }

    /** Widths present in broker_market_candles, per segment. Equity candles are CASH; futures contracts are FUTURES. */
    List<Measured> measure() {
        return jdbc.query(
            "SELECT CASE WHEN UPPER(COALESCE(instrument_type,'')) LIKE 'FUT%' THEN 'FUTURES' "
                + "WHEN UPPER(COALESCE(exchange_segment,'')) LIKE '%\\_EQ' ESCAPE '\\' OR COALESCE(exchange_segment,'') = '' THEN 'CASH' END AS seg, "
                + "UPPER(COALESCE(candle_mode,'')) AS mode, COALESCE(NULLIF(interval_key, 0), interval_minutes, 0) AS mins, "
                + "MIN(trade_date)::text, MAX(trade_date)::text, COUNT(DISTINCT symbol), COUNT(*) "
                + "FROM broker_market_candles WHERE UPPER(COALESCE(candle_mode,'')) IN ('DAILY', 'INTRADAY') "
                + "GROUP BY 1, 2, 3 HAVING COUNT(*) > 0",
            (rs, i) -> {
                String seg = rs.getString(1);
                String code = "DAILY".equals(rs.getString(2)) ? "1D" : codeFor(rs.getInt(3));
                return seg == null || code == null ? null
                    : new Measured(seg, code, rs.getString(4), rs.getString(5), rs.getInt(6), rs.getLong(7));
            }).stream().filter(Objects::nonNull).toList();
    }

    // ------------------------------------------------------------------ codes

    /** 1 → 1m, 5 → 5m, 60 → 1h, 120 → 2h. Null for a width that is not a whole number of minutes or hours. */
    static String codeFor(int minutes) {
        if (minutes <= 0 || minutes >= 1440) return null;
        return minutes % 60 == 0 ? (minutes / 60) + "h" : minutes + "m";
    }

    static int lengthMinutes(String code) {
        switch (code) {
            case "1D": return 1440;
            case "1W": return 10080;
            case "1M": return 43200;
            default:
                Matcher m = CODE.matcher(code);
                if (!m.matches()) throw new IllegalArgumentException("Unknown timeframe " + code);
                int n = Integer.parseInt(m.group(1));
                return "h".equals(m.group(2)) ? n * 60 : n;
        }
    }

    /**
     * The widths an alert may run on, narrowest first, as the Chart writes them.
     *
     * <p>Read from the registry, never listed in code: a width appears as soon as its candles are loaded and
     * disappears when they are not, so adding 5-minute data needs no change here (spec 3A a, e).
     */
    public List<String> alertTimeframes(String segment) { return alertTimeframes(all(segment)); }

    /** The same, from entries already read: the ordering and naming, with no database behind it. */
    static List<String> alertTimeframes(List<Entry> entries) {
        return usableNarrowestFirst(entries).map(e -> RuleScanService.chartTf(e.code())).toList();
    }

    private static java.util.stream.Stream<Entry> usableNarrowestFirst(List<Entry> entries) {
        return entries.stream().filter(Entry::usable).sorted(Comparator.comparingInt(e -> lengthMinutes(e.code())));
    }

    /** What to tell someone who picked a width that cannot carry an alert. */
    public String alertTimeframeProblem(String segment) { return alertTimeframeProblem(all(segment)); }

    static String alertTimeframeProblem(List<Entry> entries) {
        List<String> names = usableNarrowestFirst(entries).map(e -> dataName(e.code())).toList();
        return names.isEmpty() ? "No candles are loaded yet, so an alert cannot run."
            : "Alerts run on candles that are loaded: " + String.join(", ", names) + ".";
    }

    /** How a message names a timeframe's data: "5-minute", "1-hour", "daily". */
    static String dataName(String code) {
        switch (code) {
            case "1D": return "daily";
            case "1W": return "weekly";
            case "1M": return "monthly";
            default:
                Matcher m = CODE.matcher(code);
                if (!m.matches()) return code;
                return m.group(1) + ("h".equals(m.group(2)) ? "-hour" : "-minute");
        }
    }

    static String label(String code) {
        switch (code) {
            case "1D": return "Daily";
            case "1W": return "Weekly";
            case "1M": return "Monthly";
            default:
                Matcher m = CODE.matcher(code);
                if (!m.matches()) return code;
                int n = Integer.parseInt(m.group(1));
                return n + ("h".equals(m.group(2)) ? (n == 1 ? " hour" : " hours") : (n == 1 ? " minute" : " minutes"));
        }
    }
}
