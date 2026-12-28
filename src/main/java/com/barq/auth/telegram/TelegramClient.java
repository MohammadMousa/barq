package com.barq.auth.telegram;

import com.barq.integration.Integrations;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.util.Map;

// The calls to Telegram's Bot API. The bot token is part of every address, and the HTTP library puts the address into
// its error messages, so no error from it is ever logged, kept as a cause or passed on: only its kind.
@Component
public class TelegramClient {

    public static class TelegramException extends RuntimeException {
        private final int status;

        TelegramException(String message) {
            this(message, 0);
        }

        TelegramException(String message, int status) {
            super(message);
            this.status = status;
        }

        // Telegram refused this chat: the person blocked the bot or deleted the chat or account.
        public boolean chatGone() {
            return status == 400 || status == 403;
        }
    }

    private static final int LONG_POLL_SECONDS = 25;

    private final RestTemplate http;
    private volatile String token;
    private volatile String apiUrl;
    private volatile String botName;

    public TelegramClient(@Value("${barq.telegram.bot-token:}") String token,
                          @Value("${barq.telegram.api-url:https://api.telegram.org}") String apiUrl) {
        this.token = token == null ? "" : token.trim();
        this.apiUrl = apiUrl.replaceAll("/+$", "");
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(10));
        factory.setReadTimeout(Duration.ofSeconds(LONG_POLL_SECONDS + 10));
        this.http = new RestTemplate(factory);
    }

    // Telegram sign-in is on exactly when the server has a bot token.
    public boolean enabled() {
        return !token.isEmpty();
    }

    // The bot's user name, for the link the app opens. Asked once.
    public String botName() {
        String name = botName;
        if (name == null) {
            name = call("getMe", Map.of(), 2, true).path("username").asText("");
            if (name.isEmpty()) throw new TelegramException("Telegram gave no bot name");
            botName = name;
        }
        return name;
    }

    // Waits up to LONG_POLL_SECONDS for new messages. offset: one past the last update handled.
    public JsonNode updates(long offset, boolean wait) {
        return call("getUpdates", Map.of("offset", offset, "timeout", wait ? LONG_POLL_SECONDS : 0, "allowed_updates", java.util.List.of("message")), 1, false);
    }

    public void send(long chatId, String text, Map<String, Object> replyMarkup) {
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("chat_id", chatId);
        body.put("text", text);
        if (replyMarkup != null) body.put("reply_markup", replyMarkup);
        call("sendMessage", body, 1, true);   // sending twice would show the message twice
    }

    // logged: the long poll runs every 25 seconds and would fill the log, so it is the one call kept out of the shared wrapper.
    private JsonNode call(String method, Map<String, Object> body, int attempts, boolean logged) {
        try {
            return logged ? Integrations.call("telegram", method, attempts, () -> once(method, body)) : once(method, body);
        } catch (Integrations.CallFailed e) {
            throw new TelegramException("Telegram " + method + " failed: " + e.category() + (e.httpStatus() == null ? "" : " " + e.httpStatus()),
                e.httpStatus() == null ? 0 : e.httpStatus());
        }
    }

    // No error from the HTTP library leaves here with its cause: the address holds the token.
    private JsonNode once(String method, Map<String, Object> body) {
        JsonNode answer;
        try {
            answer = http.postForObject(apiUrl + "/bot" + token + "/" + method, body, JsonNode.class);
        } catch (RuntimeException e) {
            throw Integrations.failureWithoutCause("telegram", method, e);
        }
        if (answer == null || !answer.path("ok").asBoolean(false))
            throw new Integrations.CallFailed("telegram", method, Integrations.Category.BAD_RESPONSE, null, null);
        return answer.path("result");
    }
}
