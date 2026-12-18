package com.traderakshak.service;

import com.traderakshak.entity.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * The one place that knows the price cut-off (design v5, 15.4 and 21.6; SEBI circular of 8 May 2026).
 *
 * <p>Two scopes, decided here from the account and never from the browser:
 * <ul>
 *   <li>INSTITUTE: any login with an institute (Institute Admin, Facilitator, Student, or any other
 *       login whose institution is not the platform). Prices end at least 30 days before today, and
 *       no live price is served anywhere.</li>
 *   <li>PLATFORM: Retail, Super Admin, platform staff, back-end jobs, Data Hub. Live (lag 0).</li>
 * </ul>
 * Screens ask {@link #cutoffFor(User)} and never compute a date of their own. Every institute-scope
 * read of market data is written to data_use_log with {@link #recordRead}.
 *
 * <p>Still open: arriving on an institute white-label site should also mean institute scope; white
 * label does not exist yet, so only the account decides.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class DataLagService {

    public static final String KEY_INSTITUTE = "data.lag_days.institute";
    public static final String KEY_PLATFORM = "data.lag_days.platform";
    /** The SEBI floor. No setting, row or request can take institute scope below it. */
    public static final int INSTITUTE_MIN_DAYS = 30;
    public static final int MAX_DAYS = 365;
    /** institution_id of the platform itself (V82: retail logins carry 1). */
    public static final long PLATFORM_INSTITUTION_ID = 1L;

    private static final Set<String> INSTITUTE_ROLES = Set.of("INSTITUTE", "FACILITATOR", "STUDENT");
    private static final Set<String> PLATFORM_ADMIN_ROLES = Set.of("SUPER_ADMIN", "ADMIN");

    public enum Scope { INSTITUTE, PLATFORM }

    /** DELAYED for any lag above zero; LIVE in session hours and CLOSE outside them for lag 0. */
    public enum Mode { DELAYED, LIVE, CLOSE }

    /**
     * @param cutOff today minus the lag; prices dated after it are not served to this scope
     * @param asOf   the last trading day on or before the cut-off (for lag 0: the day the latest prices belong to)
     */
    public record Cutoff(Scope scope, int lagDays, LocalDate today, LocalDate cutOff, LocalDate asOf, Mode mode) {
        public boolean live() { return mode == Mode.LIVE; }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("scope", scope.name());
            m.put("lag_days", lagDays);
            m.put("today", today.toString());
            m.put("cut_off", cutOff.toString());
            m.put("as_of", asOf == null ? null : asOf.toString());
            m.put("mode", mode.name());
            return m;
        }
    }

    private final AppConfigService config;
    private final MarketCalendarService calendar;
    private final JdbcTemplate jdbc;

    // ── Scope ────────────────────────────────────────────────────────────────

    public static Scope scopeOf(User u) {
        if (u == null) return Scope.INSTITUTE;            // unknown caller: the stricter answer
        return scopeOf(roleOf(u), u.getInstitutionId());
    }

    /** The same rule from the stored columns, for work that has a user id but no User (the position monitor). */
    public static Scope scopeOf(String roleCode, Long institutionId) {
        String role = roleCode == null ? "" : roleCode;
        if (INSTITUTE_ROLES.contains(role)) return Scope.INSTITUTE;
        if (PLATFORM_ADMIN_ROLES.contains(role)) return Scope.PLATFORM;
        return institutionId != null && institutionId != PLATFORM_INSTITUTION_ID ? Scope.INSTITUTE : Scope.PLATFORM;
    }

    /** role_code is a generated column; an entity built in memory has none, so derive it the same way V82 does. */
    private static String roleOf(User u) {
        if (u.getRoleCode() != null && !u.getRoleCode().isBlank()) return u.getRoleCode();
        String t = User.normalizeRole(u.getUserType() != null && !u.getUserType().isBlank() ? u.getUserType() : u.getRole());
        return switch (t) {
            case "super_admin" -> "SUPER_ADMIN";
            case "platform_admin", "admin" -> "ADMIN";
            case "institution_admin" -> "INSTITUTE";
            case "trainer" -> "FACILITATOR";
            case "distributor" -> "DISTRIBUTOR";
            default -> "";
        };
    }

    // ── Settings ─────────────────────────────────────────────────────────────

    public int instituteLagDays() {
        return Math.min(MAX_DAYS, Math.max(INSTITUTE_MIN_DAYS, config.getInt(KEY_INSTITUTE, INSTITUTE_MIN_DAYS)));
    }

    public int platformLagDays() {
        return Math.min(MAX_DAYS, Math.max(0, config.getInt(KEY_PLATFORM, 0)));
    }

    public int lagDays(Scope scope) {
        return scope == Scope.INSTITUTE ? instituteLagDays() : platformLagDays();
    }

    public Map<String, Object> settings() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("institute_lag_days", instituteLagDays());
        m.put("platform_lag_days", platformLagDays());
        m.put("institute_min_days", INSTITUTE_MIN_DAYS);
        m.put("max_days", MAX_DAYS);
        return m;
    }

    /**
     * Super Admin only, and only the platform value (design 21.5). The institute value is locked: any
     * request that names one is refused, a value below 30 with the SEBI reason. Written to config_audit_log.
     */
    public Map<String, Object> update(User actor, Integer instituteDays, Integer platformDays, String reason, String ip) {
        if (actor == null || !actor.isSuperAdmin()) throw new AccessDeniedException("Only a Super Admin can change the data lag.");
        if (instituteDays != null && instituteDays < INSTITUTE_MIN_DAYS)
            throw new IllegalArgumentException("Institute lag cannot be below " + INSTITUTE_MIN_DAYS + " days (SEBI circular of 8 May 2026).");
        if (instituteDays != null)
            throw new IllegalArgumentException("The institute lag is locked at " + instituteLagDays() + " days and cannot be changed here.");
        if (platformDays == null) throw new IllegalArgumentException("Give platformLagDays.");
        if (platformDays < 0 || platformDays > MAX_DAYS)
            throw new IllegalArgumentException("Platform lag must be 0 to " + MAX_DAYS + " days.");
        if (reason == null || reason.trim().length() < 5)
            throw new IllegalArgumentException("Give a reason of at least 5 characters; it is kept in the audit log.");
        String why = reason.trim();
        config.updateLockedSetting(KEY_PLATFORM, String.valueOf(platformDays), actor, why, ip);
        return settings();
    }

    // ── Cut-off ──────────────────────────────────────────────────────────────

    public Cutoff cutoffFor(User u) {
        return cutoff(scopeOf(u));
    }

    public Cutoff cutoff(Scope scope) {
        ZonedDateTime now = ZonedDateTime.now(com.traderakshak.util.DateUtil.IST);
        boolean sessionOpen = calendar.status(now) == MarketCalendarService.MarketStatus.OPEN;
        boolean pastOpen = !now.toLocalTime().isBefore(java.time.LocalTime.of(9, 15));
        return compute(scope, lagDays(scope), now.toLocalDate(), sessionOpen, pastOpen, calendar::isTradingDay);
    }

    /**
     * Pure rule, so it can be tested without a clock or a database.
     *
     * @param sessionOpen the exchange is in session right now
     * @param pastOpen    the time of day is at or after the 09:15 open (today's prices exist if today trades)
     */
    static Cutoff compute(Scope scope, int lagDays, LocalDate today, boolean sessionOpen, boolean pastOpen,
                          Predicate<LocalDate> tradingDay) {
        // SEBI (8 May 2026, FAQ 8) bars price data "of the preceding thirty days". Prices on the cut-off day are
        // served, so with a lag it is one day further back: every price shown is more than 30 days old.
        LocalDate cutOff = lagDays > 0 ? today.minusDays(lagDays + 1L) : today;
        LocalDate asOf;
        Mode mode;
        if (lagDays > 0) {
            asOf = lastTradingDayOnOrBefore(cutOff, tradingDay);
            mode = Mode.DELAYED;
        } else {
            boolean todayHasPrices = tradingDay.test(today) && pastOpen;
            asOf = todayHasPrices ? today : lastTradingDayOnOrBefore(today.minusDays(1), tradingDay);
            mode = sessionOpen ? Mode.LIVE : Mode.CLOSE;
        }
        return new Cutoff(scope, lagDays, today, cutOff, asOf, mode);
    }

    static LocalDate lastTradingDayOnOrBefore(LocalDate day, Predicate<LocalDate> tradingDay) {
        LocalDate d = day;
        for (int i = 0; i < 30; i++, d = d.minusDays(1)) if (tradingDay.test(d)) return d;
        return day;   // no trading day in a month: the calendar is wrong; do not walk further back
    }

    // ── The lagged view ──────────────────────────────────────────────────────

    /** How far back a close is still taken as the price on the cut-off day. Older than this: no price. */
    static final int CLOSE_LOOKBACK_DAYS = 60;

    /**
     * The view for one request: null for platform scope (live), otherwise the institute cut-off and the
     * delayed-close reader. Decided from the account only.
     */
    public DataView.Lagged laggedView(User u) {
        if (scopeOf(u) != Scope.INSTITUTE) return null;
        return new DataView.Lagged(cutoffFor(u), this::closesOnOrBefore);
    }

    /**
     * The last daily close on or before {@code day} per symbol, from the one master candle table
     * (broker_market_candles, DAILY rows; served by idx_bmc_daily_usym_date). Keys are the upper-cased
     * symbols as given. A symbol with no close in the {@value #CLOSE_LOOKBACK_DAYS} days before is absent.
     */
    public Map<String, DataView.Close> closesOnOrBefore(java.util.Collection<String> symbols, LocalDate day) {
        Map<String, DataView.Close> out = new java.util.HashMap<>();
        if (symbols == null || symbols.isEmpty() || day == null || jdbc == null) return out;
        List<String> keys = symbols.stream().filter(java.util.Objects::nonNull)
            .map(x -> x.trim().toUpperCase(java.util.Locale.ROOT)).filter(x -> !x.isEmpty()).distinct().toList();
        for (int from = 0; from < keys.size(); from += 500) {
            List<String> part = keys.subList(from, Math.min(keys.size(), from + 500));
            List<Object> args = new java.util.ArrayList<>(part);
            args.add(day.minusDays(CLOSE_LOOKBACK_DAYS).toString());
            args.add(day.toString());
            try {
                jdbc.query(LAGGED_CLOSE_SQL.replace("{in}", String.join(",", java.util.Collections.nCopies(part.size(), "?"))),
                    rs -> { out.put(rs.getString(1), new DataView.Close(rs.getDouble(2), rs.getString(3))); },
                    args.toArray());
            } catch (Exception e) {
                log.warn("Delayed close read failed for {} symbols on {}: {}", part.size(), day, e.getMessage());
            }
        }
        return out;
    }

    /** Placeholders only; {in} becomes one ? per symbol. */
    static final String LAGGED_CLOSE_SQL =
        "SELECT DISTINCT ON (UPPER(COALESCE(symbol,''))) UPPER(COALESCE(symbol,'')), close, trade_date "
      + "FROM broker_market_candles WHERE UPPER(COALESCE(candle_mode,'')) = 'DAILY' "
      + "AND UPPER(COALESCE(symbol,'')) IN ({in}) AND trade_date >= ? AND trade_date <= ? AND close > 0 "
      + "ORDER BY UPPER(COALESCE(symbol,'')), trade_date DESC";

    /** Which of these user ids are institute scope, from the stored role_code and institution_id. */
    public Set<Long> instituteUserIds(java.util.Collection<Long> ids) {
        Set<Long> out = new java.util.HashSet<>();
        if (ids == null || ids.isEmpty() || jdbc == null) return out;
        List<Long> list = ids.stream().filter(java.util.Objects::nonNull).distinct().toList();
        if (list.isEmpty()) return out;
        jdbc.query("SELECT id, role_code, institution_id FROM users WHERE id IN ("
                + String.join(",", java.util.Collections.nCopies(list.size(), "?")) + ")",
            rs -> {
                long inst = rs.getLong(3);
                Long instId = rs.wasNull() ? null : inst;
                if (scopeOf(rs.getString(2), instId) == Scope.INSTITUTE) out.add(rs.getLong(1));
            }, list.toArray());
        return out;
    }

    // ── Change history (config_audit_log, written by AppConfigService.updateLockedSetting) ──

    /** Newest first. Empty when the audit table is not there yet (it is made at startup, after Flyway). */
    public List<Map<String, Object>> history(int limit) {
        if (jdbc == null) return List.of();
        try {
            return jdbc.queryForList(
                "SELECT setting_key, old_value, new_value, changed_by_name, reason, created_at FROM config_audit_log "
              + "WHERE setting_key IN (?, ?) ORDER BY created_at DESC, id DESC LIMIT ?",
                KEY_INSTITUTE, KEY_PLATFORM, Math.max(1, Math.min(limit, 500)));
        } catch (Exception e) {
            log.warn("Data lag history unavailable: {}", e.getMessage());
            return List.of();
        }
    }

    /** Institute-scope reads logged between two IST dates, inclusive. */
    public long useLogCount(LocalDate from, LocalDate to) {
        if (jdbc == null) return 0;
        try {
            Long n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM data_use_log WHERE read_at >= (?::date)::timestamp AT TIME ZONE 'Asia/Kolkata' "
              + "AND read_at < ((?::date) + 1)::timestamp AT TIME ZONE 'Asia/Kolkata'", Long.class, from.toString(), to.toString());
            return n == null ? 0 : n;
        } catch (Exception e) {
            return 0;
        }
    }

    // ── Guards and the data-use log ──────────────────────────────────────────

    /** For live prices (ticker, stream, quotes, option chain, live charts): refused to institute scope. */
    public static void requireLive(User u) {
        if (scopeOf(u) == Scope.INSTITUTE)
            throw new AccessDeniedException("Live prices are not available to institute logins (SEBI 30-day rule).");
    }

    /** Writes one row for an institute-scope read of market data; platform reads are not logged. Never fails the read. */
    public void recordRead(User u, String screen, Cutoff c) {
        if (u == null || c == null || c.scope() != Scope.INSTITUTE) return;
        try {
            jdbc.update("INSERT INTO data_use_log (user_id, institution_id, role_code, screen, lag_days, cut_off) VALUES (?, ?, ?, ?, ?, ?)",
                u.getId(), u.getInstitutionId(), roleOf(u), screen == null ? "unknown" : screen, c.lagDays(), java.sql.Date.valueOf(c.cutOff()));
        } catch (Exception e) {
            log.warn("data_use_log write failed for user {} on {}: {}", u.getId(), screen, e.getMessage());
        }
    }

    /** Rows read between two IST dates, inclusive, oldest first, for the CSV export. */
    public List<Map<String, Object>> useLog(LocalDate from, LocalDate to) {
        return jdbc.queryForList(
            "SELECT l.id, l.read_at AT TIME ZONE 'Asia/Kolkata' AS read_at_ist, l.user_id, u.tr_user_id, l.institution_id, "
            + "l.role_code, l.screen, l.lag_days, l.cut_off "
            + "FROM data_use_log l LEFT JOIN users u ON u.id = l.user_id "
            + "WHERE l.read_at >= (?::date)::timestamp AT TIME ZONE 'Asia/Kolkata' "
            + "AND l.read_at < ((?::date) + 1)::timestamp AT TIME ZONE 'Asia/Kolkata' ORDER BY l.read_at, l.id",
            from.toString(), to.toString());
    }
}
