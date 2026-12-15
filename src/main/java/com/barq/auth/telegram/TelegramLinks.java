package com.barq.auth.telegram;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

// Which Telegram chat proved which phone number.
@Component
public class TelegramLinks {

    public record Link(long telegramUser, long chatId, String firstName, String lastName) {}

    private final JdbcTemplate jdbc;

    public TelegramLinks(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Link> find(String phone) {
        return jdbc.query("SELECT telegram_user_id, chat_id, first_name, last_name FROM telegram_links WHERE phone = ?",
            (rs, i) -> new Link(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4)), phone).stream().findFirst();
    }

    // A newer share replaces the old link of the number and of the Telegram account.
    @Transactional
    public void save(String phone, Link link) {
        jdbc.update("DELETE FROM telegram_links WHERE phone = ? OR telegram_user_id = ?", phone, link.telegramUser());
        jdbc.update("INSERT INTO telegram_links (phone, telegram_user_id, chat_id, first_name, last_name) VALUES (?,?,?,?,?)",
            phone, link.telegramUser(), link.chatId(), link.firstName(), link.lastName());
    }

    public void remove(String phone) {
        jdbc.update("DELETE FROM telegram_links WHERE phone = ?", phone);
    }
}
