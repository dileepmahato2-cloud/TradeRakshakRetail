package com.traderakshak.service.telegram;

import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * What every Telegram post goes through: the demo sender (outbox only) until the Super Admin switches
 * "Live sending" on in Telegram alerts (telegram_alert_settings.live_on, V113), then the Bot API.
 * The switch is read at most every 5 seconds.
 */
@Primary
@Component
public class RoutingTelegramSender implements TelegramSender {

    private final DemoTelegramSender demo;
    private final BotApiTelegramSender live;
    private final JdbcTemplate jdbc;
    private volatile long readAt;
    private volatile boolean liveOn;

    public RoutingTelegramSender(DemoTelegramSender demo, BotApiTelegramSender live, JdbcTemplate jdbc) {
        this.demo = demo;
        this.live = live;
        this.jdbc = jdbc;
    }

    public boolean liveOn() {
        long now = System.currentTimeMillis();
        if (now - readAt > 5_000) {
            try {
                liveOn = Boolean.TRUE.equals(jdbc.queryForObject("SELECT live_on FROM telegram_alert_settings WHERE id = 1", Boolean.class));
            } catch (Exception e) {
                liveOn = false;
            }
            readAt = now;
        }
        return liveOn;
    }

    /** After the switch is saved, so the next post follows it at once. */
    public void forget() { readAt = 0; }

    @Override
    public Result send(String botToken, String chatId, String text) {
        return liveOn() ? live.send(botToken, chatId, text) : demo.send(botToken, chatId, text);
    }

    @Override
    public boolean demo() { return !liveOn(); }
}
