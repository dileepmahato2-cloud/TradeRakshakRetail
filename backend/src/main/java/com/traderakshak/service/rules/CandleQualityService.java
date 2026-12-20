package com.traderakshak.service.rules;

import com.traderakshak.entity.User;
import com.traderakshak.service.AuditLog;
import com.traderakshak.util.DateUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The Scanner's Data quality panel (Super Admin): checks the stored candles of one timeframe over recent days for
 * missing candles, duplicates, times that disagree or sit off the candle grid, zero or negative prices, highs
 * under lows, volume spikes, and price jumps that look like a split or bonus. It reads only; it never changes a
 * candle. Results are kept for ten minutes because a check over many stocks reads many rows.
 *
 * Every query is parameterised; the only text put into SQL is fixed here (the segment rule and the column
 * expressions), never anything a person typed.
 */
@Service
@RequiredArgsConstructor
public class CandleQualityService {

    static final int EXAMPLES = 20;
    static final long KEEP_MS = 10 * 60_000L;
    /** A volume more than this many times the average of the 20 candles before it is a spike. */
    static final double SPIKE = 10.0;
    /** A close this far from the one before it (as a fraction) is a possible split or bonus. */
    static final double JUMP = 0.30;

    private final JdbcTemplate jdbc;
    private final TimeframeRegistryService registry;
    private final AuditLog audit;
    private final Map<String, Map<String, Object>> cache = new ConcurrentHashMap<>();

    private static final String SEGMENT_RULE = "(CASE WHEN UPPER(COALESCE(instrument_type,'')) LIKE 'FUT%' THEN 'FUTURES' "
        + "WHEN UPPER(COALESCE(exchange_segment,'')) LIKE '%\\_EQ' ESCAPE '\\' OR COALESCE(exchange_segment,'') = '' THEN 'CASH' END)";
    private static final String TS = "(CASE WHEN candle_time ~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}[T ][0-9]{2}:[0-9]{2}' "
        + "THEN replace(left(candle_time, 19), 'T', ' ')::timestamp END)";

    /** The rows of one stored timeframe since a date, as a CTE named c. Parameters: mode, minutes, segment, since. */
    private static final String BASE = "WITH c AS (SELECT UPPER(COALESCE(symbol,'')) AS sym, broker_name AS broker, trade_date AS d, " + TS + " AS ts, "
        + "open AS o, high AS h, low AS l, close AS cl, volume AS v FROM broker_market_candles "
        + "WHERE UPPER(COALESCE(candle_mode,'')) = ? AND COALESCE(NULLIF(interval_key, 0), interval_minutes, 0) = ? "
        + "AND " + SEGMENT_RULE + " = ? AND trade_date >= ?) ";

