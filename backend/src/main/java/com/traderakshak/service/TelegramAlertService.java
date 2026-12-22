package com.traderakshak.service;

import com.traderakshak.entity.User;
import com.traderakshak.security.SecretCipher;
import com.traderakshak.service.telegram.TelegramMessages;
import com.traderakshak.service.telegram.TelegramMessages.StockLine;
import com.traderakshak.service.telegram.TelegramMessages.WeeklyLine;
import com.traderakshak.service.telegram.TelegramSender;
import com.traderakshak.util.DateUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.*;
import java.time.temporal.TemporalAdjusters;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Telegram alerts (Super Admin only).
 *
 * <ul>
 *   <li><b>Daily alert</b>: the RSI 45 Volume list frozen at 15:15 - what Stock Upload shows under
 *       "Heading into tomorrow - Provisional" once the cut-off has run - posted once per day, from
 *       15:40 IST on a trading day. With the platform price-data lag on, the list of the lagged day
 *       is posted instead (DataLagService decides that day; nothing here computes its own).</li>
 *   <li><b>Weekly report</b>: Friday from 20:00 IST. Every stock alerted the week before, its alert
 *       price, and the close on this Friday (the last trading day on or before it when Friday is a
 *       holiday), with Return % and a total line.</li>
 *   <li><b>Outbox</b>: every message is a row of notification_delivery_log, channel TELEGRAM. A failed
 *       post is retried {@value #RETRIES} times, then marked FAILED and the Super Admins are told.</li>
 *   <li><b>Never twice</b>: each part of a day's alert or a week's report has a dedupe key with a unique
 *       index on the live rows (V110).</li>
 * </ul>
 *
 * The token is stored encrypted and never returned. {@link TelegramSender} is the only thing that
 * would talk to Telegram; today it is the demo sender, which only stores the message.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TelegramAlertService {

    static final String CHANNEL = "TELEGRAM";
    static final int RETRIES = 3;
    /** Minutes before each retry; after the third retry fails the post is FAILED. */
    static final int[] RETRY_MIN = {1, 2, 5};
    static final LocalTime DAILY_AT = LocalTime.of(15, 40);
    static final LocalTime WEEKLY_AT = LocalTime.of(20, 0);

    static final Pattern TOKEN = Pattern.compile("^\\d{5,12}:[A-Za-z0-9_-]{30,60}$");
    static final Pattern CHAT = Pattern.compile("^(-?\\d{5,20}|@[A-Za-z][A-Za-z0-9_]{4,31})$");
    static final Pattern LINK = Pattern.compile("^https://t\\.me/[A-Za-z0-9_+/-]{2,120}$");

    private final JdbcTemplate jdbc;
    private final SecretCipher cipher;
    private final TelegramSender sender;
    private final AuditLog audit;
    private final DataLagService lag;
    private final MarketCalendarService calendar;

    @Autowired @Lazy
    private StockTrackerService tracker;
    @Autowired @Lazy
    private com.traderakshak.service.support.NotificationCenterService notices;

    /** Demo only: rows asked to fail ("Send test message" with the failure box ticked), so retries can be seen. */
    private final Set<Long> simulatedFailures = ConcurrentHashMap.newKeySet();
    private volatile LocalDate dailyCheckedFor;
    private volatile LocalDate weeklyCheckedFor;

    // ── Settings ────────────────────────────────────────────────────────────────

    private Map<String, Object> row() {
        return jdbc.queryForList("SELECT * FROM telegram_alert_settings WHERE id = 1").stream().findFirst()
            .orElseThrow(() -> new IllegalStateException("Telegram settings are missing (migration V110)."));
    }

    private static boolean connected(Map<String, Object> r) {
        return notBlank(r.get("bot_token_enc")) && notBlank(r.get("chat_id"));
    }

    /** What the screen shows. Never the token: only whether one is saved and its last four characters. */
    public Map<String, Object> settings() {
        Map<String, Object> r = row();
        Map<String, Object> out = new LinkedHashMap<>();
        boolean conn = connected(r);
        out.put("token_saved", notBlank(r.get("bot_token_enc")));
        out.put("token_hint", notBlank(r.get("token_last4")) ? "••••" + r.get("token_last4") : null);
        out.put("channel_link", r.get("channel_link"));
        out.put("chat_id", r.get("chat_id"));
        out.put("daily_on", r.get("daily_on"));
        out.put("weekly_on", r.get("weekly_on"));
        out.put("post_when_empty", r.get("post_when_empty"));
        out.put("opening_note", r.get("opening_note"));
        out.put("default_note", TelegramMessages.DEFAULT_NOTE);
        out.put("updated_at", r.get("updated_at"));
        out.put("demo", sender.demo());
        out.put("live_on", bool(r.get("live_on")));
        Map<String, Object> last = jdbc.queryForList("SELECT notification_type, status, error_message, created_at FROM notification_delivery_log "
            + "WHERE channel = ? ORDER BY id DESC LIMIT 1", CHANNEL).stream().findFirst().orElse(null);
        String status = !conn ? "NOT_CONNECTED"
            : last != null && ("FAILED".equals(last.get("status")) || "RETRYING".equals(last.get("status"))) ? "LAST_FAILED" : "CONNECTED";
        out.put("status", status);
        out.put("last_post", last);
        DataLagService.Cutoff c = lag.cutoff(DataLagService.Scope.PLATFORM);
        out.put("lag_days", c.lagDays());
        out.put("lag_as_of", c.lagDays() > 0 ? c.asOf().toString() : null);
        out.put("daily_time", DAILY_AT.toString());
        out.put("weekly_time", "Friday " + WEEKLY_AT);
        return out;
    }

    public Map<String, Object> save(User actor, Map<String, Object> req) {
        Map<String, Object> before = row();
        String token = str(req.get("bot_token")).trim();
        String chat = str(req.get("chat_id")).trim();
        String link = str(req.get("channel_link")).trim();
        String note = str(req.get("opening_note")).trim();
        if (!token.isEmpty() && !TOKEN.matcher(token).matches())
            throw new IllegalArgumentException("That does not look like a bot token. BotFather gives one like 123456789:AAH...");
        if (token.isEmpty() && !notBlank(before.get("bot_token_enc")))
            throw new IllegalArgumentException("Paste the bot token from BotFather.");
        if (!CHAT.matcher(chat).matches())
            throw new IllegalArgumentException("The chat ID is a number (a channel or group starts with -100) or @channelname.");
        if (chat.toLowerCase(java.util.Locale.ROOT).endsWith("bot") && chat.startsWith("@"))
            throw new IllegalArgumentException(chat + " is a bot's username. A bot cannot post to a bot: use the channel's or group's @name (from its t.me link) or its -100 number.");
        if (!link.isEmpty() && !LINK.matcher(link).matches())
            throw new IllegalArgumentException("The channel or group link starts with https://t.me/");
        if (note.isEmpty()) throw new IllegalArgumentException("The opening note cannot be empty.");
        if (note.length() > 400) throw new IllegalArgumentException("Keep the opening note under 400 characters.");
        boolean daily = bool(req.get("daily_on")), weekly = bool(req.get("weekly_on")), empty = bool(req.get("post_when_empty"));

        if (token.isEmpty()) {
            jdbc.update("UPDATE telegram_alert_settings SET channel_link = ?, chat_id = ?, daily_on = ?, weekly_on = ?, post_when_empty = ?, "
                + "opening_note = ?, updated_by = ?, updated_at = now() WHERE id = 1",
                link.isEmpty() ? null : link, chat, daily, weekly, empty, note, actor.getId());
        } else {
            jdbc.update("UPDATE telegram_alert_settings SET bot_token_enc = ?, token_last4 = ?, channel_link = ?, chat_id = ?, daily_on = ?, "
                + "weekly_on = ?, post_when_empty = ?, opening_note = ?, updated_by = ?, updated_at = now() WHERE id = 1",
                cipher.encrypt(token), token.substring(token.length() - 4), link.isEmpty() ? null : link, chat, daily, weekly, empty, note, actor.getId());
        }
        // What changed, for the audit log. The token itself never goes there: only that it was replaced.
        Map<String, Object> changed = new LinkedHashMap<>();
        diff(changed, "channel_link", before.get("channel_link"), link.isEmpty() ? null : link);
        diff(changed, "chat_id", before.get("chat_id"), chat);
        diff(changed, "daily_on", before.get("daily_on"), daily);
        diff(changed, "weekly_on", before.get("weekly_on"), weekly);
        diff(changed, "post_when_empty", before.get("post_when_empty"), empty);
        diff(changed, "opening_note", before.get("opening_note"), note);
        if (!token.isEmpty()) changed.put("bot_replaced", true);
        audit.record(actor, "TELEGRAM_SETTINGS_SAVED", "telegram_alerts", 1L, "Telegram alerts", null, changed);
        return settings();
    }

    public Map<String, Object> disconnect(User actor) {
        jdbc.update("UPDATE telegram_alert_settings SET bot_token_enc = NULL, token_last4 = NULL, chat_id = NULL, channel_link = NULL, "
            + "daily_on = FALSE, weekly_on = FALSE, updated_by = ?, updated_at = now() WHERE id = 1", actor.getId());
        audit.record(actor, "TELEGRAM_DISCONNECTED", "telegram_alerts", 1L, "Telegram alerts", null,
            Map.of("note", "Bot removed; daily alert and weekly report switched off."));
        return settings();
    }

    // ── Preview (demo data, never posted) ───────────────────────────────────────

    /** The message as it will look, built by the real formatter from sample rows labelled Demo data. */
    public Map<String, Object> preview(String note, String kind) {
        LocalDate today = LocalDate.now(DateUtil.IST);
        List<String> texts;
        if ("weekly".equalsIgnoreCase(kind)) {
            LocalDate fri = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.FRIDAY));
            texts = TelegramMessages.weekly(note, fri.minusDays(11), fri.minusDays(7), fri, List.of(
                new WeeklyLine("Sample Company A", "SAMPLEA", fri.minusDays(11), 100.00, 104.50, fri),
                new WeeklyLine("Sample Company B", "SAMPLEB", fri.minusDays(9), 250.50, 240.00, fri),
                new WeeklyLine("Sample Company C", "SAMPLEC", fri.minusDays(8), 1234.75, null, null)), true);
        } else if ("test".equalsIgnoreCase(kind)) {
            texts = List.of(TelegramMessages.test(note));
        } else {
            texts = TelegramMessages.daily(note, today, List.of(
                new StockLine("Sample Company A", "SAMPLEA", "15:15", 100.00),
                new StockLine("Sample Company B", "SAMPLEB", "15:15", 250.50),
                new StockLine("Sample Company C", "SAMPLEC", "15:15", 1234.75)), true);
        }
        return Map.of("texts", texts, "demo_data", true);
    }

    // ── Posting ─────────────────────────────────────────────────────────────────

    public Map<String, Object> sendTest(User actor, boolean simulateFailure) {
        Map<String, Object> s = requireConnected();
        String chat = str(s.get("chat_id"));
        // A chat ID saved before the bot-name check existed: Telegram refuses every post to a bot's own username.
        if (chat.startsWith("@") && chat.toLowerCase(java.util.Locale.ROOT).endsWith("bot"))
            throw new IllegalArgumentException("The saved chat ID " + chat + " is a bot's username, and a bot cannot post to a bot. "
                + "Put the channel's @name from its t.me link (or its -100 number) in Chat ID, make the bot an admin of the channel, Save, then test again.");
        Long id = post(actor, "TELEGRAM_TEST", "Test message", TelegramMessages.test(str(s.get("opening_note"))), null, simulateFailure);
        audit.record(actor, "TELEGRAM_TEST_SENT", "telegram_alerts", id, "Telegram test message", null,
            Map.of("simulated_failure", simulateFailure));
        if (id == null) return result(0, 0, "Not posted.");
        if (simulateFailure) return result(1, 0, "Test message stored; it will fail as asked and be retried " + RETRIES + " times.");
        // The first try has already run: report what Telegram answered, not only that the post was queued.
        Map<String, Object> row = jdbc.queryForList("SELECT status, error_message FROM notification_delivery_log WHERE id = ?", id)
            .stream().findFirst().orElse(Map.of());
        if (!"SENT".equals(row.get("status")))
            throw new IllegalStateException("Telegram did not accept the test message: " + str(row.get("error_message"))
                + ". Check the chat ID (the channel's @name or -100 number, never the bot) and that the bot is an admin of the channel.");
        return result(1, 0, sentWord() + " the test message.");
    }

    /** @param actor null when the schedule runs it. */
    public Map<String, Object> runDaily(User actor) {
        Map<String, Object> s = requireConnected();
        LocalDate today = LocalDate.now(DateUtil.IST);
        DataLagService.Cutoff c = lag.cutoff(DataLagService.Scope.PLATFORM);
        LocalDate day;
        Map<String, Object> list;
        if (c.lagDays() > 0) {
            day = c.asOf();
            list = tracker.finalizedListFor(null, null, StockTrackerService.STRATEGY_VOLUME, 1, day.toString());
        } else {
            // The list "Heading into tomorrow - Provisional" shows once it is finalized: today's after the
            // 15:15 cut-off, or (before 09:00, on a weekend or holiday) the last session's.
            list = tracker.getVolumeBreakoutToday(null, null, StockTrackerService.STRATEGY_VOLUME);
            String session = str(list.get("provisional_session"));
            if (!Boolean.TRUE.equals(list.get("is_finalized")) || session.isEmpty())
                throw new IllegalStateException("Today's list is final only after the 15:15 cut-off. Nothing was posted; run it after 15:15.");
            day = LocalDate.parse(session.substring(0, 10));
        }
        if (Boolean.FALSE.equals(list.get("success")))
            throw new IllegalStateException("The list for " + TelegramMessages.day(day) + " could not be read: " + str(list.get("message")));
        if (alreadyPosted("telegram:daily:" + day + ":"))
            return result(0, 0, "The list for " + TelegramMessages.day(day) + " was already posted. It is never posted twice.");
        List<StockLine> stocks = new ArrayList<>();
        for (Map<String, Object> r : rows(list))
            stocks.add(new StockLine(str(r.get("company_name")), str(r.get("symbol")), str(r.get("entry_time")), dbl(r.get("entry_price"))));
        List<String> parts = TelegramMessages.daily(str(s.get("opening_note")), day, stocks, bool(s.get("post_when_empty")));
        Map<String, Object> out = postParts(actor, "TELEGRAM_DAILY", "Daily alert " + TelegramMessages.day(day), "telegram:daily:" + day + ":", parts,
            parts.isEmpty() ? "No stock qualified on " + TelegramMessages.day(day) + ". Nothing posted (\"Post when no stock qualifies\" is off)."
                            : sentWord() + " the list for " + TelegramMessages.day(day) + ": " + stocks.size() + " stock(s) in " + parts.size() + " message(s).");
        audit.record(actor, "TELEGRAM_DAILY_RUN", "telegram_alerts", null, "Daily alert " + day, null,
            Map.of("by", actor == null ? "schedule" : "button", "day", day.toString(), "stocks", stocks.size(), "messages", out.get("posted"),
                   "lag_days", c.lagDays()));
        return out;
    }

    /** @param actor null when the schedule runs it. */
    public Map<String, Object> runWeekly(User actor) {
        Map<String, Object> s = requireConnected();
        DataLagService.Cutoff c = lag.cutoff(DataLagService.Scope.PLATFORM);
        LocalDate ref = c.lagDays() > 0 ? c.cutOff() : LocalDate.now(DateUtil.IST);
        LocalDate friday = ref.with(TemporalAdjusters.previousOrSame(DayOfWeek.FRIDAY));
        LocalDate from = friday.minusDays(11), to = friday.minusDays(7);   // Monday to Friday of the week before
        if (alreadyPosted("telegram:weekly:" + friday + ":"))
            return result(0, 0, "The report for Friday " + TelegramMessages.day(friday) + " was already posted. It is never posted twice.");
        LocalDate closeDay = lastTradingDayOnOrBefore(friday);

        // The days whose daily alert actually went out, read back from the outbox; their stocks from the stored freeze.
        List<String> days = jdbc.queryForList("SELECT DISTINCT split_part(dedupe_key, ':', 3) AS d FROM notification_delivery_log "
            + "WHERE channel = ? AND notification_type = 'TELEGRAM_DAILY' AND status = 'SENT' AND demo = ? AND dedupe_key LIKE 'telegram:daily:%' "
            + "AND split_part(dedupe_key, ':', 3) BETWEEN ? AND ? ORDER BY 1", String.class, CHANNEL, sender.demo(), from.toString(), to.toString());
        List<Map<String, Object>> alerted = new ArrayList<>();
        for (String d : days) {
            for (Map<String, Object> r : rows(tracker.finalizedListFor(null, null, StockTrackerService.STRATEGY_VOLUME, 1, d))) {
                Map<String, Object> a = new HashMap<>(r);
                a.put("_day", d);
                alerted.add(a);
            }
        }
        Map<String, DataView.Close> closes = lag.closesOnOrBefore(alerted.stream().map(a -> str(a.get("symbol"))).toList(), closeDay);
        List<WeeklyLine> lines = new ArrayList<>();
        for (Map<String, Object> a : alerted) {
            String sym = str(a.get("symbol"));
            DataView.Close cl = closes.get(sym.trim().toUpperCase(Locale.ROOT));
            lines.add(new WeeklyLine(str(a.get("company_name")), sym, LocalDate.parse(str(a.get("_day"))), dbl(a.get("entry_price")),
                cl == null ? null : cl.price(), cl == null ? null : parseDay(cl.tradeDate())));
        }
        List<String> parts = TelegramMessages.weekly(str(s.get("opening_note")), from, to, closeDay, lines, bool(s.get("post_when_empty")));
        Map<String, Object> out = postParts(actor, "TELEGRAM_WEEKLY", "Weekly report " + TelegramMessages.day(friday), "telegram:weekly:" + friday + ":", parts,
            parts.isEmpty() ? "No stock was alerted from " + TelegramMessages.day(from) + " to " + TelegramMessages.day(to) + ". Nothing posted (\"Post when no stock qualifies\" is off)."
                            : sentWord() + " the weekly report: " + lines.size() + " stock(s) alerted " + TelegramMessages.day(from) + " to " + TelegramMessages.day(to)
                              + ", close of " + TelegramMessages.day(closeDay) + ".");
        audit.record(actor, "TELEGRAM_WEEKLY_RUN", "telegram_alerts", null, "Weekly report " + friday, null,
            Map.of("by", actor == null ? "schedule" : "button", "friday", friday.toString(), "stocks", lines.size(), "messages", out.get("posted"),
                   "lag_days", c.lagDays()));
        return out;
    }

    /**
     * Posts a Qualified Stocks strategy's messages for its owner to one channel. Parts already posted
     * (same strategy, same day) are skipped, never posted twice.
     */
    public Map<String, Object> postParts(Target target, long ownerId, String type, String subject, String keyPrefix, List<String> parts) {
        int posted = 0, skipped = 0;
        for (int i = 0; i < parts.size(); i++) {
            Long id = postTo(target, ownerId, type, subject + (parts.size() > 1 ? " (" + (i + 1) + "/" + parts.size() + ")" : ""), parts.get(i), keyPrefix + (i + 1), false);
            if (id == null) skipped++; else posted++;
        }
        Map<String, Object> out = result(posted, skipped, posted == 0 && skipped > 0
            ? "Already posted today for this strategy; it is never posted twice."
            : sentWord() + " to the " + target.label() + ": " + posted + " message(s)" + (skipped > 0 ? ", " + skipped + " already posted today" : "") + ".");
        out.put("demo", sender.demo());
        return out;
    }

    public boolean alreadyPostedPrefix(String prefix) { return alreadyPosted(prefix); }

    public boolean demoMode() { return sender.demo(); }

    // ── Live sending and institute channels ─────────────────────────────────────

    public Map<String, Object> setLive(User actor, boolean on) {
        if (on && !platformTarget().connected() && jdbc.queryForObject("SELECT COUNT(*) FROM telegram_institute_channel", Long.class) == 0)
            throw new IllegalArgumentException("Save a bot token and chat ID first, then switch live sending on.");
        jdbc.update("UPDATE telegram_alert_settings SET live_on = ?, updated_by = ?, updated_at = now() WHERE id = 1", on, actor.getId());
        if (sender instanceof com.traderakshak.service.telegram.RoutingTelegramSender r) r.forget();
        audit.record(actor, on ? "TELEGRAM_LIVE_ON" : "TELEGRAM_LIVE_OFF", "telegram_alerts", 1L, "Telegram live sending", null,
            Map.of("live_on", on));
        return settings();
    }

    /** Every institute and whether it has a channel. Never a token: only its last four characters. */
    public List<Map<String, Object>> instituteChannels(Long onlyInstitute) {
        return jdbc.queryForList("SELECT i.id AS institution_id, i.name, c.chat_id, c.channel_link, "
            + "CASE WHEN c.token_last4 IS NOT NULL THEN '••••' || c.token_last4 END AS token_hint, c.updated_at "
            + "FROM institutions i LEFT JOIN telegram_institute_channel c ON c.institution_id = i.id "
            + "WHERE i.id <> 1 AND (CAST(? AS BIGINT) IS NULL OR i.id = ?) ORDER BY i.name", onlyInstitute, onlyInstitute);
    }

    public List<Map<String, Object>> saveInstituteChannel(User actor, long instituteId, Map<String, Object> req) {
        if (instituteId == 1) throw new IllegalArgumentException("The platform channel is set at the top of this page.");
        if (jdbc.queryForObject("SELECT COUNT(*) FROM institutions WHERE id = ?", Long.class, instituteId) == 0)
            throw new IllegalArgumentException("No such institute.");
        String token = str(req.get("bot_token")).trim(), chat = str(req.get("chat_id")).trim(), link = str(req.get("channel_link")).trim();
        boolean exists = jdbc.queryForObject("SELECT COUNT(*) FROM telegram_institute_channel WHERE institution_id = ?", Long.class, instituteId) > 0;
        if (!token.isEmpty() && !TOKEN.matcher(token).matches())
            throw new IllegalArgumentException("That does not look like a bot token. BotFather gives one like 123456789:AAH...");
        if (token.isEmpty() && !exists) throw new IllegalArgumentException("Paste the institute's bot token from BotFather.");
        if (!CHAT.matcher(chat).matches())
            throw new IllegalArgumentException("The chat ID is a number (a channel or group starts with -100) or @channelname.");
        if (chat.toLowerCase(java.util.Locale.ROOT).endsWith("bot") && chat.startsWith("@"))
            throw new IllegalArgumentException(chat + " is a bot's username. A bot cannot post to a bot: use the channel's or group's @name (from its t.me link) or its -100 number.");
        if (!link.isEmpty() && !LINK.matcher(link).matches()) throw new IllegalArgumentException("The channel or group link starts with https://t.me/");
        if (token.isEmpty()) {
            jdbc.update("UPDATE telegram_institute_channel SET chat_id = ?, channel_link = ?, updated_by = ?, updated_at = now() WHERE institution_id = ?",
                chat, link.isEmpty() ? null : link, actor.getId(), instituteId);
        } else {
            jdbc.update("INSERT INTO telegram_institute_channel (institution_id, bot_token_enc, token_last4, chat_id, channel_link, updated_by) VALUES (?,?,?,?,?,?) "
                + "ON CONFLICT (institution_id) DO UPDATE SET bot_token_enc = EXCLUDED.bot_token_enc, token_last4 = EXCLUDED.token_last4, "
                + "chat_id = EXCLUDED.chat_id, channel_link = EXCLUDED.channel_link, updated_by = EXCLUDED.updated_by, updated_at = now()",
                instituteId, cipher.encrypt(token), token.substring(token.length() - 4), chat, link.isEmpty() ? null : link, actor.getId());
        }
        audit.record(actor, "TELEGRAM_INSTITUTE_CHANNEL_SAVED", "telegram_alerts", instituteId, "Institute Telegram channel", instituteId,
            token.isEmpty() ? Map.of("chat_id", chat) : Map.of("chat_id", chat, "bot_replaced", true));
        return instituteChannels(null);
    }

    public List<Map<String, Object>> removeInstituteChannel(User actor, long instituteId) {
        jdbc.update("DELETE FROM telegram_institute_channel WHERE institution_id = ?", instituteId);
        audit.record(actor, "TELEGRAM_INSTITUTE_CHANNEL_REMOVED", "telegram_alerts", instituteId, "Institute Telegram channel", instituteId, Map.of());
        return instituteChannels(null);
    }

    private Map<String, Object> postParts(User actor, String type, String subject, String keyPrefix, List<String> parts, String message) {
        int posted = 0, skipped = 0;
        for (int i = 0; i < parts.size(); i++) {
            Long id = post(actor, type, subject + (parts.size() > 1 ? " (" + (i + 1) + "/" + parts.size() + ")" : ""), parts.get(i), keyPrefix + (i + 1), false);
            if (id == null) skipped++; else posted++;
        }
        return result(posted, skipped, message);
    }

    /** Stores the message in the outbox and tries it once. null when that part was already posted. */
    Long post(User actor, String type, String subject, String text, String dedupeKey, boolean simulateFailure) {
        return postTo(platformTarget(), actor != null ? actor.getId() : firstSuperAdmin(), type, subject, text, dedupeKey, simulateFailure);
    }

    /**
     * Where a post goes: the platform channel (telegram_alert_settings) or one institute's channel
     * (telegram_institute_channel). The outbox row keeps which, so a retry goes to the same place.
     */
    public record Target(String kind, Long instituteId, String tokenEnc, String chatId, String label) {
        public boolean connected() { return notBlank(tokenEnc) && notBlank(chatId); }
    }

    public Target platformTarget() {
        Map<String, Object> s = row();
        return new Target("PLATFORM", null, (String) s.get("bot_token_enc"), (String) s.get("chat_id"), "Platform channel");
    }

    /** null when that institute has no channel saved. */
    public Target instituteTarget(long instituteId) {
        return jdbc.queryForList("SELECT c.bot_token_enc, c.chat_id, i.name FROM telegram_institute_channel c JOIN institutions i ON i.id = c.institution_id "
                + "WHERE c.institution_id = ?", instituteId).stream().findFirst()
            .map(r -> new Target("INSTITUTE", instituteId, (String) r.get("bot_token_enc"), (String) r.get("chat_id"), r.get("name") + " channel"))
            .orElse(null);
    }

    Long postTo(Target target, long ownerId, String type, String subject, String text, String dedupeKey, boolean simulateFailure) {
        if (dedupeKey != null && alreadyPosted(dedupeKey)) return null;
        Long id;
        try {
            id = jdbc.queryForObject("INSERT INTO notification_delivery_log (user_id, channel, notification_type, subject, message, recipient, status, "
                    + "category, dedupe_key, attempts, created_at, institute_id, telegram_target, demo) VALUES (?,?,?,?,?,?,'SENDING','DATA',?,0,?,?,?,?) RETURNING id", Long.class,
                ownerId, CHANNEL, type, subject, text, target.chatId(), dedupeKey, DateUtil.now(), target.instituteId(), target.kind(), sender.demo());
        } catch (DuplicateKeyException twice) {
            return null;
        }
        if (simulateFailure) simulatedFailures.add(id);
        attempt(id, text, 0);
        return id;
    }

    /** The channel an outbox row was meant for, read again at each try (a replaced token is picked up). */
    private Target targetOf(long id) {
        Map<String, Object> r = jdbc.queryForList("SELECT telegram_target, institute_id FROM notification_delivery_log WHERE id = ?", id).stream().findFirst().orElse(Map.of());
        if ("INSTITUTE".equals(r.get("telegram_target")) && r.get("institute_id") instanceof Number n) {
            Target t = instituteTarget(n.longValue());
            return t != null ? t : new Target("INSTITUTE", n.longValue(), null, null, "Institute channel");
        }
        return platformTarget();
    }

    private void attempt(long id, String text, int attemptsBefore) {
        Target t = targetOf(id);
        TelegramSender.Result r;
        if (simulatedFailures.contains(id)) r = TelegramSender.Result.fail("Demo: this post was asked to fail.");
        else if (!t.connected()) r = TelegramSender.Result.fail(t.label() + " is not connected.");
        else {
            try { r = sender.send(cipher.decrypt(t.tokenEnc()), t.chatId(), text); }
            catch (Exception e) { r = TelegramSender.Result.fail(e.getClass().getSimpleName()); }
        }
        int tries = attemptsBefore + 1;
        if (r.ok()) {
            // demo: stored in the outbox only, so the history never calls an outbox-only post "sent to Telegram"
            jdbc.update("UPDATE notification_delivery_log SET status = 'SENT', attempts = ?, error_message = NULL, next_attempt_at = NULL, sent_at = ?, demo = ? WHERE id = ?",
                tries, DateUtil.now(), sender.demo(), id);
        } else if (tries <= RETRIES) {
            jdbc.update("UPDATE notification_delivery_log SET status = 'RETRYING', attempts = ?, error_message = ?, next_attempt_at = ? WHERE id = ?",
                tries, cut(r.error()), java.sql.Timestamp.from(Instant.now().plus(Duration.ofMinutes(RETRY_MIN[tries - 1]))), id);
        } else {
            jdbc.update("UPDATE notification_delivery_log SET status = 'FAILED', attempts = ?, error_message = ?, next_attempt_at = NULL WHERE id = ?",
                tries, cut(r.error()), id);
            simulatedFailures.remove(id);
            tellSuperAdmins(id, r.error());
        }
    }

    private void tellSuperAdmins(long id, String error) {
        try {
            String type = jdbc.queryForObject("SELECT subject FROM notification_delivery_log WHERE id = ?", String.class, id);
            notices.notify(jdbc.queryForList("SELECT id FROM users WHERE status = 'active' AND role_code = 'SUPER_ADMIN' ORDER BY id LIMIT 20", Long.class),
                "DATA_TELEGRAM_FAILED", "Telegram post failed",
                "\"" + type + "\" could not be posted after " + RETRIES + " retries: " + String.valueOf(cut(error)).replaceAll("[.\\s]+$", "") + ". It can be run again from Telegram alerts.",
                "/admin/telegram-alerts", "telegram:failed:" + id);
        } catch (Exception e) {
            log.warn("[Telegram] Could not tell the Super Admins about failed post #{}: {}", id, e.getMessage());
        }
    }

    // ── Schedules ───────────────────────────────────────────────────────────────

    /** Retries that are due. The email/SMS queue never touches these rows (status RETRYING, channel TELEGRAM). */
    @Scheduled(initialDelay = 60_000, fixedDelay = 30_000)
    public void retryDue() {
        try {
            for (Map<String, Object> r : jdbc.queryForList("SELECT id, message, attempts FROM notification_delivery_log "
                    + "WHERE channel = ? AND status = 'RETRYING' AND next_attempt_at <= now() ORDER BY next_attempt_at LIMIT 20", CHANNEL)) {
                long id = ((Number) r.get("id")).longValue();
                // Claim it, so two runs never send the same row.
                if (jdbc.update("UPDATE notification_delivery_log SET status = 'SENDING', next_attempt_at = NULL WHERE id = ? AND status = 'RETRYING'", id) == 1)
                    attempt(id, str(r.get("message")), ((Number) r.get("attempts")).intValue());
            }
        } catch (Exception e) {
            log.warn("[Telegram] Retry run failed: {}", e.getMessage());
        }
    }

    /**
     * Polls for what is due rather than firing at one clock time, so a server that was asleep or
     * restarting at 15:40 or 20:00 still posts once it is back the same day (memory: machine sleep kills
     * cron jobs). The dedupe keys keep it to once.
     */
    @Scheduled(initialDelay = 120_000, fixedDelay = 300_000)
    public void tick() {
        try {
            Map<String, Object> s = row();
            if (!connected(s)) return;
            ZonedDateTime now = ZonedDateTime.now(DateUtil.IST);
            LocalDate today = now.toLocalDate();
            if (bool(s.get("daily_on")) && !today.equals(dailyCheckedFor) && calendar.isTradingDay(today) && !now.toLocalTime().isBefore(DAILY_AT)) {
                try { log.info("[Telegram] Daily alert: {}", runDaily(null).get("message")); dailyCheckedFor = today; }
                catch (IllegalStateException notReady) { log.info("[Telegram] Daily alert not posted yet: {}", notReady.getMessage()); }
            }
            LocalDate friday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.FRIDAY));
            // From Friday 20:00 until Sunday night, once.
            boolean weeklyDue = !friday.equals(weeklyCheckedFor) && !now.isBefore(friday.atTime(WEEKLY_AT).atZone(DateUtil.IST))
                && today.isBefore(friday.plusDays(3));
            if (bool(s.get("weekly_on")) && weeklyDue) {
                try { log.info("[Telegram] Weekly report: {}", runWeekly(null).get("message")); weeklyCheckedFor = friday; }
                catch (IllegalStateException notReady) { log.info("[Telegram] Weekly report not posted: {}", notReady.getMessage()); }
            }
        } catch (Exception e) {
            log.warn("[Telegram] Schedule check failed: {}", e.getMessage());
        }
    }

    // ── History ─────────────────────────────────────────────────────────────────

    public List<Map<String, Object>> history(int limit) {
        return jdbc.queryForList("SELECT id, notification_type, subject, message, status, attempts, error_message, created_at, sent_at, next_attempt_at, telegram_target, demo "
            + "FROM notification_delivery_log WHERE channel = ? ORDER BY id DESC LIMIT ?", CHANNEL, Math.max(1, Math.min(limit, 200)));
    }

    // ── Helpers ─────────────────────────────────────────────────────────────────

    private Map<String, Object> requireConnected() {
        Map<String, Object> s = row();
        if (!connected(s)) throw new IllegalStateException("Telegram is not connected. Save a bot token and chat ID first.");
        return s;
    }

    /**
     * Posted already in the current mode. A demo post (stored in the outbox only) never stops the real post of
     * the same list once live sending is on; demo posts stop only a second demo post (V117).
     */
    private boolean alreadyPosted(String keyOrPrefix) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM notification_delivery_log WHERE channel = ? AND status <> 'FAILED' AND demo = ? AND "
            + (keyOrPrefix.endsWith(":") ? "dedupe_key LIKE ?" : "dedupe_key = ?"), Long.class, CHANNEL, sender.demo(),
            keyOrPrefix.endsWith(":") ? keyOrPrefix + "%" : keyOrPrefix);
        return n != null && n > 0;
    }

    private LocalDate lastTradingDayOnOrBefore(LocalDate d) {
        for (int i = 0; i < 15; i++, d = d.minusDays(1)) if (calendar.isTradingDay(d)) return d;
        return d;
    }

    private Long firstSuperAdmin() {
        return jdbc.queryForList("SELECT id FROM users WHERE role_code = 'SUPER_ADMIN' ORDER BY id LIMIT 1", Long.class).stream().findFirst().orElse(1L);
    }

    private String sentWord() { return sender.demo() ? "Demo mode: stored in the outbox (not sent to Telegram)" : "Posted"; }

    private static Map<String, Object> result(int posted, int skipped, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("posted", posted);
        m.put("skipped", skipped);
        m.put("message", message);
        return m;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Map<String, Object> list) {
        Object t = list == null ? null : list.get("top10");
        return t instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
    }

    private static void diff(Map<String, Object> out, String key, Object before, Object after) {
        if (!Objects.equals(before == null ? null : String.valueOf(before), after == null ? null : String.valueOf(after)))
            out.put(key, Map.of("from", before == null ? "" : before, "to", after == null ? "" : after));
    }

    private static LocalDate parseDay(String s) {
        try { return s == null || s.length() < 10 ? null : LocalDate.parse(s.substring(0, 10)); } catch (Exception e) { return null; }
    }

    private static boolean notBlank(Object o) { return o != null && !o.toString().isBlank(); }
    private static String str(Object o) { return o == null ? "" : o.toString(); }
    private static boolean bool(Object o) { return o instanceof Boolean b ? b : o != null && "true".equalsIgnoreCase(o.toString()); }
    private static Double dbl(Object o) {
        if (o instanceof Number n) return n.doubleValue();
        try { return o == null ? null : Double.valueOf(o.toString()); } catch (NumberFormatException e) { return null; }
    }
    private static String cut(String s) { return s == null ? null : s.length() > 500 ? s.substring(0, 500) : s; }
}
