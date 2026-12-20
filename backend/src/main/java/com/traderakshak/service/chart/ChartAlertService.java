package com.traderakshak.service.chart;

import com.traderakshak.entity.User;
import com.traderakshak.repository.UserRepository;
import com.traderakshak.security.PermissionService;
import com.traderakshak.service.AuditLog;
import com.traderakshak.service.TelegramAlertService;
import com.traderakshak.service.chart.ChartDataProvider.ChartBar;
import com.traderakshak.service.qsw.QswMessages;
import com.traderakshak.service.qsw.QswRules;
import com.traderakshak.service.qsw.QswScope;
import com.traderakshak.service.qsw.QswService;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Marker and strategy alerts to Telegram (Chart, phase 6).
 *
 * <p>An alert watches one marker rule or one Qualified Stocks strategy on one timeframe, over the stocks
 * on the owner's chart watchlist. A stock is reported once per candle, when the rule becomes true on a
 * newly closed candle (true there, not true on the candle before): {@code chart_alert_sent} holds one row
 * per alert, stock and candle, and only rows that were not there yet are posted. Messages use the agreed
 * Qualified Stocks format (disclaimer first, 20 stocks a message) and go only to the owner's institute
 * channel, or the platform channel for a login with no institute. In demo mode they land in the Outbox.
 * Every alert created, removed and posted is audited.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ChartAlertService {

    public static final String PERM = "chart_alert.create", POST_TYPE = "CHART_ALERT";
    public static final int MAX_ALERTS = 20, MAX_STOCKS = 50;
    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");

    private final JdbcTemplate jdbc;
    private final QswScope scope;
    private final AuditLog audit;
    private final ChartService chart;
    private final ChartMarkerService markers;
    private final QswService qsw;
    private final TelegramAlertService telegram;
    private final PermissionService permissions;
    private final UserRepository users;
    private final com.traderakshak.service.rules.TimeframeRegistryService registry;

    record Alert(long id, long ownerId, Long instituteId, String kind, long refId, String timeframe, boolean active) {}

    // ── Reading ──────────────────────────────────────────────────────────────

    public Map<String, Object> list(User u, Long owner) {
        long who = owner == null ? u.getId() : owner;
        boolean others = who != u.getId();
        if (others) {
            Long inst = scope.instituteOf(who);
            if (!scope.maySee(u, who, inst, ChartService.VIEW_OTHERS)) throw QswScope.notFound();
            audit.record(u, "CHART_VIEW_OTHERS_ALERTS", "chart", null, "alerts", inst, Map.of("owner_id", who));
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (Alert a : query("WHERE a.owner_id = ?", who)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", a.id);
            m.put("kind", a.kind);
            m.put("ref_id", a.refId);
            m.put("name", nameOf(a));
            m.put("timeframe", a.timeframe);
            m.put("active", a.active);
            m.put("sent", jdbc.queryForObject("SELECT COUNT(*) FROM chart_alert_sent WHERE alert_id = ?", Long.class, a.id));
            items.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("owner_id", who);
        out.put("read_only", others);
        out.put("items", items);
        out.put("stocks", chart.watchlistSymbols(who).size());
        out.put("channel", target(who).label());
        out.put("demo", telegram.demoMode());
        out.put("access", qsw.alertAccess(who));
        return out;
    }

    private String nameOf(Alert a) {
        String sql = switch (a.kind) {
            case "rule" -> "SELECT name FROM chart_marker_rule WHERE id = ?";
            case "condition" -> "SELECT name FROM chart_condition_marker WHERE id = ?";
            default -> "SELECT name FROM qsw_strategy WHERE id = ? AND deleted_at IS NULL";
        };
        return jdbc.queryForList(sql, String.class, a.refId).stream().findFirst().orElse("(deleted)");
    }

    private List<Alert> query(String where, Object... args) {
        return jdbc.query("SELECT a.id, a.owner_id, a.institute_id, a.kind, a.ref_id, a.timeframe, a.active FROM chart_alert a " + where + " ORDER BY a.id",
            (r, i) -> new Alert(r.getLong("id"), r.getLong("owner_id"), (Long) r.getObject("institute_id"), r.getString("kind"),
                r.getLong("ref_id"), r.getString("timeframe"), r.getBoolean("active")), args);
    }

    // ── Changing ─────────────────────────────────────────────────────────────

    /** Turns on "Send to Telegram" for one of this login's marker rules, or a strategy it may see. */
    public Map<String, Object> create(User u, Map<String, Object> body) {
        String kind = body == null || body.get("kind") == null ? "" : body.get("kind").toString();
        if (!kind.equals("rule") && !kind.equals("strategy")) throw new IllegalArgumentException("Choose a marker rule or a strategy.");
        long ref;
        try { ref = Long.parseLong(String.valueOf(body.get("ref_id"))); }
        catch (NumberFormatException e) { throw new IllegalArgumentException("Choose a marker rule or a strategy."); }
        String tf = body.get("timeframe") == null ? "1D" : body.get("timeframe").toString();
        if (!registry.alertTimeframes("CASH").contains(tf)) throw new IllegalArgumentException(registry.alertTimeframeProblem("CASH"));
        String name;
        if (kind.equals("rule")) {
            ChartMarkerService.Rule r = markers.usable(u, ref);
            if (r.ownerId() != u.getId()) throw QswScope.notFound();
            name = r.name();
        } else {
            name = String.valueOf(qsw.getStrategy(u, ref).get("name"));
            try { judge(new Alert(0, u.getId(), null, kind, ref, tf, true)); }
            catch (IllegalStateException e) { throw new IllegalArgumentException(e.getMessage()); }
        }
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM chart_alert WHERE owner_id = ?", Integer.class, u.getId());
        if (n != null && n >= MAX_ALERTS) throw new IllegalArgumentException("You can have at most " + MAX_ALERTS + " alerts. Remove one first.");
        Long id;
        try {
            id = jdbc.queryForObject("INSERT INTO chart_alert (owner_id, institute_id, kind, ref_id, timeframe) VALUES (?, ?, ?, ?, ?) RETURNING id",
                Long.class, u.getId(), scope.instituteOf(u.getId()), kind, ref, tf);
        } catch (DuplicateKeyException e) {
            throw new IllegalArgumentException("\"" + name + "\" already sends to Telegram on " + tf + " candles.");
        }
        audit.record(u, "CHART_ALERT_CREATE", "chart_alert", id, name, null, Map.of("kind", kind, "timeframe", tf));
        return Map.of("id", id, "list", list(u, null));
    }

    public Map<String, Object> delete(User u, long id) {
        Alert a = own(u, id);
        jdbc.update("DELETE FROM chart_alert WHERE id = ? AND owner_id = ?", id, u.getId());
        audit.record(u, "CHART_ALERT_DELETE", "chart_alert", id, nameOf(a), null, Map.of("kind", a.kind, "timeframe", a.timeframe));
        return Map.of("list", list(u, null));
    }

    private Alert own(User u, long id) {
        return query("WHERE a.id = ? AND a.owner_id = ?", id, u.getId()).stream().findFirst().orElseThrow(QswScope::notFound);
    }

    /** Preview and "check now" of a condition marker's alert live in the Markers panel (ConditionAlertService). */
    private Alert ownOld(User u, long id) {
        Alert a = own(u, id);
        if ("condition".equals(a.kind)) throw new IllegalArgumentException("Open this alert from the marker in the Markers panel.");
        return a;
    }

    // ── Checking ─────────────────────────────────────────────────────────────

    /** A stock that became true on its last closed candle. */
    public record Hit(String symbol, String name, LocalDateTime candle, double price) {}

    /** The messages the alert would post now, without posting or storing anything. */
    public Map<String, Object> preview(User u, long id) {
        Alert a = ownOld(u, id);
        Found f = find(a, u);
        List<Hit> fresh = f.hits.stream().filter(h -> !sent(a.id, h)).toList();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("texts", messages(nameOf(a), fresh, a.timeframe));
        out.put("already_sent", f.hits.size() - fresh.size());
        out.put("checked", f.checked);
        out.put("skipped", f.skipped);
        out.put("channel", target(a.ownerId).label());
        out.put("demo", telegram.demoMode());
        return out;
    }

    /** Checks one alert now and posts what is new (the same as the background check does). */
    public Map<String, Object> checkNow(User u, long id) {
        Alert a = ownOld(u, id);
        return check(a, u, u);
    }

    /** Every five minutes: each active alert, for its owner, on the newest closed candles. */
    @Scheduled(fixedDelayString = "PT5M", initialDelayString = "PT3M")
    public void tick() {
        // condition-marker alerts (kind 'condition') are checked by ConditionAlertService with the shared rule engine
        for (Alert a : query("WHERE a.active AND a.kind <> 'condition'")) {
            try {
                User owner = users.findById(a.ownerId).orElse(null);
                if (owner == null || !permissions.can(owner, PERM)) continue;
                check(a, owner, null);
            } catch (IllegalStateException e) {
                log.debug("Chart alert {} not checked: {}", a.id, e.getMessage());     // no channel, plan ended, rule deleted
            } catch (Exception e) {
                log.warn("Chart alert {} not checked: {}", a.id, e.getMessage());
            }
        }
    }

    private Map<String, Object> check(Alert a, User owner, User actor) {
        Map<String, Object> access = qsw.alertAccess(a.ownerId);
        if (!Boolean.TRUE.equals(access.get("allowed"))) throw new IllegalStateException(String.valueOf(access.get("message")));
        TelegramAlertService.Target target = target(a.ownerId);
        if (!target.connected())
            throw new IllegalStateException(target.instituteId() != null
                ? "Your institute has no Telegram channel yet. The Super Admin sets it in Telegram alerts."
                : "The platform Telegram channel is not connected yet.");
        Found f = find(a, owner);
        // one row per alert, stock and candle: a stock is posted only the first time its candle is seen
        List<Hit> fresh = new ArrayList<>();
        for (Hit h : f.hits)
            if (jdbc.update("INSERT INTO chart_alert_sent (alert_id, symbol, candle_at) VALUES (?, ?, ?) ON CONFLICT DO NOTHING",
                a.id, h.symbol, Timestamp.valueOf(h.candle)) == 1) fresh.add(h);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("checked", f.checked);
        out.put("skipped", f.skipped);
        out.put("already_sent", f.hits.size() - fresh.size());
        if (fresh.isEmpty()) {
            out.put("posted", 0);
            out.put("message", f.hits.isEmpty() ? "No stock on your watchlist became true on its newest closed candle." : "Every stock found was posted before; none is posted twice.");
            return out;
        }
        String name = nameOf(a);
        List<String> parts = messages(name, fresh, a.timeframe);
        LocalDateTime first = fresh.get(0).candle;
        String key = "chart:" + a.id + ":" + first + ":" + fresh.size() + ":" + Integer.toHexString(fresh.stream().map(Hit::symbol).toList().hashCode()) + ":";
        out.putAll(telegram.postParts(target, a.ownerId, POST_TYPE, "Chart alert " + name, key, parts));
        audit.record(actor != null ? actor : owner, "CHART_ALERT_POSTED", "chart_alert", a.id, name, target.instituteId(),
            Map.of("stocks", fresh.size(), "messages", parts.size(), "channel", target.kind(), "demo", telegram.demoMode(), "by", actor != null ? "person" : "schedule"));
        return out;
    }

    private boolean sent(long alertId, Hit h) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM chart_alert_sent WHERE alert_id = ? AND symbol = ? AND candle_at = ?", Long.class,
            alertId, h.symbol, Timestamp.valueOf(h.candle));
        return n != null && n > 0;
    }

    record Found(List<Hit> hits, int checked, int skipped) {}

    /** The watchlist stocks whose rule became true on their newest closed candle, as the owner may see them. */
    private Found find(Alert a, User owner) {
        List<String> symbols = chart.watchlistSymbols(a.ownerId);
        if (symbols.size() > MAX_STOCKS) symbols = symbols.subList(0, MAX_STOCKS);
        List<Hit> hits = new ArrayList<>();
        int skipped = 0;
        Judge judge = judge(a);
        for (String sym : symbols) {
            try {
                ChartService.Loaded l = chart.load(owner, sym, a.timeframe, null, 3, judge.warm);
                int end = l.bars().size() - (l.lastPartial() ? 1 : 0);
                if (end < 1) continue;
                List<ChartBar> closed = l.bars().subList(0, end);
                if (judge.becameTrue(closed)) {
                    ChartBar b = closed.get(end - 1);
                    hits.add(new Hit(l.symbol().symbol(), l.symbol().name(), b.start(), b.close()));
                }
            } catch (IllegalArgumentException e) {
                skipped++;      // a stock the data source no longer has
            }
        }
        return new Found(hits, symbols.size(), skipped);
    }

    /** How one alert judges a stock's closed candles. */
    private record Judge(int warm, java.util.function.Predicate<List<ChartBar>> test) {
        boolean becameTrue(List<ChartBar> closed) { return test.test(closed); }
    }

    private Judge judge(Alert a) {
        if ("rule".equals(a.kind)) {
            ChartMarkerService.Rule r = markers.byId(a.refId).orElseThrow(() -> new IllegalStateException("The marker rule of this alert was deleted."));
            return new Judge(ChartBuilder.warmUp(r.definition()), bars -> ChartMarkers.becameTrue(r.definition(), r.step(), bars, false));
        }
        Map<String, Object> s = qsw.strategies(users.findById(a.ownerId).orElseThrow(), null).stream()
            .filter(m -> ((Number) m.get("id")).longValue() == a.refId).findFirst()
            .orElseThrow(() -> new IllegalStateException("The strategy of this alert was deleted or is no longer visible."));
        JsonNode base = (JsonNode) s.get("base_filter"), rules = (JsonNode) s.get("rules");
        ChartTimeframe tf = ChartTimeframe.of(a.timeframe);
        Set<String> names = new LinkedHashSet<>(QswRules.columns(base));
        names.addAll(QswRules.columns(rules));
        List<ChartStrategies.Column> cols = new ArrayList<>();
        Set<String> drop = new LinkedHashSet<>();
        for (String n : names) { ChartStrategies.Column c = ChartStrategies.column(n, tf); if (c.ok()) cols.add(c); else drop.add(n); }
        // an alert leaves out the rules the chart cannot work out, as the person chose when turning it on
        JsonNode b = ChartStrategies.without(base, drop), r = ChartStrategies.without(rules, drop);
        if (!ChartStrategies.hasRules(b) && !ChartStrategies.hasRules(r))
            throw new IllegalStateException("None of this strategy's rules can be worked out on the chart, so it cannot send alerts.");
        return new Judge(ChartStrategies.warmUp(names), bars -> {
            Map<String, double[]> v = ChartStrategies.calculate(cols, bars);
            int i = bars.size() - 1;
            return ChartStrategies.judge(b, r, v, i).passed() && (i < 1 || !ChartStrategies.judge(b, r, v, i - 1).passed());
        });
    }

    /** The agreed message format; refuses a message that would carry a word alerts never use. */
    public static List<String> messages(String name, List<Hit> hits, String timeframe) { return messages("Strategy", name, hits, timeframe); }

    /** {@code label}: the heading word, "Rule" for condition markers. */
    public static List<String> messages(String label, String name, List<Hit> hits, String timeframe) {
        if (hits.isEmpty()) return List.of();
        ChartTimeframe tf = ChartTimeframe.of(timeframe);
        List<QswMessages.Line> lines = new ArrayList<>();
        for (Hit h : hits) {
            LocalDateTime close = tf.intraday() ? h.candle.plusMinutes(tf.minutes) : h.candle.toLocalDate().atTime(15, 30);
            lines.add(new QswMessages.Line(h.name, h.symbol, close.format(HM), h.price));
        }
        List<String> parts = QswMessages.parts(hits.get(0).candle.toLocalDate(), label, name, lines, false);
        for (String p : parts)
            if (!ChartWords.allowed(p.replace(QswMessages.DISCLAIMER, "")))
                throw new IllegalStateException("The message would contain a word alerts never use. Rename the rule or strategy.");
        return parts;
    }

    /** The owner's institute channel, or the platform channel for a login with no institute. Never another institute's. */
    public TelegramAlertService.Target target(long ownerId) {
        Long inst = scope.instituteOf(ownerId);
        if (inst != null) {
            TelegramAlertService.Target t = telegram.instituteTarget(inst);
            return t != null ? t : new TelegramAlertService.Target("INSTITUTE", inst, null, null, "your institute's channel (not set yet)");
        }
        return telegram.platformTarget();
    }
}