    public record Check(String key, String label, String help, long count, List<Map<String, Object>> examples) {
        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", key); m.put("label", label); m.put("help", help); m.put("count", count);
            m.put("status", count == 0 ? "ok" : "warn");
            m.put("examples", examples);
            return m;
        }
    }

    /** Longest look-back allowed: daily data a year; intraday 60 days (1-minute data is about 375 candles a stock a day). */
    static int maxDays(String code) { return "1D".equals(code) ? 366 : 60; }
    static int defaultDays(String code) { return "1D".equals(code) ? 365 : 30; }

    /** Candles a full session holds for a width: 375 minutes from 09:15 to 15:30, a short last candle counted. */
    static int perSession(int minutes) { return minutes <= 0 ? 1 : (375 + minutes - 1) / minutes; }

    /** "1:2 split" style reading of a close-to-close ratio, or null when it is no usual ratio. */
    static String ratioName(double ratio) {
        double[][] known = { {0.5, 2}, {1.0 / 3, 3}, {0.25, 4}, {0.2, 5}, {0.1, 10}, {2.0 / 3, 1.5} };
        for (double[] k : known)
            if (Math.abs(ratio - k[0]) <= 0.03) return k[1] == 1.5 ? "about 2:3 (a 1:2 bonus?)" : "about 1:" + (int) k[1] + " (a split or bonus?)";
        return null;
    }

    public Map<String, Object> check(User u, String segment, String code, Integer daysAsked, boolean fresh) {
        RuleLimits.requireSuper(u);
        String seg = "FUTURES".equalsIgnoreCase(segment) ? "FUTURES" : "CASH";
        TimeframeRegistryService.Entry e = registry.find(seg, code).orElseThrow(() -> new IllegalArgumentException("Unknown timeframe " + code + "."));
        if (!e.hasData()) throw new IllegalArgumentException("No " + e.label() + " candles are stored.");
        if (!"STORED".equals(e.kind()))
            throw new IllegalArgumentException(e.label() + " is built from " + TimeframeRegistryService.dataName(e.sourceCode())
                + " candles. Check those instead: built candles are only as good as the stored ones.");
        int days = daysAsked == null ? defaultDays(code) : daysAsked;
        if (days < 1 || days > maxDays(code)) throw new IllegalArgumentException("Choose 1 to " + maxDays(code) + " days.");
        String key = seg + "|" + code + "|" + days;
        Map<String, Object> kept = cache.get(key);
        if (!fresh && kept != null && System.currentTimeMillis() - (long) kept.get("_at") < KEEP_MS) {
            Map<String, Object> out = new LinkedHashMap<>(kept);
            out.remove("_at");
            out.put("cached", true);
            return out;
        }

        boolean daily = "1D".equals(code);
        String mode = daily ? "DAILY" : "INTRADAY";
        int minutes = daily ? 0 : e.lengthMinutes();
        String since = LocalDate.now(DateUtil.IST).minusDays(days).toString();
        Object[] p = { mode, minutes, seg, since };

        Map<String, Object> size = jdbc.queryForMap(BASE + "SELECT COUNT(*) AS rows, COUNT(DISTINCT sym) AS stocks, MIN(d) AS first, MAX(d) AS last, "
            + "COUNT(*) FILTER (WHERE ts IS NULL) AS unreadable FROM c", p);
        List<Check> checks = new ArrayList<>();

        checks.add(run("missing", "Missing candles",
            daily ? "Trading days on which most stocks have a candle but this one does not, between its first and last candle in the range."
                  : "Trading days with fewer candles than a full session holds (" + perSession(minutes) + " for " + e.label() + "), for days most stocks traded.",
            daily
                ? BASE + ", days AS (SELECT d FROM c GROUP BY d HAVING COUNT(DISTINCT sym) * 2 >= (SELECT COUNT(DISTINCT sym) FROM c)), "
                    + "span AS (SELECT sym, MIN(d) AS a, MAX(d) AS b FROM c GROUP BY sym), "
                    + "gaps AS (SELECT s.sym, dd.d FROM span s JOIN days dd ON dd.d BETWEEN s.a AND s.b "
                    + "WHERE NOT EXISTS (SELECT 1 FROM c WHERE c.sym = s.sym AND c.d = dd.d)) "
                    + "SELECT (SELECT COUNT(*) FROM gaps) AS n, sym AS symbol, MIN(d) AS \"when\", COUNT(*) || ' day(s) missing, first ' || MIN(d) AS detail "
                    + "FROM gaps GROUP BY sym ORDER BY COUNT(*) DESC, sym LIMIT " + EXAMPLES
                : BASE + ", days AS (SELECT d FROM c GROUP BY d HAVING COUNT(DISTINCT sym) * 2 >= (SELECT COUNT(DISTINCT sym) FROM c)), "
                    + "per AS (SELECT c.sym, c.d, COUNT(DISTINCT c.ts) AS k FROM c JOIN days USING (d) GROUP BY c.sym, c.d HAVING COUNT(DISTINCT c.ts) < ?) "
                    + "SELECT (SELECT COUNT(*) FROM per) AS n, sym AS symbol, d AS \"when\", k || ' of ' || ? || ' candles' AS detail "
                    + "FROM per ORDER BY d DESC, sym LIMIT " + EXAMPLES,
            daily ? p : with(p, perSession(minutes), perSession(minutes))));

        checks.add(run("duplicates", "Duplicates",
            "The same stock and candle time stored more than once (for example by two brokers). The Scanner keeps one, but the table holds a second copy.",
            BASE + ", dup AS (SELECT sym, ts, COUNT(*) AS k, string_agg(DISTINCT broker, ', ') AS brokers FROM c WHERE ts IS NOT NULL GROUP BY sym, ts HAVING COUNT(*) > 1) "
                + "SELECT (SELECT COUNT(*) FROM dup) AS n, sym AS symbol, ts::text AS \"when\", k || ' copies (' || COALESCE(brokers, '?') || ')' AS detail FROM dup ORDER BY ts DESC LIMIT " + EXAMPLES,
            p));

        checks.add(run("times", "Times out of place",
            daily ? "Daily candles whose time is not 00:00, or whose trade date is not the date of their time, or whose time cannot be read."
                  : "Candles whose time is not on the " + e.label() + " grid from 09:15, falls outside 09:15–15:30, disagrees with the trade date, or cannot be read. "
                    + "(Candles are read sorted by time, so stored order itself cannot be wrong.)",
            daily
                ? BASE + ", bad AS (SELECT * FROM c WHERE ts IS NULL OR ts::time <> '00:00' OR ts::date::text <> d) "
                    + "SELECT (SELECT COUNT(*) FROM bad) AS n, sym AS symbol, d AS \"when\", COALESCE(ts::text, 'time cannot be read') AS detail FROM bad ORDER BY d DESC LIMIT " + EXAMPLES
                : BASE + ", bad AS (SELECT * FROM c WHERE ts IS NULL OR ts::date::text <> d OR ts::time < '09:15' OR ts::time >= '15:30' "
                    + "OR ((EXTRACT(HOUR FROM ts) * 60 + EXTRACT(MINUTE FROM ts) - 555)::int % ?) <> 0) "
                    + "SELECT (SELECT COUNT(*) FROM bad) AS n, sym AS symbol, COALESCE(ts::text, d) AS \"when\", "
                    + "CASE WHEN ts IS NULL THEN 'time cannot be read' WHEN ts::date::text <> d THEN 'trade date ' || d ELSE 'off the grid' END AS detail "
                    + "FROM bad ORDER BY \"when\" DESC LIMIT " + EXAMPLES,
            daily ? p : with(p, Math.max(1, minutes))));

        checks.add(run("prices", "Zero or negative prices",
            "Open, high, low or close missing, zero or below zero.",
            BASE + ", bad AS (SELECT * FROM c WHERE o IS NULL OR h IS NULL OR l IS NULL OR cl IS NULL OR o <= 0 OR h <= 0 OR l <= 0 OR cl <= 0) "
                + "SELECT (SELECT COUNT(*) FROM bad) AS n, sym AS symbol, COALESCE(ts::text, d) AS \"when\", "
                + "'O ' || COALESCE(o::text, '–') || ' H ' || COALESCE(h::text, '–') || ' L ' || COALESCE(l::text, '–') || ' C ' || COALESCE(cl::text, '–') AS detail "
                + "FROM bad ORDER BY \"when\" DESC LIMIT " + EXAMPLES,
            p));

        checks.add(run("ohlc", "High and low do not fit",
            "The high is under the low, or the open or close is outside the high–low range.",
            BASE + ", bad AS (SELECT * FROM c WHERE h > 0 AND l > 0 AND (h < l OR GREATEST(o, cl) > h * 1.0001 OR LEAST(o, cl) < l * 0.9999)) "
                + "SELECT (SELECT COUNT(*) FROM bad) AS n, sym AS symbol, COALESCE(ts::text, d) AS \"when\", "
                + "'O ' || o || ' H ' || h || ' L ' || l || ' C ' || cl AS detail FROM bad ORDER BY \"when\" DESC LIMIT " + EXAMPLES,
            p));

        checks.add(run("volume", "Volume spikes and bad volume",
            "Volume below zero, or more than " + (int) SPIKE + " times the average of the 20 candles before it. A spike can be real (results day); check it against the exchange.",
            BASE + ", w AS (SELECT sym, ts, d, v, AVG(v) OVER (PARTITION BY sym ORDER BY ts ROWS BETWEEN 20 PRECEDING AND 1 PRECEDING) AS a, "
                + "COUNT(*) OVER (PARTITION BY sym ORDER BY ts ROWS BETWEEN 20 PRECEDING AND 1 PRECEDING) AS k FROM c WHERE ts IS NOT NULL), "
                + "bad AS (SELECT * FROM w WHERE v < 0 OR (k >= 20 AND a > 0 AND v > a * " + SPIKE + ")) "
                + "SELECT (SELECT COUNT(*) FROM bad) AS n, sym AS symbol, ts::text AS \"when\", "
                + "CASE WHEN v < 0 THEN 'volume ' || v ELSE round((v / a)::numeric, 1) || ' times the 20-candle average' END AS detail "
                + "FROM bad ORDER BY ts DESC LIMIT " + EXAMPLES,
            p));

        List<Map<String, Object>> jumpRows = new ArrayList<>();
        Check jumps = run("splits", "Possible split or bonus",
            "The close moved more than " + (int) (JUMP * 100) + "% from the candle before. A ratio near 1:2, 1:5 or 1:10 usually means a split or bonus "
                + "that the stored prices were not adjusted for; indicators then read a false drop.",
            BASE + ", w AS (SELECT sym, ts, cl, LAG(cl) OVER (PARTITION BY sym ORDER BY ts) AS pc FROM c WHERE ts IS NOT NULL AND cl > 0), "
                + "bad AS (SELECT * FROM w WHERE pc > 0 AND ABS(cl / pc - 1) > " + JUMP + ") "
                + "SELECT (SELECT COUNT(*) FROM bad) AS n, sym AS symbol, ts::text AS \"when\", (cl / pc)::float8 AS ratio, "
                + "pc || ' → ' || cl AS detail FROM bad ORDER BY ts DESC LIMIT " + EXAMPLES,
            p);
        for (Map<String, Object> x : jumps.examples()) {
            Map<String, Object> y = new LinkedHashMap<>(x);
            Object r = y.remove("ratio");
            String name = r instanceof Number n ? ratioName(n.doubleValue()) : null;
            if (name != null) y.put("detail", y.get("detail") + " · " + name);
            jumpRows.add(y);
        }
        checks.add(new Check(jumps.key(), jumps.label(), jumps.help(), jumps.count(), jumpRows));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("segment", seg);
        out.put("timeframe", code);
        out.put("label", e.label());
        out.put("days", days);
        out.put("max_days", maxDays(code));
        out.put("since", since);
        out.put("rows", size.get("rows"));
        out.put("stocks", size.get("stocks"));
        out.put("first", size.get("first"));
        out.put("last", size.get("last"));
        out.put("checks", checks.stream().map(Check::toMap).toList());
        out.put("problems", checks.stream().mapToLong(Check::count).sum());
        out.put("checked_at", LocalDateTime.now(DateUtil.IST).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")));
        out.put("note", "Read only: nothing is changed. Holidays are taken from the days most stocks traded, so a market holiday is never counted as missing.");
        Map<String, Object> keep = new LinkedHashMap<>(out);
        keep.put("_at", System.currentTimeMillis());
        cache.put(key, keep);
        audit.record(u, "RULE_DATA_QUALITY_RUN", "broker_market_candles", null, seg + " " + code, null,
            Map.of("days", days, "rows", String.valueOf(size.get("rows")), "problems", out.get("problems")));
        out.put("cached", false);
        return out;
    }

    private static Object[] with(Object[] p, Object... more) {
        Object[] out = Arrays.copyOf(p, p.length + more.length);
        System.arraycopy(more, 0, out, p.length, more.length);
        return out;
    }

    /** One check: the first column of every row is the total; the rest are up to 20 examples. */
    private Check run(String key, String label, String help, String sql, Object[] p) {
        List<Map<String, Object>> rows = jdbc.queryForList(sql, p);
        long n = rows.isEmpty() ? 0 : ((Number) rows.get(0).get("n")).longValue();
        List<Map<String, Object>> ex = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("symbol", r.get("symbol"));
            m.put("when", r.get("when") == null ? null : String.valueOf(r.get("when")));
            m.put("detail", r.get("detail"));
            if (r.containsKey("ratio")) m.put("ratio", r.get("ratio"));
            ex.add(m);
        }
        return new Check(key, label, help, n, ex);
    }
}
