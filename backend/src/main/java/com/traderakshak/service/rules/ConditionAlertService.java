package com.traderakshak.service.rules;

import com.fasterxml.jackson.databind.JsonNode;
import com.traderakshak.entity.User;
import com.traderakshak.repository.UserRepository;
import com.traderakshak.security.PermissionService;
import com.traderakshak.service.AuditLog;
import com.traderakshak.service.TelegramAlertService;
import com.traderakshak.service.chart.ChartAlertService;
import com.traderakshak.service.chart.ChartService;
import com.traderakshak.service.qsw.QswMessages;
import com.traderakshak.service.qsw.QswScope;
import com.traderakshak.service.qsw.QswService;
import com.traderakshak.service.support.NotificationCenterService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;

/**
 * Alerts of condition markers: "Send to Telegram" and "Notify me" (the bell).
 *
 * <p>Every five minutes, each active alert judges its marker's rule with the shared engine on the stocks
 * of the owner's chart watchlist (at most 50), with the bars the chart would show the owner. A stock is
 * reported when the condition became met on its newest closed candle (met there, not met on the candle
 * before). {@code chart_alert_sent} holds one row per alert, stock and candle, so a stock is reported
 * once per candle and never twice. Telegram messages use the agreed format with the disclaimer first;
 * in demo mode they land in the Outbox. Every alert is audited and kept in the marker's history.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ConditionAlertService {

    public static final String POST_TYPE = "CHART_ALERT";
    static final int MAX_STOCKS = 50, CANDLES = 600;

    private final JdbcTemplate jdbc;
    private final RuleEngine engine;
    private final RuleLimits limits;
    private final ConditionMarkerService markers;
    private final ChartService chart;
    private final ChartAlertService chartAlerts;
    private final TelegramAlertService telegram;
    private final NotificationCenterService notices;
    private final QswService qsw;
    private final PermissionService permissions;
    private final UserRepository users;
    private final AuditLog audit;

    record Alert(long id, long ownerId, long markerId, String timeframe, boolean telegram, boolean bell) {}

    private List<Alert> alerts(String where, Object... args) {
        return jdbc.query("SELECT id, owner_id, ref_id, timeframe, telegram, notify FROM chart_alert WHERE kind = 'condition' AND " + where + " ORDER BY id",
            (r, i) -> new Alert(r.getLong(1), r.getLong(2), r.getLong(3), r.getString(4), r.getBoolean(5), r.getBoolean(6)), args);
    }

    @Scheduled(fixedDelayString = "PT5M", initialDelayString = "PT4M")
    public void tick() {
        for (Alert a : alerts("active")) {
            try {
                User owner = users.findById(a.ownerId).orElse(null);
                if (owner == null || !permissions.can(owner, ConditionMarkerService.ALERT)) continue;
                run(a, owner, null);
            } catch (IllegalStateException | IllegalArgumentException e) {
                log.debug("Condition alert {} not checked: {}", a.id, e.getMessage());
            } catch (Exception e) {
                log.warn("Condition alert {} not checked: {}", a.id, e.getMessage());
            }
        }
    }

    /** The marker's alert as it would go out now, without sending or storing anything. */
    public Map<String, Object> preview(User u, long markerId) {
        Alert a = own(u, markerId);
        ConditionMarkerService.Marker m = markers.byId(markerId).orElseThrow(QswScope::notFound);
        Found f = find(a, m, u);
        List<ChartAlertService.Hit> fresh = f.hits.stream().filter(h -> !sent(a.id, h)).toList();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("texts", ChartAlertService.messages("Rule", m.name(), fresh, a.timeframe));
        out.put("already_sent", f.hits.size() - fresh.size());
        out.put("checked", f.checked);
        out.put("telegram", a.telegram);
        out.put("notify", a.bell);
        out.put("channel", chartAlerts.target(a.ownerId).label());
        out.put("demo", telegram.demoMode());
        return out;
    }

    /** Checks the marker's alert now and sends what is new, as the background check does. */
    public Map<String, Object> checkNow(User u, long markerId) {
        Alert a = own(u, markerId);
        return run(a, u, u);
    }

    private Alert own(User u, long markerId) {
        ConditionMarkerService.Marker m = markers.byId(markerId).orElseThrow(QswScope::notFound);
        if (m.ownerId() != u.getId()) throw QswScope.notFound();
        return alerts("ref_id = ? AND owner_id = ?", markerId, u.getId()).stream().findFirst()
            .orElseThrow(() -> new IllegalArgumentException("Turn on \"Send to Telegram\" or \"Notify me\" for this marker first."));
    }

    private Map<String, Object> run(Alert a, User owner, User actor) {
        ConditionMarkerService.Marker m = markers.byId(a.markerId).orElseThrow(() -> new IllegalStateException("The marker of this alert was deleted."));
        TelegramAlertService.Target target = null;
        String telegramProblem = null;
        if (a.telegram) {
            Map<String, Object> access = qsw.alertAccess(a.ownerId);
            target = chartAlerts.target(a.ownerId);
            if (!Boolean.TRUE.equals(access.get("allowed"))) telegramProblem = String.valueOf(access.get("message"));
            else if (!target.connected()) telegramProblem = target.instituteId() != null
                ? "Your institute has no Telegram channel yet. The Super Admin sets it in Telegram alerts."
                : "The platform Telegram channel is not connected yet.";
            if (telegramProblem != null && !a.bell) throw new IllegalStateException(telegramProblem);
        }
        Found f = find(a, m, owner);
        List<ChartAlertService.Hit> fresh = new ArrayList<>();
        for (ChartAlertService.Hit h : f.hits)
            if (jdbc.update("INSERT INTO chart_alert_sent (alert_id, symbol, candle_at, price) VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING",
                a.id, h.symbol(), Timestamp.valueOf(h.candle()), Math.round(h.price() * 100) / 100.0) == 1) fresh.add(h);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("checked", f.checked);
        out.put("already_sent", f.hits.size() - fresh.size());
        if (fresh.isEmpty()) {
            out.put("posted", 0);
            out.put("message", f.hits.isEmpty() ? "No stock on your watchlist met the condition newly on its latest closed candle."
                : "Every stock found was reported before; none is reported twice.");
            return out;
        }
        List<String> status = new ArrayList<>();
        if (a.telegram && telegramProblem == null) {
            List<String> parts = ChartAlertService.messages("Rule", m.name(), fresh, a.timeframe);
            String key = "condition:" + a.id + ":" + fresh.get(0).candle() + ":" + fresh.size() + ":" + Integer.toHexString(fresh.stream().map(ChartAlertService.Hit::symbol).toList().hashCode()) + ":";
            out.putAll(telegram.postParts(target, a.ownerId, POST_TYPE, "Condition marker " + m.name(), key, parts));
            status.add(telegram.demoMode() ? "Outbox (demo)" : "Telegram sent");
        } else if (a.telegram) {
            status.add("Telegram not sent: " + telegramProblem);
        }
        if (a.bell) {
            for (ChartAlertService.Hit h : fresh) {
                String text = QswMessages.DISCLAIMER + " Condition met: " + m.name() + " on " + h.name() + " (" + h.symbol() + "), candle " + h.candle().toString().replace('T', ' ')
                    + ", price Rs. " + String.format(Locale.ROOT, "%.2f", h.price()) + ".";
                notices.notify(List.of(a.ownerId), POST_TYPE, "Condition met: " + m.name(), text, "/chart?symbol=" + h.symbol(),
                    "condition:" + a.id + ":" + h.symbol() + ":" + h.candle());
            }
            status.add("Notified");
        }
        String st = String.join("; ", status);
        if (st.length() > 200) st = st.substring(0, 200);
        for (ChartAlertService.Hit h : fresh)
            jdbc.update("UPDATE chart_alert_sent SET status = ? WHERE alert_id = ? AND symbol = ? AND candle_at = ?", st, a.id, h.symbol(), Timestamp.valueOf(h.candle()));
        audit.record(actor != null ? actor : owner, "RULE_MARKER_ALERT_SENT", "chart_condition_marker", m.id(), m.name(), target == null ? null : target.instituteId(),
            Map.of("stocks", fresh.size(), "status", st, "demo", telegram.demoMode(), "by", actor != null ? "person" : "schedule"));
        out.put("posted", fresh.size());
        out.put("status", st);
        return out;
    }

    private boolean sent(long alertId, ChartAlertService.Hit h) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM chart_alert_sent WHERE alert_id = ? AND symbol = ? AND candle_at = ?", Long.class,
            alertId, h.symbol(), Timestamp.valueOf(h.candle()));
        return n != null && n > 0;
    }

    record Found(List<ChartAlertService.Hit> hits, int checked) {}

    /** Watchlist stocks whose condition became met on the newest closed candle, with the bars the owner may see. */
    private Found find(Alert a, ConditionMarkerService.Marker m, User owner) {
        List<String> symbols = chart.watchlistSymbols(a.ownerId);
        if (symbols.isEmpty()) throw new IllegalArgumentException("Your chart watchlist is empty. Alerts check the stocks on it.");
        if (symbols.size() > MAX_STOCKS) symbols = symbols.subList(0, MAX_STOCKS);
        List<RuleEngine.Series> data = new ArrayList<>();
        Map<String, String> names = new HashMap<>();
        for (String sym : symbols) {
            try {
                ChartService.Loaded l = chart.load(owner, sym, a.timeframe, null, CANDLES, 0);
                if (l.bars().isEmpty()) continue;
                data.add(new RuleEngine.Series(l.symbol().symbol(), l.bars(), l.lastPartial()));
                names.put(l.symbol().symbol(), l.symbol().name());
            } catch (IllegalArgumentException e) { /* a stock the data source no longer has */ }
        }
        List<ChartAlertService.Hit> hits = new ArrayList<>();
        if (!data.isEmpty()) {
            JsonNode res = engine.scan(m.definition(), RuleScanService.engineTf(a.timeframe), limits.of(owner), m.ignored(), data, RuleEngine.ALERT_WAIT_SECONDS);
            for (JsonNode r : res.path("rows"))
                if (becameMet(r)) {
                    LocalDateTime t = Instant.ofEpochMilli(r.path("t").asLong()).atOffset(ZoneOffset.UTC).toLocalDateTime();
                    String sym = r.path("symbol").asText();
                    hits.add(new ChartAlertService.Hit(sym, names.getOrDefault(sym, sym), t, r.path("close").asDouble()));
                }
        }
        return new Found(hits, data.size());
    }

    /** Met on the newest closed candle and not met on the one before. A stock with only one candle is not reported. */
    static boolean becameMet(JsonNode row) {
        return row.path("met").asBoolean(false) && row.path("prevMet").isBoolean() && !row.path("prevMet").asBoolean() && row.path("t").isNumber();
    }
}
