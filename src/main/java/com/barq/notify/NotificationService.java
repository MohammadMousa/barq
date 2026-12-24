package com.barq.notify;

import com.barq.auth.Role;
import com.barq.config.SettingsRepository;
import com.barq.realtime.Events;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// Notifications are saved with the business change that causes them, so an offline phone misses nothing, and pushed
// afterwards by a scheduled job, so a slow or failing push service never holds up or undoes the change.
@Service
public class NotificationService {

    private final JdbcTemplate jdbc;
    private final SettingsRepository settings;
    private final PushProvider push;
    private final ObjectMapper json;
    private final Events events;

    public NotificationService(JdbcTemplate jdbc, SettingsRepository settings, PushProvider push, ObjectMapper json, Events events) {
        this.events = events;
        this.jdbc = jdbc;
        this.settings = settings;
        this.push = push;
        this.json = json;
    }

    public void customer(long userId, NotificationType type, Object... keysAndValues) {
        add(userId, Role.CUSTOMER, type, keysAndValues);
    }

    public void driver(long userId, NotificationType type, Object... keysAndValues) {
        add(userId, Role.DRIVER, type, keysAndValues);
    }

    // One commit for all of them, however many drivers are near.
    @Transactional
    public void drivers(Iterable<Long> userIds, NotificationType type, Object... keysAndValues) {
        for (long userId : userIds) add(userId, Role.DRIVER, type, keysAndValues);
    }

    private void add(long userId, Role role, NotificationType type, Object[] keysAndValues) {
        Map<String, Object> data = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) data.put((String) keysAndValues[i], keysAndValues[i + 1]);
        try {
            String body = json.writeValueAsString(data);
            var keys = new GeneratedKeyHolder();
            jdbc.update(c -> {
                var st = c.prepareStatement("INSERT INTO notifications (user_id, role, type, data, push) VALUES (?,?,?,?,?)",
                    java.sql.Statement.RETURN_GENERATED_KEYS);
                st.setLong(1, userId);
                st.setString(2, role.name());
                st.setString(3, type.name());
                st.setString(4, body);
                st.setString(5, type.pushed() ? "PENDING" : "NONE");
                return st;
            }, keys);
            // The open app shows it at once; the list and the count come from the API.
            var id = keys.getKey();
            if (role == Role.CUSTOMER) events.customer(userId, "notification.new", "id", id, "kind", type.name(), "data", data);
            else events.driver(userId, "notification.new", "id", id, "kind", type.name(), "data", data);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    public int unread(long userId, Role role) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM notifications WHERE user_id = ? AND role = ? AND read_at IS NULL",
            Integer.class, userId, role.name());
    }

    public Map<String, Object> list(long userId, Role role) {
        var items = jdbc.queryForList("SELECT id, type, data, created_at AS createdAt, read_at IS NULL AS unread " +
            "FROM notifications WHERE user_id = ? AND role = ? ORDER BY id DESC LIMIT 50", userId, role.name());
        for (var item : items) {
            item.put("data", read((String) item.get("data")));
            item.put("unread", ((Number) item.get("unread")).intValue() == 1);
        }
        boolean alerts = jdbc.queryForObject("SELECT telegram_alerts FROM users WHERE id = ?", Boolean.class, userId);
        return Map.of("items", items, "telegramAlerts", alerts,
            "telegramAvailable", push.available() && "true".equals(settings.value("notify_telegram_enabled")));
    }

    // Only up to what the user has seen: anything newer stays unread.
    public void markRead(long userId, Role role, long upToId) {
        jdbc.update("UPDATE notifications SET read_at = CURRENT_TIMESTAMP(3) WHERE user_id = ? AND role = ? AND id <= ? AND read_at IS NULL",
            userId, role.name(), upToId);
    }

    public void setAlerts(long userId, boolean enabled) {
        jdbc.update("UPDATE users SET telegram_alerts = ? WHERE id = ?", enabled, userId);
    }

    private Map<String, Object> read(String data) {
        try {
            return json.readValue(data, new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    // One instance of the server runs this, so a message is not sent twice.
    @Scheduled(fixedDelayString = "${barq.notifications.delay-ms:2000}", initialDelayString = "${barq.notifications.delay-ms:2000}")
    public void deliver() {
        var due = jdbc.queryForList("SELECT n.id, n.user_id, n.type, n.data, n.attempts, u.language, u.telegram_alerts, u.status, " +
            "n.created_at < CURRENT_TIMESTAMP(3) - INTERVAL 10 MINUTE AS stale " +
            "FROM notifications n JOIN users u ON u.id = n.user_id WHERE n.push = 'PENDING' ORDER BY n.id LIMIT 20");
        if (due.isEmpty()) return;
        boolean on = push.available() && "true".equals(settings.value("notify_telegram_enabled"));
        for (var n : due) {
            String outcome = "SKIPPED";
            // An old alert would only mislead, for example about a request long gone.
            if (on && Boolean.TRUE.equals(n.get("telegram_alerts")) && "ACTIVE".equals(n.get("status"))
                    && ((Number) n.get("stale")).intValue() == 0) {
                var result = push.send(((Number) n.get("user_id")).longValue(), text(n));
                if (result == PushProvider.Result.SENT) outcome = "SENT";
                else if (result == PushProvider.Result.RETRY)
                    outcome = ((Number) n.get("attempts")).intValue() >= 2 ? "FAILED" : "PENDING";
            }
            jdbc.update("UPDATE notifications SET push = ?, attempts = attempts + 1 WHERE id = ?", outcome, n.get("id"));
        }
    }

    private String text(Map<String, Object> n) {
        String text = NotificationType.valueOf((String) n.get("type")).text((String) n.get("language"));
        for (var e : read((String) n.get("data")).entrySet()) text = text.replace("{" + e.getKey() + "}", String.valueOf(e.getValue()));
        return "Barq: " + text;
    }
}
