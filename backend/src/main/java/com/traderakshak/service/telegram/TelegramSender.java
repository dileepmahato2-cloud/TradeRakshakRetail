package com.traderakshak.service.telegram;

/**
 * Sends one text message to one Telegram chat. The screens and TelegramAlertService only ever call
 * this, so the demo implementation can be replaced by a real Bot API call without changing either:
 * add a {@code @Primary} bean that POSTs to {@code https://api.telegram.org/bot<token>/sendMessage}
 * with {@code chat_id} and {@code text}, and returns {@link Result#fail} on any non-200 answer.
 */
public interface TelegramSender {

    /** @param botToken the decrypted token; never logged. */
    Result send(String botToken, String chatId, String text);

    /** True while no real message leaves the server. The screen says so. */
    boolean demo();

    record Result(boolean ok, String error) {
        public static Result sent() { return new Result(true, null); }
        public static Result fail(String why) { return new Result(false, why); }
    }
}
