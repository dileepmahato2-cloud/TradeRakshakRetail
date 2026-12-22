package com.traderakshak.service.platform;

import com.traderakshak.entity.User;
import com.traderakshak.service.AuditLog;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * Which markets and segments this platform works in (tables exchange and market_segment, V134).
 *
 * <p>This replaces two hard-coded Java constants - the segment list and the "futures scans are not
 * ready" flag - with rows a Super Admin can change. It is configuration ONLY: nothing here decides
 * what a scan means or how a candle is judged, so changing a row can switch a market on or off but
 * can never change an answer the engine gives.
 *
 * <p>The rows are read often and change rarely, so they are cached until something writes to them.
 * A disabled market is never hidden - it is returned with the reason it cannot be used, because a
 * screen that silently omits a market leaves the user with no way to know why.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PlatformConfigService {

    /** Used when the tables cannot be read, so a database that is mid-migration still serves scans. */
    private static final List<String> FALLBACK_SEGMENTS = List.of("CASH", "FUTURES");

    private final JdbcTemplate jdbc;
    private final AuditLog audit;

    private volatile List<Map<String, Object>> exchangeCache;
    private volatile List<Map<String, Object>> segmentCache;

    /** One market. */
    public record Exchange(String code, String name, String country, String currency, String timezone,
                           boolean enabled, String note) {}

    /** One segment of one market. */
    public record Segment(String exchange, String code, String label, boolean enabled, boolean scansReady,
                          boolean supportsFno, String sessionOpen, String sessionClose, String note) {}

    // ------------------------------------------------------------------ reads

    public List<Map<String, Object>> exchanges() {
        List<Map<String, Object>> c = exchangeCache;
        if (c != null) return c;
        try {
            c = jdbc.queryForList("SELECT code, name, country, currency, timezone, is_enabled, note, sort_order"
                + " FROM exchange ORDER BY sort_order, code");
        } catch (Exception e) {
            log.warn("exchange table not readable ({}); the platform falls back to NSE only", e.getMessage());
            c = List.of(Map.of("code", "NSE", "name", "National Stock Exchange of India", "is_enabled", true));
        }
        exchangeCache = c;
        return c;
    }

    public List<Map<String, Object>> segments() {
        List<Map<String, Object>> c = segmentCache;
        if (c != null) return c;
        try {
            c = jdbc.queryForList("SELECT exchange_code, code, label, is_enabled, scans_ready, supports_fno,"
                + " session_open, session_close, note, sort_order FROM market_segment ORDER BY sort_order, code");
        } catch (Exception e) {
            log.warn("market_segment table not readable ({}); the platform falls back to the built-in list", e.getMessage());
            List<Map<String, Object>> f = new ArrayList<>();
            for (String s : FALLBACK_SEGMENTS) {
                f.add(new LinkedHashMap<>(Map.of("exchange_code", "NSE", "code", s, "label", s.toLowerCase(),
                    "is_enabled", true, "scans_ready", "CASH".equals(s), "supports_fno", !"CASH".equals(s))));
            }
            c = f;
        }
        segmentCache = c;
        return c;
    }

    /** The segments of enabled markets, in order. What the Scanner may offer at all. */
    public List<Segment> enabledSegments() {
        Set<String> live = new HashSet<>();
        for (Map<String, Object> x : exchanges()) if (truth(x.get("is_enabled"))) live.add(str(x.get("code")));
        List<Segment> out = new ArrayList<>();
        for (Map<String, Object> s : segments()) {
            String ex = str(s.get("exchange_code"));
            if (!live.contains(ex) || !truth(s.get("is_enabled"))) continue;
            out.add(new Segment(ex, str(s.get("code")), str(s.get("label")), true,
                truth(s.get("scans_ready")), truth(s.get("supports_fno")),
                str(s.get("session_open")), str(s.get("session_close")), str(s.get("note"))));
        }
        if (out.isEmpty()) {
            // Never leave the Scanner with nothing to run in because a row was switched off by mistake.
            log.warn("no market segment is enabled; falling back to NSE cash so scans keep working");
            out.add(new Segment("NSE", "CASH", "cash", true, true, false, "09:15", "15:30", null));
        }
        return out;
    }

    /** The segment codes a scan may be saved or run with. */
    public List<String> segmentCodes() {
        return enabledSegments().stream().map(Segment::code).distinct().toList();
    }

    /** Whether a scan can actually be RUN in this segment, and why not when it cannot. */
    public Optional<String> whyNotRunnable(String code) {
        for (Segment s : enabledSegments()) {
            if (!s.code().equalsIgnoreCase(code)) continue;
            if (s.scansReady()) return Optional.empty();
            return Optional.of(s.note() != null && !s.note().isBlank() ? s.note()
                : "Scans are not available in this segment yet.");
        }
        return Optional.of("That segment is not offered on this platform.");
    }

    // ------------------------------------------------------------------ writes

    /** Switch a market on or off. Super Admin only; the caller checks that. */
    public void setExchangeEnabled(User actor, String code, boolean enabled, String note) {
        int n = jdbc.update("UPDATE exchange SET is_enabled = ?, note = COALESCE(?, note),"
            + " updated_at = now(), updated_by = ? WHERE code = ?",
            enabled, note, actor == null ? null : actor.getEmail(), code);
        if (n == 0) throw new IllegalArgumentException("No such exchange: " + code);
        invalidate();
        audit.record(actor, enabled ? "EXCHANGE_ENABLED" : "EXCHANGE_DISABLED", "exchange", null, code, null,
            Map.of("code", code, "enabled", enabled));
    }

    /** Switch a segment on or off, or mark whether scans can run in it. Super Admin only. */
    public void setSegment(User actor, String exchange, String code, Boolean enabled, Boolean scansReady, String note) {
        setSegment(actor, exchange, code, enabled, scansReady, note, null);
    }

    /**
     * As above, with the reason the person gave (kept in the audit log).
     *
     * <p>Switching a segment ON is refused unless it has a market-cap file reader, a validation source and a
     * passed test run: a segment that cannot be checked must not start producing figures. Switching off is
     * always allowed. Both the System Settings switch and PATCH /api/segments come through here, so there is
     * one rule for one setting.
     */
    public void setSegment(User actor, String exchange, String code, Boolean enabled, Boolean scansReady, String note, String reason) {
        if (Boolean.TRUE.equals(enabled)) {
            List<Map<String, Object>> cur = jdbc.queryForList("SELECT is_enabled, mcap_reader, mcap_validation_source, mcap_test_passed_at"
                + " FROM market_segment WHERE exchange_code = ? AND code = ?", exchange, code);
            if (cur.isEmpty()) throw new IllegalArgumentException("No such segment: " + exchange + " " + code);
            Map<String, Object> c = cur.get(0);
            if (!truth(c.get("is_enabled"))) {
                List<String> missing = new ArrayList<>();
                if (c.get("mcap_reader") == null) missing.add("no file reader");
                if (c.get("mcap_validation_source") == null) missing.add("no validation source");
                if (c.get("mcap_test_passed_at") == null) missing.add("no passed test run");
                if (!missing.isEmpty())
                    throw new com.traderakshak.exception.TradeRakshakException("E401", exchange + " " + code + " cannot be switched on: it has "
                        + String.join(", ", missing) + ". Nothing was changed.");
            }
        }
        int n = jdbc.update("UPDATE market_segment SET is_enabled = COALESCE(?, is_enabled),"
            + " scans_ready = COALESCE(?, scans_ready), note = COALESCE(?, note),"
            + " updated_at = now(), updated_by = ? WHERE exchange_code = ? AND code = ?",
            enabled, scansReady, note, actor == null ? null : actor.getEmail(), exchange, code);
        if (n == 0) throw new IllegalArgumentException("No such segment: " + exchange + " " + code);
        invalidate();
        audit.record(actor, "MARKET_SEGMENT_CHANGED", "market_segment", null, exchange + " " + code, null,
            Map.of("exchange", exchange, "code", code, "enabled", String.valueOf(enabled),
                   "scans_ready", String.valueOf(scansReady), "reason", reason == null ? "" : reason));
    }

    public void invalidate() {
        exchangeCache = null;
        segmentCache = null;
    }

    // ------------------------------------------------------------------ helpers

    private static boolean truth(Object o) {
        return o instanceof Boolean b ? b : o instanceof Number n ? n.intValue() != 0 : Boolean.parseBoolean(str(o));
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
