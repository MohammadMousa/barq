package com.barq.auth.telegram;

import com.barq.notify.PushProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

// Sends a notification to the chat the user linked when signing in.
@Component
public class TelegramPush implements PushProvider {

    private final TelegramClient telegram;
    private final JdbcTemplate jdbc;

    public TelegramPush(TelegramClient telegram, JdbcTemplate jdbc) {
        this.telegram = telegram;
        this.jdbc = jdbc;
    }

    @Override
    public boolean available() {
        return telegram.enabled();
    }

    @Override
    public Result send(long userId, String text) {
        var chats = jdbc.queryForList("SELECT l.chat_id FROM telegram_links l JOIN users u ON u.phone = l.phone WHERE u.id = ?",
            Long.class, userId);
        if (chats.isEmpty()) return Result.UNREACHABLE;
        try {
            telegram.send(chats.get(0), text, null);
            return Result.SENT;
        } catch (TelegramClient.TelegramException e) {
            return e.chatGone() ? Result.UNREACHABLE : Result.RETRY;
        }
    }
}
