package com.traderakshak.service.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * The real post: Telegram Bot API sendMessage. Used only while "Live sending" is on
 * ({@link RoutingTelegramSender}). The token is part of the address Telegram requires, so neither
 * the address nor an exception message carrying it is ever logged or returned: errors are Telegram's
 * own "description" or the exception's class name.
 */
@Slf4j
@Component
public class BotApiTelegramSender implements TelegramSender {

    static final String API = "https://api.telegram.org/bot";
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final ObjectMapper json = new ObjectMapper();

    @Override
    public Result send(String botToken, String chatId, String text) {
        if (botToken == null || botToken.isBlank()) return Result.fail("No bot token is saved.");
        if (chatId == null || chatId.isBlank()) return Result.fail("No chat ID is saved.");
        String form = "chat_id=" + URLEncoder.encode(chatId, StandardCharsets.UTF_8)
            + "&text=" + URLEncoder.encode(text, StandardCharsets.UTF_8)
            + "&disable_web_page_preview=true";
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(API + botToken + "/sendMessage"))
                .timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build();
            HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() == 200) return Result.sent();
            return Result.fail("Telegram answered " + res.statusCode() + ": " + description(res.body()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Result.fail("Interrupted");
        } catch (Exception e) {
            log.warn("[Telegram] Live post failed: {}", e.getClass().getSimpleName());
            return Result.fail("Telegram could not be reached (" + e.getClass().getSimpleName() + "). Check that the server can open https://api.telegram.org.");
        }
    }

    /** Telegram's reason, e.g. "Bad Request: chat not found" or "Unauthorized". Never the request. */
    String description(String body) {
        try {
            JsonNode n = json.readTree(body);
            String d = n.path("description").asText("");
            return d.isBlank() ? "no reason given" : d.length() > 200 ? d.substring(0, 200) : d;
        } catch (Exception e) {
            return "no reason given";
        }
    }

    @Override
    public boolean demo() { return false; }
}
