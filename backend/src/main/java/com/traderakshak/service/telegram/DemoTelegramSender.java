package com.traderakshak.service.telegram;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Demo mode: no call to Telegram. The message is "sent" only into the outbox
 * (notification_delivery_log), where the screen shows it in a Telegram-style preview.
 */
@Slf4j
@Component
public class DemoTelegramSender implements TelegramSender {

    @Override
    public Result send(String botToken, String chatId, String text) {
        if (botToken == null || botToken.isBlank()) return Result.fail("No bot token is saved.");
        if (chatId == null || chatId.isBlank()) return Result.fail("No chat ID is saved.");
        log.info("[Telegram] Demo mode: {} characters stored in the outbox for chat {}, not sent.", text.length(), chatId);
        return Result.sent();
    }

    @Override
    public boolean demo() { return true; }
}
