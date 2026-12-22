package com.traderakshak.service.attention;

import com.traderakshak.entity.User;
import com.traderakshak.service.DataLagService;
import com.traderakshak.service.EquityCurveService;
import com.traderakshak.service.JournalMarketService;
import com.traderakshak.service.JournalPnl;
import com.traderakshak.service.AuditLog;
import com.traderakshak.service.MarketCalendarService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.*;

/**
 * Attention Alerts (V137): rules a Super Admin sets, results every login is shown once.
 *
 * <p>Three things shape this service.
 *
 * <p><b>Trading days, not calendar days.</b> Every look-back is counted in sessions, taken from
 * {@link MarketCalendarService}, which already reads market_holidays. A "5 day" return over a
 * holiday week is still five sessions.
 *
 * <p><b>The reader is served results, never the rule.</b> Following Phase 3B, nothing a non-admin
 * can call returns a threshold, a period or a basis. {@link #mine} reads attention_alert_result and
 * nothing else; the wording carries the threshold only when a Super Admin has turned that on.
 *
 * <p><b>Nothing is evaluated at login.</b> A scheduled run writes the results; a login reads rows.
 * That is the difference between a pop-up that appears instantly and one that holds up every sign-in
 * behind a few thousand price comparisons.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AttentionAlertService {

    /** The rules this service knows how to evaluate. A row for anything else is ignored. */
    public static final List<String> RULE_KEYS = List.of("WEEKLY_RETURN", "RETURN_TARGET_MISSED", "CONSECUTIVE_LOSSES");

    private static final Set<String> SEVERITIES = Set.of("INFO", "WARNING", "CRITICAL");
    private static final Set<String> BASES = Set.of("TRADES", "CLOSES");
    private static final Set<String> SCOPES = Set.of("HOLDINGS", "WATCHLIST", "ALL_NSE", "LIST", "UPLOADED");
    /** At most this many findings a reader per run: a pop-up is a prompt, not a report. */
    private static final int MAX_PER_USER = 25;
    private static final String DAILY =
        "UPPER(COALESCE(candle_mode,''))='DAILY' AND exchange_segment='NSE_EQ' AND close>0";

    private final JdbcTemplate jdbc;
    private final MarketCalendarService calendar;
    private final DataLagService dataLag;
    private final AuditLog audit;
    /**
     * The journal as the equity curve sees it: typed trades (trade_journal), Trading-page, broker and
     * manual trades (trading_journal) and paper trades, in one list. The rules used to read
     * trade_journal alone, so trades kept anywhere else never reached them.
     */
    private final EquityCurveService journal;

    // ── Rules: read, change, roll back ───────────────────────────────────────

    /** Every rule as stored. Super Admin only - the caller checks that. */
    public List<Map<String, Object>> rules() {
        return jdbc.queryForList("SELECT * FROM attention_alert_rule ORDER BY rule_key");
    }

    private Map<String, Object> rule(String key) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM attention_alert_rule WHERE rule_key = ?", key);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * Changes one rule. The row being replaced is copied into attention_alert_rule_version first,
     * so every past version is still there to roll back to and to show who changed what.
     */
    public Map<String, Object> saveRule(User actor, String key, Map<String, Object> in) {
        Map<String, Object> cur = rule(key);
        if (cur == null) throw new IllegalArgumentException("\"" + key + "\" is not an Attention Alert rule.");

        boolean enabled = bool(in.get("enabled"), (Boolean) cur.get("enabled"));
        String severity = pick(in.get("severity"), String.valueOf(cur.get("severity")), SEVERITIES, "severity");
        String basis = pick(in.get("basis"), String.valueOf(cur.get("basis")), BASES, "basis");
        String scope = pick(in.get("scope"), String.valueOf(cur.get("scope")), SCOPES, "scope");
        Double threshold = in.containsKey("threshold_pct") ? positiveOrNull(in.get("threshold_pct"), "threshold") : dbl(cur.get("threshold_pct"));
        Integer period = in.containsKey("period_days") ? wholeOrNull(in.get("period_days"), 1, 500, "look-back") : intg(cur.get("period_days"));
        Integer losses = in.containsKey("loss_count") ? wholeOrNull(in.get("loss_count"), 2, 20, "run of losses") : intg(cur.get("loss_count"));
        String message = in.containsKey("message") ? message(in.get("message")) : String.valueOf(cur.get("message"));
        String list = in.containsKey("scope_list") ? symbolList(in.get("scope_list")) : (String) cur.get("scope_list");
        String roles = in.containsKey("audience_roles") ? audience(in.get("audience_roles")) : String.valueOf(cur.get("audience_roles"));
        boolean showT = bool(in.get("show_threshold"), (Boolean) cur.get("show_threshold"));
        boolean eod = bool(in.get("run_eod"), (Boolean) cur.get("run_eod"));
        boolean hourly = bool(in.get("run_hourly"), (Boolean) cur.get("run_hourly"));
        if ("LIST".equals(scope) && (list == null || list.isBlank()))
            throw new IllegalArgumentException("Name at least one stock, or choose another scope.");

        int version = intg(cur.get("version")) == null ? 1 : intg(cur.get("version"));
        jdbc.update("INSERT INTO attention_alert_rule_version (rule_key, version, settings_json, changed_by) VALUES (?,?,?,?) "
            + "ON CONFLICT (rule_key, version) DO NOTHING", key, version, json(cur), actor == null ? null : actor.getId());

        jdbc.update("UPDATE attention_alert_rule SET enabled=?, severity=?, threshold_pct=?, period_days=?, loss_count=?, "
                + "basis=?, scope=?, scope_list=?, audience_roles=?, message=?, show_threshold=?, run_eod=?, run_hourly=?, "
                + "version=version+1, updated_by=?, updated_at=CURRENT_TIMESTAMP WHERE rule_key=?",
            enabled, severity, threshold, period, losses, basis, scope, list, roles, message, showT, eod, hourly,
            actor == null ? null : actor.getId(), key);

        audit.record(actor, "ATTENTION_RULE_SAVE", "attention_alert_rule", null, key, null,
            Map.of("from_version", version, "enabled", enabled, "severity", severity, "scope", scope));
        return rule(key);
    }

    /** Puts a rule back to one of its past versions, recording the version it was at before. */
    public Map<String, Object> rollbackRule(User actor, String key, int toVersion) {
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT settings_json FROM attention_alert_rule_version WHERE rule_key=? AND version=?", key, toVersion);
        if (rows.isEmpty()) throw new IllegalArgumentException("Version " + toVersion + " of \"" + key + "\" was not kept.");
        Map<String, Object> old = parse(String.valueOf(rows.get(0).get("settings_json")));
        if (old.isEmpty()) throw new IllegalArgumentException("Version " + toVersion + " could not be read back.");
        old.remove("version");
        old.remove("updated_at");
        old.remove("updated_by");
        Map<String, Object> saved = saveRule(actor, key, old);
        audit.record(actor, "ATTENTION_RULE_ROLLBACK", "attention_alert_rule", null, key, null, Map.of("to_version", toVersion));
        return saved;
    }

    /** Every version kept for one rule, newest first, for the history panel. */
    public List<Map<String, Object>> history(String key) {
        return jdbc.queryForList("SELECT v.version, v.changed_at, v.changed_by, u.name AS changed_by_name "
            + "FROM attention_alert_rule_version v LEFT JOIN users u ON u.id = v.changed_by "
            + "WHERE v.rule_key = ? ORDER BY v.version DESC LIMIT 50", key);
    }

    // ── What a reader is shown ───────────────────────────────────────────────

    /**
     * This reader's open findings: results only. No threshold, no period, no rule settings - the
     * rule name and the figure it produced, which is what the brief allows a reader to see.
     */
    public Map<String, Object> mine(User u) {
        if (u == null) return Map.of("items", List.of(), "session_date", "");
        // A reader held behind the 30-day rule may not be told about a session they cannot see:
        // the finding names a stock and a figure from that session. Their findings catch up as the
        // cut-off moves, so nothing is lost - it arrives late, which is the point of the rule.
        java.sql.Date cutOff = null;
        try {
            DataLagService.Cutoff c = dataLag.cutoffFor(u);
            if (c != null && c.lagDays() > 0 && c.asOf() != null) cutOff = java.sql.Date.valueOf(c.asOf());
        } catch (Exception e) {
            log.warn("The data-lag cut-off could not be read; showing nothing rather than too much: {}", e.toString());
            return Map.of("items", List.of(), "note", "This is not a buy or sell call. It is only for education purpose.");
        }
        // One line a stock and rule: its newest finding. Each session writes its own row, so a stock that stays
        // below target was listed again for every day. The newest is picked before the seen ones are left out,
        // or acknowledging today's would bring yesterday's back.
        List<Object> args = new ArrayList<>(List.of(u.getId()));
        if (cutOff != null) args.add(cutOff);
        List<Map<String, Object>> items = jdbc.queryForList(
            "SELECT r.id, r.symbol, r.rule_key, r.value_text, r.session_date::text AS session_date, r.severity, r.basis, "
                + "       COALESCE(m.company_name, r.symbol) AS name "
                + "FROM (SELECT DISTINCT ON (symbol, rule_key) * FROM attention_alert_result WHERE user_id = ? "
                + (cutOff == null ? "" : "AND session_date <= ? ") + "ORDER BY symbol, rule_key, session_date DESC) r "
                + "LEFT JOIN stock_master m ON m.exchange='NSE' AND m.symbol = r.symbol "
                + "WHERE r.acknowledged_at IS NULL AND (r.snoozed_until IS NULL OR r.snoozed_until < CURRENT_TIMESTAMP) "
                + "ORDER BY CASE r.severity WHEN 'CRITICAL' THEN 0 WHEN 'WARNING' THEN 1 ELSE 2 END, r.session_date DESC, r.symbol "
                + "LIMIT " + MAX_PER_USER, args.toArray());
        for (Map<String, Object> it : items) it.put("rule_name", ruleName(String.valueOf(it.get("rule_key"))));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("note", "This is not a buy or sell call. It is only for education purpose.");
        return out;
    }

    /** Marks one finding as seen. A reader may only acknowledge their own. */
    public void acknowledge(User u, long id) {
        if (u == null) return;
        int n = jdbc.update("UPDATE attention_alert_result SET acknowledged_at = CURRENT_TIMESTAMP "
            + "WHERE id = ? AND user_id = ? AND acknowledged_at IS NULL", id, u.getId());
        if (n == 0) throw new IllegalArgumentException("That alert is not yours, or was already seen.");
    }

    /** Puts every open finding out of the way for a while, without marking it seen. */
    public int snooze(User u, int hours) {
        if (u == null) return 0;
        int h = Math.max(1, Math.min(72, hours));
        return jdbc.update("UPDATE attention_alert_result SET snoozed_until = CURRENT_TIMESTAMP + make_interval(hours => ?) "
            + "WHERE user_id = ? AND acknowledged_at IS NULL", h, u.getId());
    }

    public static String ruleName(String key) {
        return switch (key) {
            case "WEEKLY_RETURN" -> "Moved more than expected this week";
            case "RETURN_TARGET_MISSED" -> "Below the return you were watching for";
            case "CONSECUTIVE_LOSSES" -> "A run of losses in this stock";
            default -> key;
        };
    }

    // ── Evaluation ───────────────────────────────────────────────────────────

    /**
     * Before the open, after the close and again in the evening. The daily bars of a session arrive after it is
     * over, so one run at 16:45 reported each session a day late. A re-run corrects a finding, never repeats it.
     */
    @Scheduled(cron = "0 45 8,16,20 * * MON-FRI", zone = "Asia/Kolkata")
    public void runAfterClose() { runNow(false); }

    /** Once, shortly after a start: a run missed while the application was down or being updated is made up. */
    @Scheduled(initialDelayString = "${attention.startup-delay-ms:120000}", fixedDelay = Long.MAX_VALUE / 2_000_000L)
    public void runAfterStart() { runNow(false); }

    /** Through the session, for rules a Super Admin has asked to run hourly. */
    @Scheduled(cron = "0 20 10-15 * * MON-FRI", zone = "Asia/Kolkata")
    public void runHourly() { runNow(true); }

    /**
     * Evaluates every rule that is due and writes what it finds.
     *
     * @param hourlyOnly true for an in-session pass, which runs only the rules marked hourly
     * @return how many findings were written
     */
    public int runNow(boolean hourlyOnly) {
        LocalDate session = calendar.lastCompletedTradingDay();
        if (session == null) { log.debug("Attention Alerts: no completed session yet."); return 0; }
        int wrote = 0;
        for (Map<String, Object> rule : rules()) {
            String key = String.valueOf(rule.get("rule_key"));
            if (!RULE_KEYS.contains(key) || !Boolean.TRUE.equals(rule.get("enabled"))) continue;
            if (hourlyOnly ? !Boolean.TRUE.equals(rule.get("run_hourly")) : !Boolean.TRUE.equals(rule.get("run_eod"))) continue;
            try {
                wrote += evaluateRule(rule, session);
            } catch (Exception e) {
                // One rule failing must not stop the others: a reader with a holdings rule should
                // still get it when the watchlist rule hits a bad row.
                log.warn("Attention Alert rule {} could not be evaluated for {}: {}", key, session, e.toString());
            }
        }
        if (wrote > 0) log.info("Attention Alerts: {} findings written for session {}.", wrote, session);
        return wrote;
    }

    private int evaluateRule(Map<String, Object> rule, LocalDate session) {
        String key = String.valueOf(rule.get("rule_key"));
        String scope = String.valueOf(rule.get("scope"));
        String severity = String.valueOf(rule.get("severity"));
        int version = intg(rule.get("version")) == null ? 1 : intg(rule.get("version"));
        int period = Math.max(1, AttentionRules.num(rule.get("period_days"), 5));
        int lossCount = Math.max(2, AttentionRules.num(rule.get("loss_count"), 4));
        // Enough sessions for the longest thing this rule looks back over, plus one to measure from.
        int need = Math.max(period, lossCount) + 2;

        Map<Long, List<JournalPnl.CurveTrade>> trades = new HashMap<>();
        boolean byTrades = "CONSECUTIVE_LOSSES".equals(key) && !"CLOSES".equals(rule.get("basis"));
        Map<Long, Set<String>> byUser = scopeByUser(rule, trades, byTrades);
        if (byUser.isEmpty()) return 0;

        Set<String> wanted = new TreeSet<>();
        byUser.values().forEach(wanted::addAll);
        if (wanted.isEmpty()) return 0;

        Map<String, List<Double>> closes = closes(wanted, session, need);
        Set<String> spanned = actionsInWindow(wanted, session, need);
        // Gathered, then written in one batch. One INSERT a finding is a quarter of a million
        // round trips at the capacity this platform is sized for, and this runs after the close
        // when the same connection pool is also serving the evening's readers.
        List<Object[]> rows = new ArrayList<>();
        for (Map.Entry<Long, Set<String>> e : byUser.entrySet()) {
            long userId = e.getKey();
            Map<String, Double> held = "RETURN_TARGET_MISSED".equals(key) ? heldAt(userId, period, trades) : Map.of();
            Map<String, List<Double>> closed = byTrades ? closedTrades(userId, lossCount, trades) : Map.of();
            int forThisUser = 0;
            for (String sym : e.getValue()) {
                if (forThisUser >= MAX_PER_USER) break;
                AttentionRules.Hit hit = AttentionRules.apply(key, rule, closes.get(sym), held.get(sym), closed.get(sym));
                if (hit == null) continue;
                String basis = spanned.contains(sym) ? "ACTION_IN_WINDOW" : "CLEAN";
                rows.add(new Object[]{ userId, sym, key, version, hit.value(), hit.text(),
                    // session_date is a DATE column: a text value made PostgreSQL refuse every insert, so no
                    // finding was ever stored and no reader was ever alerted.
                    java.sql.Date.valueOf(session), severity, basis });
                forThisUser++;
            }
        }
        return write(rows);
    }

    /**
     * Writes the findings for one rule. An existing finding for the same reader, stock, rule and
     * session is updated rather than duplicated, so a re-run during the day corrects yesterday's
     * figure instead of stacking a second row on top of it.
     */
    int write(List<Object[]> rows) {
        if (rows.isEmpty()) return 0;
        int[] done = jdbc.batchUpdate("INSERT INTO attention_alert_result "
                + "(user_id, symbol, rule_key, rule_version, value_num, value_text, session_date, severity, basis) "
                + "VALUES (?,?,?,?,?,?,?,?,?) "
                + "ON CONFLICT (user_id, symbol, rule_key, session_date) DO UPDATE SET "
                + "  value_num = EXCLUDED.value_num, value_text = EXCLUDED.value_text, "
                + "  severity = EXCLUDED.severity, basis = EXCLUDED.basis, rule_version = EXCLUDED.rule_version",
            rows);
        int wrote = 0;
        // The driver may answer SUCCESS_NO_INFO (-2) for each row of a batch: that row was written too.
        for (int n : done) if (n > 0) wrote += n; else if (n == java.sql.Statement.SUCCESS_NO_INFO) wrote++;
        return wrote;
    }

    // ── Where the stocks and the prices come from ────────────────────────────

    /** The symbol list in batches: one IN list of two thousand values is its own problem. */
    private static List<List<String>> chunks(Collection<String> symbols) {
        List<String> all = new ArrayList<>(symbols);
        List<List<String>> out = new ArrayList<>();
        for (int i = 0; i < all.size(); i += 500) out.add(all.subList(i, Math.min(all.size(), i + 500)));
        return out;
    }

    /** Which stocks each reader in the rule's audience is judged on. */
    private Map<Long, Set<String>> scopeByUser(Map<String, Object> rule, Map<Long, List<JournalPnl.CurveTrade>> trades, boolean byTrades) {
        String scope = String.valueOf(rule.get("scope"));
        String roles = String.valueOf(rule.getOrDefault("audience_roles", "*"));
        String roleFilter = "*".equals(roles) || roles.isBlank() ? "" : " AND UPPER(COALESCE(u.role_code, u.role, '')) IN (" + inList(roles) + ")";

        Map<Long, Set<String>> out = new LinkedHashMap<>();
        switch (scope) {
            case "HOLDINGS" -> {
                jdbc.query("SELECT p.user_id, UPPER(p.symbol) AS symbol FROM positions p "
                    + "JOIN users u ON u.id = p.user_id WHERE p.qty > 0 AND u.status = 'active' AND u.deleted_at IS NULL" + roleFilter,
                    r -> { out.computeIfAbsent(r.getLong(1), k -> new TreeSet<>()).add(r.getString(2)); });
                // Holdings also include the stocks still open in the reader's journal: most readers have
                // no broker portfolio synced into positions, so their holdings live only there.
                for (long id : journalUsers(roleFilter))
                    for (JournalPnl.CurveTrade t : journalOf(id, trades))
                        if (t.exitDate() == null && equity(t)) out.computeIfAbsent(id, k -> new TreeSet<>()).add(t.priceKey());
            }
            case "UPLOADED" -> jdbc.query("SELECT t.user_id, UPPER(t.symbol) FROM tracked_stocks t JOIN users u ON u.id = t.user_id "
                    + "WHERE COALESCE(t.is_deleted, FALSE) = FALSE AND t.symbol IS NOT NULL AND u.status = 'active' AND u.deleted_at IS NULL" + roleFilter,
                r -> { out.computeIfAbsent(r.getLong(1), k -> new TreeSet<>()).add(r.getString(2)); });
            case "WATCHLIST" -> jdbc.query("SELECT w.user_id, UPPER(i.symbol) AS symbol FROM watchlist_items i "
                    + "JOIN watchlists w ON w.id = i.watchlist_id JOIN users u ON u.id = w.user_id "
                    + "WHERE i.symbol IS NOT NULL AND u.status = 'active' AND u.deleted_at IS NULL" + roleFilter,
                r -> { out.computeIfAbsent(r.getLong(1), k -> new TreeSet<>()).add(r.getString(2)); });
            case "LIST", "ALL_NSE" -> {
                Set<String> syms = "LIST".equals(scope)
                    ? new TreeSet<>(Arrays.asList(String.valueOf(rule.getOrDefault("scope_list", "")).split("\\s*,\\s*")))
                    : new TreeSet<>(jdbc.queryForList("SELECT DISTINCT UPPER(symbol) FROM broker_market_candles WHERE "
                        + DAILY + " AND trade_date >= ?", String.class, calendar.lastCompletedTradingDay().minusDays(10).toString()));
                syms.remove("");
                if (syms.isEmpty()) return Map.of();
                for (Long id : jdbc.queryForList("SELECT u.id FROM users u WHERE u.status = 'active' AND u.deleted_at IS NULL" + roleFilter, Long.class))
                    out.put(id, syms);
            }
            default -> { return Map.of(); }
        }
        // A losing-streak rule judged on trades looks at every stock the reader has closed trades in,
        // whatever the scope: those are the trades it counts.
        if (byTrades) {
            for (long id : journalUsers(roleFilter))
                for (JournalPnl.CurveTrade t : journalOf(id, trades))
                    if (t.exitDate() != null && equity(t)) out.computeIfAbsent(id, k -> new TreeSet<>()).add(t.priceKey());
        }
        return out;
    }

    /** Active readers with anything in any journal table. */
    private List<Long> journalUsers(String roleFilter) {
        return jdbc.queryForList("SELECT u.id FROM users u WHERE u.status = 'active' AND u.deleted_at IS NULL" + roleFilter
            + " AND (EXISTS (SELECT 1 FROM trading_journal j WHERE j.user_id = u.id) OR EXISTS (SELECT 1 FROM trade_journal j WHERE j.user_id = u.id)"
            + " OR EXISTS (SELECT 1 FROM paper_trades j WHERE j.user_id = u.id))", Long.class);
    }

    private List<JournalPnl.CurveTrade> journalOf(long userId, Map<Long, List<JournalPnl.CurveTrade>> cache) {
        return cache.computeIfAbsent(userId, id -> {
            try { return journal.trades(id); }
            catch (Exception e) { log.warn("Attention Alerts: the journal of user {} could not be read: {}", id, e.toString()); return List.of(); }
        });
    }

    private static boolean equity(JournalPnl.CurveTrade t) {
        return !JournalMarketService.isDerivative(t.segment()) && t.priceKey() != null && !t.priceKey().isBlank();
    }

    /** The last {@code need} daily closes of each stock, oldest first, up to and including the session. */
    private Map<String, List<Double>> closes(Set<String> symbols, LocalDate session, int need) {
        LocalDate from = nTradingDaysBefore(session, need + 4);
        Map<String, List<Double>> out = new HashMap<>();
        // The symbol filter has to be IN the query. idx_bmc_daily_usym_date is a partial index on
        // UPPER(COALESCE(symbol,'')) with trade_date second: a query that names the symbols can use
        // it, one that only names a date range scans the whole daily partition. V45 records what
        // that cost the last time it happened. The predicate is written exactly as the index is.
        for (List<String> chunk : chunks(symbols)) {
            List<Object> a = new ArrayList<>();
            a.add(from.toString());
            a.add(session.toString());
            a.addAll(chunk);
            jdbc.query("SELECT UPPER(COALESCE(symbol,'')) AS symbol, trade_date, close FROM broker_market_candles "
                    + "WHERE " + DAILY + " AND trade_date BETWEEN ? AND ? "
                    + "  AND UPPER(COALESCE(symbol,'')) IN (" + String.join(",", Collections.nCopies(chunk.size(), "?")) + ") "
                    + "ORDER BY symbol, trade_date",
                r -> { out.computeIfAbsent(r.getString(1), k -> new ArrayList<>()).add(r.getDouble(3)); },
                a.toArray());
        }
        // Only the newest `need` matter, and a short list is left short: the rules refuse to judge
        // a window they do not have, rather than judging a shorter one.
        out.replaceAll((s, list) -> list.size() <= need ? list : new ArrayList<>(list.subList(list.size() - need, list.size())));
        return out;
    }

    /**
     * Stocks with a corporate action inside the window. Their return spans a split or a bonus, so
     * the figure is marked rather than reported as if it were comparable - the ratio text in
     * broker_corporate_actions is free text and is not parsed into a factor here.
     */
    private Set<String> actionsInWindow(Set<String> symbols, LocalDate session, int need) {
        LocalDate from = nTradingDaysBefore(session, need + 4);
        Set<String> out = new TreeSet<>();
        try {
            jdbc.query("SELECT UPPER(symbol) FROM broker_corporate_actions WHERE ex_date BETWEEN ? AND ?",
                r -> { String s = r.getString(1); if (symbols.contains(s)) out.add(s); }, from.toString(), session.toString());
        } catch (Exception e) {
            log.debug("Corporate actions could not be read; every figure is reported as CLEAN: {}", e.toString());
        }
        return out;
    }

    /** Average price of each holding this reader has held at least {@code periodDays} sessions. */
    private Map<String, Double> heldAt(long userId, int periodDays, Map<Long, List<JournalPnl.CurveTrade>> trades) {
        LocalDate since = nTradingDaysBefore(calendar.lastCompletedTradingDay(), periodDays);
        Map<String, Double> out = new HashMap<>();
        jdbc.query("SELECT UPPER(symbol), avg_price, entry_date FROM positions WHERE user_id = ? AND qty > 0 AND avg_price > 0",
            r -> {
                String opened = r.getString(3);
                // No opening date on the row means we cannot say it has been held long enough, so
                // it is judged on the rolling window instead (fromPrice stays null).
                if (opened == null || opened.isBlank()) return;
                if (opened.length() >= 10 && opened.substring(0, 10).compareTo(since.toString()) > 0) return;
                out.put(r.getString(1), r.getDouble(2));
            }, userId);
        // Open journal trades held long enough, at their entry price (several entries: their average).
        Map<String, double[]> sum = new HashMap<>();
        for (JournalPnl.CurveTrade t : journalOf(userId, trades)) {
            if (t.exitDate() != null || !equity(t) || t.entryDate() == null || t.entryDate().isAfter(since) || out.containsKey(t.priceKey())) continue;
            double[] a = sum.computeIfAbsent(t.priceKey(), k -> new double[2]);
            a[0] += t.entryPrice() * t.quantity(); a[1] += t.quantity();
        }
        sum.forEach((k, a) -> { if (a[1] > 0) out.put(k, a[0] / a[1]); });
        return out;
    }

    /** The newest closed trades of each stock for this reader, newest first: net profit or loss. */
    private Map<String, List<Double>> closedTrades(long userId, int count, Map<Long, List<JournalPnl.CurveTrade>> trades) {
        // Every closed equity trade in the journal, valued with the journal's own formula (JournalPnl), newest first.
        List<JournalPnl.CurveTrade> closed = new ArrayList<>();
        for (JournalPnl.CurveTrade t : journalOf(userId, trades))
            if (t.exitDate() != null && t.exitPrice() != null && equity(t)) closed.add(t);
        closed.sort(Comparator.comparing(JournalPnl.CurveTrade::exitDate).thenComparingLong(JournalPnl.CurveTrade::id).reversed());
        Map<String, List<Double>> out = new HashMap<>();
        for (JournalPnl.CurveTrade t : closed) {
            List<Double> list = out.computeIfAbsent(t.priceKey(), k -> new ArrayList<>());
            if (list.size() < count) list.add(JournalPnl.closedPnl(t));
        }
        return out;
    }

    /** {@code n} trading days before {@code day}, skipping weekends and NSE holidays. */
    LocalDate nTradingDaysBefore(LocalDate day, int n) {
        if (day == null) return LocalDate.now().minusDays(n * 2L);
        LocalDate d = day;
        int left = n, guard = 0;
        while (left > 0 && guard < n * 5 + 30) {
            d = d.minusDays(1);
            if (calendar.isTradingDay(d)) left--;
            guard++;
        }
        return d;
    }

    // ── Small helpers ────────────────────────────────────────────────────────

    private static String inList(String csv) {
        StringBuilder b = new StringBuilder();
        for (String s : csv.split("\\s*,\\s*")) {
            String v = s.trim().toUpperCase(Locale.ROOT);
            if (!v.matches("[A-Z_]{1,40}")) continue;
            if (b.length() > 0) b.append(',');
            b.append('\'').append(v).append('\'');
        }
        return b.length() == 0 ? "''" : b.toString();
    }

    private static boolean bool(Object o, Boolean dflt) {
        if (o instanceof Boolean b) return b;
        if (o instanceof String s && !s.isBlank()) return Boolean.parseBoolean(s);
        return dflt != null && dflt;
    }

    private static String pick(Object o, String dflt, Set<String> allowed, String what) {
        if (o == null) return dflt;
        String v = String.valueOf(o).trim().toUpperCase(Locale.ROOT);
        if (!allowed.contains(v)) throw new IllegalArgumentException("Choose a " + what + " from the list.");
        return v;
    }

    private static Double positiveOrNull(Object o, String what) {
        if (o == null || String.valueOf(o).isBlank()) return null;
        double v;
        try { v = Double.parseDouble(String.valueOf(o)); } catch (Exception e) { throw new IllegalArgumentException("The " + what + " must be a number."); }
        if (!(v > -1000 && v < 1000)) throw new IllegalArgumentException("The " + what + " must be between -1000 and 1000 per cent.");
        return Math.round(v * 10000) / 10000.0;
    }

    private static Integer wholeOrNull(Object o, int lo, int hi, String what) {
        if (o == null || String.valueOf(o).isBlank()) return null;
        int v;
        try { v = Integer.parseInt(String.valueOf(o).trim()); } catch (Exception e) { throw new IllegalArgumentException("The " + what + " must be a whole number."); }
        if (v < lo || v > hi) throw new IllegalArgumentException("The " + what + " must be between " + lo + " and " + hi + ".");
        return v;
    }

    private static String message(Object o) {
        String v = o == null ? "" : String.valueOf(o).trim();
        if (v.isEmpty()) throw new IllegalArgumentException("Write the message a reader will see.");
        if (v.length() > 200) throw new IllegalArgumentException("The message is at most 200 characters.");
        if (v.chars().anyMatch(ch -> ch < 32)) throw new IllegalArgumentException("The message is one line of text.");
        return v;
    }

    private static String symbolList(Object o) {
        if (o == null) return null;
        StringBuilder b = new StringBuilder();
        for (String s : String.valueOf(o).split("\\s*,\\s*")) {
            String v = s.trim().toUpperCase(Locale.ROOT);
            if (!v.matches("[A-Z0-9&._-]{1,30}")) continue;
            if (b.length() > 0) b.append(',');
            b.append(v);
        }
        return b.length() == 0 ? null : b.toString();
    }

    private static String audience(Object o) {
        if (o == null) return "*";
        String v = String.valueOf(o).trim();
        if (v.isEmpty() || "*".equals(v)) return "*";
        StringBuilder b = new StringBuilder();
        for (String s : v.split("\\s*,\\s*")) {
            String r = s.trim().toUpperCase(Locale.ROOT);
            if (!r.matches("[A-Z_]{1,40}")) continue;
            if (b.length() > 0) b.append(',');
            b.append(r);
        }
        return b.length() == 0 ? "*" : b.toString();
    }

    private static Double dbl(Object o) { return o instanceof Number n ? n.doubleValue() : null; }
    private static Integer intg(Object o) { return o instanceof Number n ? n.intValue() : null; }

    private static String json(Map<String, Object> row) {
        StringBuilder b = new StringBuilder("{");
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (b.length() > 1) b.append(',');
            b.append('"').append(e.getKey()).append("\":");
            Object v = e.getValue();
            if (v == null) b.append("null");
            else if (v instanceof Number || v instanceof Boolean) b.append(v);
            else b.append('"').append(String.valueOf(v).replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
        }
        return b.append('}').toString();
    }

    /** Reads back what {@link #json} wrote. Flat, one level, which is all a settings row ever is. */
    private static Map<String, Object> parse(String s) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (s == null || s.length() < 2) return out;
        java.util.regex.Matcher m = java.util.regex.Pattern
            .compile("\"([a-z_]+)\":(null|true|false|-?[0-9.]+|\"(?:[^\"\\\\]|\\\\.)*\")").matcher(s);
        while (m.find()) {
            String k = m.group(1), v = m.group(2);
            if ("null".equals(v)) out.put(k, null);
            else if ("true".equals(v) || "false".equals(v)) out.put(k, Boolean.parseBoolean(v));
            else if (v.startsWith("\"")) out.put(k, v.substring(1, v.length() - 1).replace("\\\"", "\"").replace("\\\\", "\\"));
            else out.put(k, v.contains(".") ? (Object) Double.parseDouble(v) : (Object) Integer.parseInt(v));
        }
        return out;
    }
}
