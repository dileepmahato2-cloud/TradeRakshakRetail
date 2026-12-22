package com.traderakshak.service.rules;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.traderakshak.entity.User;
import com.traderakshak.repository.UserRepository;
import com.traderakshak.security.PermissionService;
import com.traderakshak.service.AuditLog;
import com.traderakshak.service.TelegramAlertService;
import com.traderakshak.service.chart.ChartAlertService;
import com.traderakshak.service.chart.ChartWords;
import com.traderakshak.service.qsw.QswMessages;
import com.traderakshak.service.qsw.QswScope;
import com.traderakshak.service.qsw.QswService;
import com.traderakshak.service.support.NotificationCenterService;
import com.traderakshak.util.DateUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.sql.Time;
import java.sql.Timestamp;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Alerts of saved scans ("Create Alert" in the Scanner).
 *
 * <p>An alert runs a saved scan for its owner, on the owner's list of stocks, with the prices the owner may see
 * (the data lag applies). A stock is reported when the scan became met on its newest closed candle (met there,
 * not met on the candle before). It reuses the Chart's alert tables: {@code chart_alert} (kind 'scan', ref_id
 * the saved scan) and {@code chart_alert_sent}, one row per alert, stock and candle, so a stock is reported once
 * per candle and timeframe and never twice; that row is also the trigger history.
 *
 * <p>When it runs:
 * <ul>
 *   <li>CANDLE: just after each closed candle of the scan's shortest timeframe, plus a short delay (default 20 s),
 *       in the 09:15 to 15:30 IST session. Never faster than the smallest timeframe there is data for, because the
 *       scan's shortest timeframe comes from the stored data. On daily candles: once an hour from the close until
 *       night and early next morning, since the day's candle is stored some time after the close.</li>
 *   <li>DAILY: once each weekday at a chosen time (IST).</li>
 * </ul>
 * Channels: the bell (which also sends email and SMS by each person's notification settings) and Telegram (the
 * owner's plan must allow it; routed to the institute's channel or the platform's). Every message starts with the
 * disclaimer. Saving, deleting, checking and every sent alert are audited.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ScanAlertService {

    public static final String POST_TYPE = "SCAN_ALERT";
    static final int DEFAULT_DELAY = 20;
    static final LocalTime OPEN = LocalTime.of(9, 15), CLOSE = LocalTime.of(15, 30);
    static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final RuleStrategyService strategies;
    private final RuleVisibility visibility;
    private final RuleScanService scans;
    private final RuleLimits limits;
    private final ChartAlertService chartAlerts;
    private final TelegramAlertService telegram;
    private final NotificationCenterService notices;
    private final QswService qsw;
    private final PermissionService permissions;
    private final UserRepository users;
    private final AuditLog audit;
    private final com.traderakshak.service.support.NotificationDeliveryService delivery;

    /** Mobile push: the platform has no push service (no app push provider is set up), so it cannot be chosen. */
    static final String PUSH_NOT_AVAILABLE = "Mobile push is not available yet: the platform has no push service set up.";

    /**
     * One scan alert. The last five fields came with the simplified Strategy Builder (V141); their defaults
     * (no name, NEW, no end date, no email, any hour) are what every alert did before.
     */
    record Alert(long id, long ownerId, long strategyId, String timeframe, boolean telegram, boolean bell, boolean active,
                 String universe, List<String> symbols, String schedule, LocalTime runAt, int delay,
                 Instant lastRun, String lastStatus,
                 String name, String notifyWhen, LocalDate activeUntil, boolean email, boolean marketHoursOnly) {}

    private List<Alert> alerts(String where, Object... args) {
        return jdbc.query("SELECT id, owner_id, ref_id, timeframe, telegram, notify, active, universe, symbols::text, schedule, run_at, "
                + "COALESCE(delay_seconds, 20), last_run_at, last_status, name, COALESCE(notify_when, 'NEW'), active_until, "
                + "COALESCE(email, FALSE), COALESCE(market_hours_only, FALSE) FROM chart_alert WHERE kind = 'scan' AND " + where + " ORDER BY id",
            (r, i) -> new Alert(r.getLong(1), r.getLong(2), r.getLong(3), r.getString(4), r.getBoolean(5), r.getBoolean(6), r.getBoolean(7),
                r.getString(8), symbols(r.getString(9)), r.getString(10), r.getTime(11) == null ? null : r.getTime(11).toLocalTime(), r.getInt(12),
                r.getTimestamp(13) == null ? null : r.getTimestamp(13).toInstant(), r.getString(14),
                r.getString(15), r.getString(16), r.getDate(17) == null ? null : r.getDate(17).toLocalDate(), r.getBoolean(18), r.getBoolean(19)), args);
    }

    private List<String> symbols(String json) {
        if (json == null) return List.of();
        try {
            List<String> out = new ArrayList<>();
            for (JsonNode n : mapper.readTree(json)) out.add(n.asText());
            return out;
        } catch (Exception e) { return List.of(); }
    }

    // ── Person ───────────────────────────────────────────────────────────────

    /** This login's alert on a saved scan it may see (or none), with what it needs to set one up. */
    public Map<String, Object> get(User u, long strategyId) {
        RuleStrategyService.Saved s = see(u, strategyId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("strategy_id", strategyId);
        out.put("strategy_name", s.name());
        out.put("can_alert", permissions.can(u, ConditionMarkerService.ALERT));
        Optional<Alert> a = alerts("ref_id = ? AND owner_id = ?", strategyId, u.getId()).stream().findFirst();
        out.put("alert", a.map(this::view).orElse(null));
        out.put("telegram_access", qsw.alertAccess(u.getId()));
        out.put("channel", chartAlerts.target(u.getId()).label());
        out.put("demo", telegram.demoMode());
        out.put("max_active", limits.of(u).maxScanAlerts());
        out.put("active_now", activeCount(u.getId()));
        out.put("note", "In-app alerts also send email and SMS by your notification settings. Email here sends one email per check, whatever those settings say.");
        out.put("email_ready", delivery.channelReady("EMAIL"));
        out.put("push", Map.of("available", false, "message", PUSH_NOT_AVAILABLE));
        return out;
    }

    /**
     * Creates or changes this login's alert on a saved scan. Body: universe, symbols, schedule (CANDLE or
     * DAILY), run_at (HH:mm, DAILY), delay_seconds (0 to 600), telegram, notify, active.
     */
    public Map<String, Object> save(User u, long strategyId, Map<String, Object> body) {
        if (!permissions.can(u, ConditionMarkerService.ALERT)) throw QswScope.notFound();
        RuleStrategyService.Saved s = see(u, strategyId);
        boolean tg = flag(body, "telegram", false), bell = flag(body, "notify", true), active = flag(body, "active", true);
        boolean email = flag(body, "email", false), marketHours = flag(body, "market_hours_only", false);
        if (flag(body, "push", false)) throw new IllegalArgumentException(PUSH_NOT_AVAILABLE);
        if (!tg && !bell && !email) throw new IllegalArgumentException("Choose at least one place to send it: In-app, Telegram or Email.");
        String alertName = text(body, "name", "");
        if (alertName.length() > 60) throw new IllegalArgumentException("An alert name has at most 60 characters.");
        if (!alertName.isEmpty() && !ChartWords.allowed(alertName)) throw new IllegalArgumentException("This word is not allowed. This platform is for education only.");
        String notifyWhen = text(body, "notify_when", "NEW").toUpperCase(Locale.ROOT);
        if (!List.of("NEW", "EVERY").contains(notifyWhen))
            throw new IllegalArgumentException("Choose when to be told: when a stock newly meets the scan, or on every candle it meets it.");
        LocalDate until = null;
        String untilText = text(body, "active_until", "");
        if (!untilText.isEmpty()) {
            try { until = LocalDate.parse(untilText); } catch (RuntimeException e) { throw new IllegalArgumentException("Choose the last day the alert runs (yyyy-MM-dd), or leave it empty."); }
            if (until.isBefore(DateUtil.todayDate())) throw new IllegalArgumentException("The last day the alert runs is already past.");
        }
        String schedule = text(body, "schedule", "CANDLE").toUpperCase(Locale.ROOT);
        if (!List.of("CANDLE", "DAILY").contains(schedule)) throw new IllegalArgumentException("Choose when the alert runs: after each candle, or once a day.");
        LocalTime runAt = null;
        if ("DAILY".equals(schedule)) {
            try { runAt = LocalTime.parse(text(body, "run_at", "")); }
            catch (RuntimeException e) { throw new IllegalArgumentException("Choose the time of day (HH:mm, IST)."); }
        }
        int delay = DEFAULT_DELAY;
        if (body != null && body.get("delay_seconds") != null) {
            try { delay = Integer.parseInt(String.valueOf(body.get("delay_seconds")).trim()); } catch (NumberFormatException e) { delay = -1; }
            if (delay < 0 || delay > 600) throw new IllegalArgumentException("The delay after a candle closes is 0 to 600 seconds.");
        }
        Map<String, Object> scanBody = scanBody(s.definition(), text(body, "universe", s.definition().path("universe").asText("NIFTY50")), body == null ? null : body.get("symbols"));
        RuleScanService.Prepared p = scans.prepare(u, scanBody);
        if (p.noData() != null) throw new IllegalArgumentException(String.valueOf(p.noData().get("message")));
        String never = neverRunsInMarketHours(marketHours, schedule, runAt, p.base());
        if (never != null) throw new IllegalArgumentException(never);
        Optional<Alert> old = alerts("ref_id = ? AND owner_id = ?", strategyId, u.getId()).stream().findFirst();
        if (active && (old.isEmpty() || !old.get().active) && activeCount(u.getId()) >= limits.of(u).maxScanAlerts())
            throw new IllegalArgumentException("Your role allows " + limits.of(u).maxScanAlerts() + " active scan alerts. Switch one off first.");
        String symbolsJson = "SINGLE".equals(p.universe()) ? toJson(p.symbols()) : null;
        Time runTime = runAt == null ? null : Time.valueOf(runAt);
        long id;
        if (old.isPresent()) {
            id = old.get().id;
            jdbc.update("UPDATE chart_alert SET timeframe = ?, telegram = ?, notify = ?, active = ?, universe = ?, symbols = CAST(? AS jsonb), schedule = ?, "
                + "run_at = ?, delay_seconds = ?, name = ?, notify_when = ?, active_until = ?, email = ?, market_hours_only = ? WHERE id = ?",
                p.base(), tg, bell, active, p.universe(), symbolsJson, schedule, runTime, delay,
                alertName.isEmpty() ? null : alertName, notifyWhen, until == null ? null : java.sql.Date.valueOf(until), email, marketHours, id);
        } else {
            Long newId = jdbc.queryForObject("INSERT INTO chart_alert (owner_id, institute_id, kind, ref_id, timeframe, active, telegram, notify, universe, symbols, "
                    + "schedule, run_at, delay_seconds, name, notify_when, active_until, email, market_hours_only) "
                    + "VALUES (?, ?, 'scan', ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id", Long.class,
                u.getId(), visibility.instituteOf(u.getId()), strategyId, p.base(), active, tg, bell, p.universe(), symbolsJson, schedule, runTime, delay,
                alertName.isEmpty() ? null : alertName, notifyWhen, until == null ? null : java.sql.Date.valueOf(until), email, marketHours);
            id = newId == null ? 0 : newId;
        }
        Map<String, Object> auditInfo = new LinkedHashMap<>();
        auditInfo.put("strategy_id", strategyId); auditInfo.put("schedule", schedule); auditInfo.put("timeframe", p.base());
        auditInfo.put("universe", p.universe()); auditInfo.put("telegram", tg); auditInfo.put("notify", bell); auditInfo.put("email", email);
        auditInfo.put("active", active); auditInfo.put("notify_when", notifyWhen); auditInfo.put("active_until", until == null ? "" : until.toString());
        auditInfo.put("market_hours_only", marketHours);
        audit.record(u, old.isPresent() ? "RULE_SCAN_ALERT_UPDATE" : "RULE_SCAN_ALERT_CREATE", "chart_alert", id, s.name(), null, auditInfo);
        return get(u, strategyId);
    }

    public Map<String, Object> delete(User u, long strategyId) {
        Alert a = own(u, strategyId);
        jdbc.update("DELETE FROM chart_alert WHERE id = ?", a.id);
        audit.record(u, "RULE_SCAN_ALERT_DELETE", "chart_alert", a.id, null, null, Map.of("strategy_id", strategyId));
        return get(u, strategyId);
    }

    /** Trigger history: each stock reported, newest first (at most 200), with where it went. */
    public Map<String, Object> history(User u, long strategyId) {
        Alert a = own(u, strategyId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("alert", view(a));
        out.put("rows", jdbc.queryForList("SELECT symbol, to_char(candle_at, 'YYYY-MM-DD HH24:MI') AS candle, "
            + "to_char(posted_at AT TIME ZONE 'Asia/Kolkata', 'YYYY-MM-DD HH24:MI') AS sent, status FROM chart_alert_sent "
            + "WHERE alert_id = ? ORDER BY posted_at DESC, symbol LIMIT 200", a.id));
        return out;
    }

    /** Runs the alert now and sends what is new, as the schedule would. */
    public Map<String, Object> checkNow(User u, long strategyId) {
        return run(own(u, strategyId), u, u);
    }

    private Alert own(User u, long strategyId) {
        see(u, strategyId);
        return alerts("ref_id = ? AND owner_id = ?", strategyId, u.getId()).stream().findFirst()
            .orElseThrow(() -> new IllegalArgumentException("Create an alert for this scan first."));
    }

    private RuleStrategyService.Saved see(User u, long strategyId) {
        RuleStrategyService.Saved s = strategies.byId(strategyId).orElseThrow(QswScope::notFound);
        visibility.requireSee(u, s.ownerId(), s.instituteId(), s.shared());
        return s;
    }

    private int activeCount(long ownerId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM chart_alert WHERE kind = 'scan' AND owner_id = ? AND active", Integer.class, ownerId);
        return n == null ? 0 : n;
    }

    private Map<String, Object> view(Alert a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", a.id);
        m.put("timeframe", a.timeframe);
        m.put("timeframe_label", TimeframeRegistryService.label(a.timeframe));
        m.put("universe", a.universe);
        m.put("symbols", a.symbols);
        m.put("schedule", a.schedule);
        m.put("run_at", a.runAt == null ? null : a.runAt.format(HM));
        m.put("delay_seconds", a.delay);
        m.put("telegram", a.telegram);
        m.put("notify", a.bell);
        m.put("active", a.active);
        m.put("name", a.name);
        m.put("notify_when", a.notifyWhen);
        m.put("active_until", a.activeUntil == null ? null : a.activeUntil.toString());
        m.put("email", a.email);
        m.put("market_hours_only", a.marketHoursOnly);
        m.put("when", whenText(a));
        m.put("last_run_at", a.lastRun == null ? null : LocalDateTime.ofInstant(a.lastRun, DateUtil.IST).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")));
        m.put("last_status", a.lastStatus);
        return m;
    }

    static String whenText(Alert a) {
        if ("DAILY".equals(a.schedule)) return "Each weekday at " + (a.runAt == null ? "?" : a.runAt.format(HM)) + " IST";
        int m = TimeframeRegistryService.lengthMinutes(a.timeframe);
        if (m >= 1440) return "Once an hour after the market closes, until the day's candles are in";
        return "After each " + TimeframeRegistryService.label(a.timeframe).toLowerCase(Locale.ROOT) + " candle closes, plus " + a.delay + " seconds";
    }

    // ── Schedule ─────────────────────────────────────────────────────────────

    @Scheduled(fixedDelayString = "PT1M", initialDelayString = "PT3M")
    public void tick() {
        LocalDateTime now = LocalDateTime.now(DateUtil.IST);
        for (Alert a : alerts("active")) {
            if (expired(a, now.toLocalDate())) {
                jdbc.update("UPDATE chart_alert SET active = FALSE, last_run_at = now(), last_status = ? WHERE id = ?",
                    "Switched off: it was set to run until " + a.activeUntil + ".", a.id);
                continue;
            }
            if (!due(a, now)) continue;
            try {
                User owner = users.findById(a.ownerId).orElse(null);
                if (owner == null || !permissions.can(owner, ConditionMarkerService.ALERT)) { status(a.id, "Not run: this login may no longer use alerts."); continue; }
                run(a, owner, null);
            } catch (RuleEngine.Busy e) {
                log.debug("Scan alert {} waits: the Scanner is busy", a.id);
            } catch (IllegalStateException | IllegalArgumentException e) {
                status(a.id, "Not run: " + e.getMessage());
            } catch (Exception e) {
                log.warn("Scan alert {} not checked: {}", a.id, e.getMessage());
                status(a.id, "Not run: an unexpected problem. It will try again.");
            }
        }
    }

    /**
     * Whether an alert should run at {@code now} (IST). A CANDLE alert runs once for each candle of its timeframe
     * that closed in today's session, {@code delay} seconds after the close; never between candles. Pure, for tests.
     */
    static boolean due(Alert a, LocalDateTime now) {
        if (expired(a, now.toLocalDate())) return false;
        LocalDateTime last = a.lastRun == null ? null : LocalDateTime.ofInstant(a.lastRun, DateUtil.IST);
        DayOfWeek d = now.getDayOfWeek();
        boolean weekday = d != DayOfWeek.SATURDAY && d != DayOfWeek.SUNDAY;
        // Market hours only: runs only on a weekday from 09:15 to 15:30 IST (the 15:30 close's check, which
        // waits the alert's delay, is still in).
        if (a.marketHoursOnly) {
            LocalTime t = now.toLocalTime();
            if (!weekday || t.isBefore(OPEN) || t.isAfter(CLOSE.plusSeconds(a.delay))) return false;
        }
        if ("DAILY".equals(a.schedule)) {
            if (!weekday || a.runAt == null) return false;
            LocalDateTime at = now.toLocalDate().atTime(a.runAt);
            return !now.isBefore(at) && (last == null || last.isBefore(at));
        }
        int m = TimeframeRegistryService.lengthMinutes(a.timeframe);
        if (m >= 1440) {
            LocalTime t = now.toLocalTime();
            boolean window = !t.isBefore(CLOSE.plusSeconds(a.delay)) || (t.isAfter(LocalTime.of(6, 0)) && t.isBefore(OPEN));
            return window && (last == null || !last.plusMinutes(59).isAfter(now));
        }
        if (!weekday) return false;
        LocalDateTime closed = lastClose(now.minusSeconds(a.delay), m);
        if (closed == null) return false;
        LocalDateTime dueAt = closed.plusSeconds(a.delay);
        return last == null || last.isBefore(dueAt);
    }

    /** Past its "active until" day (that day itself still runs). */
    static boolean expired(Alert a, LocalDate today) {
        return a.activeUntil != null && today.isAfter(a.activeUntil);
    }

    /**
     * Why an alert with "Market hours only" would never run, or null when it can. Daily candles are judged
     * after the close (the day's candle is stored after 15:30), and a once-a-day check outside 09:15 to
     * 15:30 never falls inside the hours. Refused at save rather than saved silent.
     */
    static String neverRunsInMarketHours(boolean marketHours, String schedule, LocalTime runAt, String timeframe) {
        if (!marketHours) return null;
        if ("DAILY".equals(schedule)) {
            if (runAt != null && (runAt.isBefore(OPEN) || runAt.isAfter(CLOSE)))
                return "With \"Market hours only\" on, the daily check time must be between 09:15 and 15:30 IST.";
            return null;
        }
        if (TimeframeRegistryService.lengthMinutes(timeframe) >= 1440)
            return "This scan reads daily candles, which are judged after the market closes, so \"Market hours only\" would stop the alert from ever running. "
                + "Switch it off, or choose a once-a-day check between 09:15 and 15:30 IST.";
        return null;
    }

    /** The end of the newest candle of {@code minutes} closed in that day's 09:15 to 15:30 session by {@code t}, or null. */
    static LocalDateTime lastClose(LocalDateTime t, int minutes) {
        LocalDateTime open = t.toLocalDate().atTime(OPEN), close = t.toLocalDate().atTime(CLOSE);
        if (t.isBefore(open.plusMinutes(Math.min(minutes, 375)))) return null;
        if (!t.isBefore(close)) return close;
        long k = Duration.between(open, t).toMinutes() / minutes;
        return open.plusMinutes(k * minutes);
    }

    // ── Running ──────────────────────────────────────────────────────────────

    private Map<String, Object> run(Alert a, User owner, User actor) {
        RuleStrategyService.Saved s = strategies.byId(a.strategyId).orElse(null);
        if (s == null || !visibility.maySee(owner, s.ownerId(), s.instituteId(), s.shared())) {
            jdbc.update("UPDATE chart_alert SET active = FALSE, last_run_at = now(), last_status = ? WHERE id = ?", "Switched off: this scan was deleted or is no longer shared with you.", a.id);
            throw new IllegalStateException("This scan was deleted or is no longer shared with you, so its alert was switched off.");
        }
        TelegramAlertService.Target target = null;
        String telegramProblem = null;
        if (a.telegram) {
            Map<String, Object> access = qsw.alertAccess(a.ownerId);
            target = chartAlerts.target(a.ownerId);
            if (!Boolean.TRUE.equals(access.get("allowed"))) telegramProblem = String.valueOf(access.get("message"));
            else if (!target.connected()) telegramProblem = target.instituteId() != null
                ? "Your institute has no Telegram channel yet. The Super Admin sets it in Telegram alerts."
                : "The platform Telegram channel is not connected yet.";
            if (telegramProblem != null && !a.bell && !a.email) { status(a.id, "Not sent: " + telegramProblem); throw new IllegalStateException(telegramProblem); }
        }
        // The alert's own name, when it has one, heads its messages; otherwise the scan's.
        String title = a.name != null && !a.name.isBlank() ? a.name : s.name();
        // NEW: the candle a stock newly meets the scan. EVERY: every closed candle it meets it. Either way a
        // stock is reported once per candle (chart_alert_sent).
        String hitKey = "EVERY".equals(a.notifyWhen) ? "met" : "became_met";
        Map<String, Object> res = scans.scan(owner, scanBody(s.definition(), a.universe, a.symbols), RuleEngine.ALERT_WAIT_SECONDS, false);
        Map<String, Object> out = new LinkedHashMap<>();
        if ("NO_DATA".equals(res.get("status"))) {
            String msg = String.valueOf(res.get("message"));
            status(a.id, msg);
            out.put("posted", 0);
            out.put("message", msg);
            return out;
        }
        int minutes = TimeframeRegistryService.lengthMinutes(a.timeframe);
        List<ChartAlertService.Hit> fresh = new ArrayList<>();
        int found = 0;
        for (Object o : (List<?>) res.get("rows")) {
            Map<?, ?> r = (Map<?, ?>) o;
            if (!Boolean.TRUE.equals(r.get(hitKey)) || r.get("candle") == null) continue;
            found++;
            ChartAlertService.Hit h = new ChartAlertService.Hit(String.valueOf(r.get("symbol")), String.valueOf(r.get("name")),
                LocalDateTime.parse(String.valueOf(r.get("candle"))), r.get("close") instanceof Number n ? n.doubleValue() : 0);
            if (jdbc.update("INSERT INTO chart_alert_sent (alert_id, symbol, candle_at, price) VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING",
                a.id, h.symbol(), Timestamp.valueOf(h.candle()), Math.round(h.price() * 100) / 100.0) == 1) fresh.add(h);
        }
        out.put("checked", res.get("checked"));
        out.put("already_sent", found - fresh.size());
        if (fresh.isEmpty()) {
            String msg = found == 0 ? "Checked " + res.get("checked") + " stocks: none met the scan" + ("EVERY".equals(a.notifyWhen) ? "" : " newly") + " on its latest closed candle."
                : "Every stock found was reported before; none is reported twice.";
            status(a.id, msg);
            out.put("posted", 0);
            out.put("message", msg);
            return out;
        }
        List<String> st = new ArrayList<>();
        if (a.telegram && telegramProblem == null) {
            List<String> parts = messages(title, fresh, minutes);
            String key = "scan:" + a.id + ":" + fresh.get(0).candle() + ":" + fresh.size() + ":" + Integer.toHexString(fresh.stream().map(ChartAlertService.Hit::symbol).toList().hashCode()) + ":";
            out.putAll(telegram.postParts(target, a.ownerId, POST_TYPE, "Scan " + title, key, parts));
            st.add(telegram.demoMode() ? "Outbox (demo)" : "Telegram sent");
        } else if (a.telegram) {
            st.add("Telegram not sent: " + telegramProblem);
        }
        if (a.bell) {
            for (ChartAlertService.Hit h : fresh) {
                String text = QswMessages.DISCLAIMER + " Condition met: " + title + " on " + h.name() + " (" + h.symbol() + "), "
                    + TimeframeRegistryService.label(a.timeframe).toLowerCase(Locale.ROOT) + " candle " + h.candle().toString().replace('T', ' ') + ".";
                notices.notify(List.of(a.ownerId), POST_TYPE, "Condition met: " + title, text, "/chart?symbol=" + h.symbol(),
                    "scan:" + a.id + ":" + h.symbol() + ":" + h.candle());
            }
            st.add("Notified");
        }
        if (a.email) {
            String to = users.findById(a.ownerId).map(User::getEmail).orElse(null);
            if (to == null || to.isBlank()) st.add("Email not sent: this login has no email address");
            else if (!delivery.channelReady("EMAIL")) st.add("Email not sent: email is not set up on the platform");
            else st.add(delivery.sendDirect("EMAIL", to, "Condition met: " + title, emailBody(title, fresh, a.timeframe)) ? "Email sent" : "Email not sent: the mail server refused it");
        }
        String status = String.join("; ", st);
        if (status.length() > 200) status = status.substring(0, 200);
        for (ChartAlertService.Hit h : fresh)
            jdbc.update("UPDATE chart_alert_sent SET status = ? WHERE alert_id = ? AND symbol = ? AND candle_at = ?", status, a.id, h.symbol(), Timestamp.valueOf(h.candle()));
        status(a.id, "Reported " + fresh.size() + " stock" + (fresh.size() == 1 ? "" : "s") + ": " + status);
        audit.record(actor != null ? actor : owner, "RULE_SCAN_ALERT_SENT", "chart_alert", a.id, s.name(), target == null ? null : target.instituteId(),
            Map.of("strategy_id", a.strategyId, "stocks", fresh.size(), "status", status, "demo", telegram.demoMode(), "by", actor != null ? "person" : "schedule"));
        out.put("posted", fresh.size());
        out.put("status", status);
        return out;
    }

    /** The agreed Telegram format, disclaimer first, "Scan: <name>", one line per stock with its candle's close time. */
    static List<String> messages(String name, List<ChartAlertService.Hit> hits, int minutes) {
        if (hits.isEmpty()) return List.of();
        List<QswMessages.Line> lines = new ArrayList<>();
        for (ChartAlertService.Hit h : hits) {
            LocalDateTime close = minutes >= 1440 ? h.candle().toLocalDate().atTime(CLOSE)
                : min(h.candle().plusMinutes(minutes), h.candle().toLocalDate().atTime(CLOSE));
            lines.add(new QswMessages.Line(h.name(), h.symbol(), close.format(HM), h.price()));
        }
        List<String> parts = QswMessages.parts(hits.get(0).candle().toLocalDate(), "Scan", name, lines, false);
        for (String p : parts)
            if (!ChartWords.allowed(p.replace(QswMessages.DISCLAIMER, "")))
                throw new IllegalStateException("The message would contain a word alerts never use. Rename the scan.");
        return parts;
    }

    private static LocalDateTime min(LocalDateTime a, LocalDateTime b) { return a.isBefore(b) ? a : b; }

    /** The email: disclaimer first, then one line per stock with its candle. */
    static String emailBody(String title, List<ChartAlertService.Hit> hits, String timeframe) {
        StringBuilder b = new StringBuilder(QswMessages.DISCLAIMER).append("\n\nCondition met: ").append(title).append("\n\n");
        String tf = TimeframeRegistryService.label(timeframe).toLowerCase(Locale.ROOT);
        for (ChartAlertService.Hit h : hits)
            b.append(h.name()).append(" (").append(h.symbol()).append("), ").append(tf).append(" candle ")
             .append(h.candle().toString().replace('T', ' ')).append(", close ").append(String.format(Locale.ROOT, "%.2f", h.price())).append('\n');
        return b.toString();
    }

    private void status(long id, String text) {
        jdbc.update("UPDATE chart_alert SET last_run_at = now(), last_status = ? WHERE id = ?", text.length() > 300 ? text.substring(0, 300) : text, id);
    }

    private static Map<String, Object> scanBody(JsonNode definition, String universe, Object symbols) {
        Map<String, Object> b = new HashMap<>();
        b.put("definition", definition);
        b.put("universe", universe);
        if (symbols != null) b.put("symbols", symbols);
        return b;
    }

    private String toJson(List<String> list) {
        try { return mapper.writeValueAsString(list); } catch (Exception e) { return "[]"; }
    }

    private static boolean flag(Map<String, Object> body, String key, boolean dflt) {
        Object v = body == null ? null : body.get(key);
        return v == null ? dflt : Boolean.parseBoolean(String.valueOf(v));
    }

    private static String text(Map<String, Object> body, String key, String dflt) {
        Object v = body == null ? null : body.get(key);
        return v == null ? dflt : String.valueOf(v).trim();
    }
}
