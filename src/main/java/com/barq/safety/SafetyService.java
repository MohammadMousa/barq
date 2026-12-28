package com.barq.safety;

import com.barq.audit.AuditService;
import com.barq.auth.Role;
import com.barq.auth.telegram.TelegramClient;
import com.barq.common.ApiException;
import com.barq.integration.email.EmailService;
import com.barq.integration.email.EmailTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

// What keeps people safe on a trip: a link to follow it, and an alarm that reaches the administrators.
@Service
public class SafetyService {

    private static final Logger log = LoggerFactory.getLogger(SafetyService.class);
    private static final List<String> RUNNING = List.of("DRIVER_ASSIGNED", "DRIVER_EN_ROUTE", "DRIVER_ARRIVED", "IN_PROGRESS");

    private final JdbcTemplate jdbc;
    private final AuditService audit;
    private final EmailService email;
    private final TelegramClient telegram;
    private final long alertChat;
    private final String publicUrl;
    private final SecureRandom random = new SecureRandom();
    private final ExecutorService background = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "sos-alert");
        t.setDaemon(true);
        return t;
    });

    public SafetyService(JdbcTemplate jdbc, AuditService audit, EmailService email, TelegramClient telegram,
                         @Value("${barq.telegram.alert-chat-id:}") String alertChat,
                         @Value("${barq.public-url:http://localhost:8083}") String publicUrl) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.email = email;
        this.telegram = telegram;
        long chat = 0;
        try {
            chat = alertChat == null || alertChat.isBlank() ? 0 : Long.parseLong(alertChat.trim());
        } catch (NumberFormatException e) {
            log.warn("barq.telegram.alert-chat-id is not a number; SOS alerts will not go to Telegram");
        }
        this.alertChat = chat;
        this.publicUrl = publicUrl.replaceAll("/+$", "");
    }

    // ── sharing ──────────────────────────────────────────────────────────────

    // The customer's own running trip. The same link is given again if one exists.
    public Map<String, Object> share(long customerId, long tripId) {
        var rows = jdbc.queryForList("SELECT status FROM trips WHERE id = ? AND customer_id = ?", tripId, customerId);
        if (rows.isEmpty()) throw new ApiException(404, "NOT_FOUND", "No such trip");
        if (!RUNNING.contains((String) rows.get(0).get("status"))) throw new ApiException(409, "WRONG_STATE", "The trip is over");
        var existing = jdbc.queryForList("SELECT token FROM trip_shares WHERE trip_id = ?", String.class, tripId);
        String token;
        if (!existing.isEmpty()) {
            token = existing.get(0);
        } else {
            byte[] bytes = new byte[16];
            random.nextBytes(bytes);
            token = HexFormat.of().formatHex(bytes);
            try {
                jdbc.update("INSERT INTO trip_shares (token, trip_id) VALUES (?,?)", token, tripId);
            } catch (DuplicateKeyException e) {
                token = jdbc.queryForObject("SELECT token FROM trip_shares WHERE trip_id = ?", String.class, tripId);
            }
        }
        return Map.of("token", token, "url", publicUrl + "/api/public/track/" + token);
    }

    // What the person with the link sees: where the trip is, nothing about money or the customer. It stops a while after the trip.
    public Map<String, Object> followed(String token) {
        var rows = token == null || !token.matches("[0-9a-f]{32}") ? List.<Map<String, Object>>of() : jdbc.queryForList(
            "SELECT t.status, t.completed_at, r.pickup_address, r.dropoff_address, r.dropoff_lat, r.dropoff_lng, " +
            "u.full_name AS driverName, p.vehicle_make, p.vehicle_model, p.vehicle_color, p.plate, " +
            "d.lat, d.lng, d.updated_at AS seenAt " +
            "FROM trip_shares s JOIN trips t ON t.id = s.trip_id JOIN ride_requests r ON r.id = t.request_id " +
            "JOIN users u ON u.id = t.driver_id JOIN driver_profiles p ON p.user_id = t.driver_id " +
            "LEFT JOIN driver_presence d ON d.driver_id = t.driver_id " +
            "WHERE s.token = ? AND (t.status NOT IN ('COMPLETED','CANCELLED') OR " +
            "COALESCE(t.completed_at, s.created_at) > CURRENT_TIMESTAMP(3) - INTERVAL 1 HOUR)", token);
        if (rows.isEmpty()) throw new ApiException(404, "NOT_FOUND", "This link is no longer active");
        var r = rows.get(0);
        boolean running = RUNNING.contains((String) r.get("status"));
        var out = new LinkedHashMap<String, Object>();
        out.put("status", r.get("status"));
        out.put("driverFirstName", firstName((String) r.get("driverName")));
        out.put("vehicle", String.join(" ", (String) r.get("vehicle_color"), (String) r.get("vehicle_make"), (String) r.get("vehicle_model")));
        out.put("plate", r.get("plate"));
        out.put("pickupAddress", r.get("pickup_address"));
        out.put("dropoffAddress", r.get("dropoff_address"));
        out.put("dropoffLat", r.get("dropoff_lat"));
        out.put("dropoffLng", r.get("dropoff_lng"));
        // The driver's position is shown only while the trip runs.
        out.put("lat", running ? r.get("lat") : null);
        out.put("lng", running ? r.get("lng") : null);
        out.put("seenAt", running ? r.get("seenAt") : null);
        return out;
    }

    static String firstName(String full) {
        if (full == null || full.isBlank()) return "";
        return full.trim().split("\\s+")[0];
    }

    // ── SOS ──────────────────────────────────────────────────────────────────

    public Map<String, Object> sos(Role role, long userId, long tripId, BigDecimal lat, BigDecimal lng) {
        if (role != Role.CUSTOMER && role != Role.DRIVER) throw new ApiException(403, "FORBIDDEN", "Not allowed");
        if ((lat == null) != (lng == null) || lat != null && (lat.abs().compareTo(BigDecimal.valueOf(90)) > 0
                || lng.abs().compareTo(BigDecimal.valueOf(180)) > 0)) throw ApiException.invalid("The position is not valid");
        var rows = jdbc.queryForList("SELECT status FROM trips WHERE id = ? AND " + (role == Role.CUSTOMER ? "customer_id" : "driver_id") + " = ?",
            tripId, userId);
        if (rows.isEmpty()) throw new ApiException(404, "NOT_FOUND", "No such trip");
        if (!RUNNING.contains((String) rows.get(0).get("status"))) throw new ApiException(409, "WRONG_STATE", "The trip is over");
        long id;
        boolean fresh = true;
        try {
            jdbc.update("INSERT INTO sos_alerts (trip_id, raised_by, role, lat, lng) VALUES (?,?,?,?,?)", tripId, userId, role.name(), lat, lng);
            id = jdbc.queryForObject("SELECT MAX(id) FROM sos_alerts WHERE trip_id = ? AND raised_by = ?", Long.class, tripId, userId);
        } catch (DuplicateKeyException e) {
            fresh = false;
            id = jdbc.queryForObject("SELECT id FROM sos_alerts WHERE trip_id = ? AND raised_by = ? AND status = 'OPEN'", Long.class, tripId, userId);
        }
        if (fresh) {
            audit.record(userId, "SOS_RAISED", AuditService.Subject.TRIP, tripId);
            announce(id, role, tripId, lat, lng);
        }
        return Map.of("id", id);
    }

    // Email and Telegram, off the request: a slow mail server must not hold up the alarm's answer, and nothing here may throw.
    private void announce(long id, Role role, long tripId, BigDecimal lat, BigDecimal lng) {
        String where = lat == null ? "unknown" : "https://www.openstreetmap.org/?mlat=" + lat.toPlainString() + "&mlon=" + lng.toPlainString() + "#map=17/" + lat.toPlainString() + "/" + lng.toPlainString();
        background.execute(() -> {
            try {
                email.toAdmins(EmailTemplate.SOS_ALERT, Map.of("alertId", id, "tripId", tripId, "who", role.name().toLowerCase(), "whoAr", role == Role.DRIVER ? "السائق" : "العميل", "where", where));
            } catch (RuntimeException e) {
                log.warn("SOS email failed: {}", e.getClass().getSimpleName());
            }
            if (alertChat != 0 && telegram.enabled()) {
                try {
                    telegram.send(alertChat, "SOS " + id + ": the " + role.name().toLowerCase() + " on trip " + tripId + " asked for help. " + where, null);
                } catch (RuntimeException e) {
                    log.warn("SOS Telegram message failed: {}", e.getMessage());
                }
            }
        });
    }

    public List<Map<String, Object>> alerts(boolean onlyOpen) {
        return jdbc.queryForList("SELECT a.id, a.trip_id AS tripId, a.role, a.lat, a.lng, a.status, a.note, a.created_at AS createdAt, " +
            "a.resolved_at AS resolvedAt, u.full_name AS name, u.phone, c.full_name AS customerName, c.phone AS customerPhone, " +
            "d.full_name AS driverName, d.phone AS driverPhone, p.plate " +
            "FROM sos_alerts a JOIN users u ON u.id = a.raised_by JOIN trips t ON t.id = a.trip_id " +
            "JOIN users c ON c.id = t.customer_id JOIN users d ON d.id = t.driver_id JOIN driver_profiles p ON p.user_id = t.driver_id " +
            (onlyOpen ? "WHERE a.status = 'OPEN' " : "") + "ORDER BY a.id DESC LIMIT 200");
    }

    public void resolve(long adminId, long id, String note) {
        String text = note == null || note.isBlank() ? null : note.trim();
        if (text != null && text.length() > 255) throw ApiException.invalid("note is too long");
        if (jdbc.queryForList("SELECT 1 FROM sos_alerts WHERE id = ?", id).isEmpty()) throw new ApiException(404, "NOT_FOUND", "No such alert");
        if (jdbc.update("UPDATE sos_alerts SET status = 'RESOLVED', note = ?, resolved_by = ?, resolved_at = CURRENT_TIMESTAMP(3) " +
                "WHERE id = ? AND status = 'OPEN'", text, adminId, id) > 0)
            audit.record(adminId, "SOS_RESOLVED", AuditService.Subject.TRIP,
                jdbc.queryForObject("SELECT trip_id FROM sos_alerts WHERE id = ?", Long.class, id));
    }
}
