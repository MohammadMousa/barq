package com.barq.integration;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.function.Supplier;

// Protection against a webhook delivered twice. The first delivery records the event and runs the work; a repeat finds
// the row and does nothing. If the work fails the row is removed, so the provider's retry is processed.
@Component
public class WebhookEvents {

    private final JdbcTemplate jdbc;

    public WebhookEvents(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // True when this call did the work; false when the event had been received before.
    public boolean once(String provider, String eventKey, Runnable work) {
        String key = eventKey.length() > 100 ? hash(eventKey) : eventKey;
        if (jdbc.update("INSERT IGNORE INTO webhook_events (provider, event_key) VALUES (?,?)", provider, key) == 0) return false;
        try {
            work.run();
            return true;
        } catch (RuntimeException e) {
            jdbc.update("DELETE FROM webhook_events WHERE provider = ? AND event_key = ?", provider, key);
            throw e;
        }
    }

    public static String hash(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // Old rows are only a record; a provider does not repeat an event after a few days.
    public int purgeOlderThanDays(int days) {
        return jdbc.update("DELETE FROM webhook_events WHERE received_at < CURRENT_TIMESTAMP(3) - INTERVAL ? DAY", days);
    }
}
