package com.barq.driver;

import com.barq.notify.NotificationService;
import com.barq.notify.NotificationType;
import com.barq.audit.AuditService;
import com.barq.common.ApiException;
import com.barq.common.Geo;
import com.barq.config.SettingsRepository;
import com.barq.ledger.LedgerService;
import com.barq.realtime.Events;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

// A driver's vehicle, approval and whereabouts.
@Service
public class DriverService {

    public record Vehicle(String type, String make, String model, String color, String plate, Integer seats) {}

    public record Location(Double lat, Double lng, Double accuracy, Double heading) {}

    private final JdbcTemplate jdbc;
    private final SettingsRepository settings;
    private final LedgerService ledger;
    private final AuditService audit;
    private final Events events;

    private final NotificationService notifications;

    public DriverService(JdbcTemplate jdbc, SettingsRepository settings, LedgerService ledger, AuditService audit, Events events,
                         NotificationService notifications) {
        this.notifications = notifications;
        this.jdbc = jdbc;
        this.settings = settings;
        this.ledger = ledger;
        this.audit = audit;
        this.events = events;
    }

    public Map<String, Object> profile(long driverId) {
        var rows = jdbc.queryForList("SELECT status, review_note AS reviewNote, vehicle_type AS type, vehicle_make AS make, vehicle_model AS model, vehicle_color AS color, " +
            "plate, seats FROM driver_profiles WHERE user_id = ?", driverId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    // A new or changed vehicle has to be approved again.
    @Transactional
    public Map<String, Object> saveVehicle(long driverId, Vehicle v) {
        String make = text(v.make(), "make", 60), model = text(v.model(), "model", 60),
            color = text(v.color(), "color", 40), plate = text(v.plate(), "plate", 20);
        if (v.seats() == null || v.seats() < 1 || v.seats() > 8) throw ApiException.invalid("seats must be 1-8");
        String type = v.type() == null ? "CAR" : v.type();
        if (jdbc.queryForList("SELECT 1 FROM vehicle_types WHERE `key` = ? AND enabled", type).isEmpty())
            throw ApiException.invalid("type is not an available vehicle type");
        var old = profile(driverId);
        if (old == null) {
            jdbc.update("INSERT INTO driver_profiles (user_id, vehicle_type, vehicle_make, vehicle_model, vehicle_color, plate, seats) " +
                "VALUES (?,?,?,?,?,?,?)", driverId, type, make, model, color, plate, v.seats());
        } else if (!(type.equals(old.get("type")) && make.equals(old.get("make")) && model.equals(old.get("model")) && color.equals(old.get("color"))
            && plate.equals(old.get("plate")) && v.seats() == ((Number) old.get("seats")).intValue())) {
            if (hasRunningTrip(driverId)) throw new ApiException(409, "TRIP_RUNNING", "Finish the trip first");
            jdbc.update("UPDATE driver_profiles SET vehicle_type = ?, vehicle_make = ?, vehicle_model = ?, vehicle_color = ?, plate = ?, " +
                "seats = ? WHERE user_id = ?", type, make, model, color, plate, v.seats(), driverId);
            backToReview(driverId);
        }
        return profile(driverId);
    }

    // What was approved has changed. A suspension stays a suspension.
    void backToReview(long driverId) {
        if (jdbc.update("UPDATE driver_profiles SET status = 'PENDING', review_note = NULL " +
            "WHERE user_id = ? AND status <> 'SUSPENDED' AND status <> 'PENDING'", driverId) > 0) {
            setOnline(driverId, false, null);
            events.driver(driverId, "profile.updated");
        }
    }

    public void setOnline(long driverId, boolean online, Location location) {
        if (!online) {
            jdbc.update("UPDATE driver_presence SET online = FALSE WHERE driver_id = ?", driverId);
            jdbc.update("UPDATE offers SET status = 'WITHDRAWN' WHERE driver_id = ? AND status = 'PENDING'", driverId);
            return;
        }
        var profile = profile(driverId);
        if (profile == null || !"APPROVED".equals(profile.get("status")))
            throw new ApiException(403, "NOT_APPROVED", "Your account is not approved yet");
        if (ledger.overDebtLimit(driverId))
            throw new ApiException(409, "DEBT_LIMIT", "Settle your commission debt to receive requests");
        if (location == null) throw ApiException.invalid("lat and lng are required");
        save(driverId, location, true);
    }

    // Sent periodically while online or on a trip. Never switches an offline driver online.
    public void move(long driverId, Location location) {
        if (location == null) throw ApiException.invalid("lat and lng are required");
        if (jdbc.queryForList("SELECT 1 FROM driver_presence WHERE driver_id = ?", driverId).isEmpty())
            throw new ApiException(409, "OFFLINE", "Go online first");
        new Geo.Point(location.lat(), location.lng()).checked("location");
        jdbc.update("UPDATE driver_presence SET lat = ?, lng = ?, accuracy_m = ?, heading = ?, updated_at = CURRENT_TIMESTAMP(3) " +
            "WHERE driver_id = ?", location.lat(), location.lng(), location.accuracy(), location.heading(), driverId);
        var trips = jdbc.queryForList("SELECT id, customer_id FROM trips WHERE active_driver = ?", driverId);
        if (trips.isEmpty()) return;
        long tripId = ((Number) trips.get(0).get("id")).longValue();
        // At most one point every 5 seconds is kept.
        jdbc.update("INSERT INTO trip_locations (trip_id, lat, lng) SELECT ?, ?, ? FROM DUAL WHERE NOT EXISTS " +
            "(SELECT 1 FROM trip_locations WHERE trip_id = ? AND created_at > CURRENT_TIMESTAMP(3) - INTERVAL 5 SECOND)",
            tripId, location.lat(), location.lng(), tripId);
        approaching(tripId, ((Number) trips.get(0).get("customer_id")).longValue(), location);
        events.customer(((Number) trips.get(0).get("customer_id")).longValue(), "driver.location",
            "tripId", tripId, "lat", location.lat(), "lng", location.lng(), "heading", location.heading());
    }

    // Told once per trip, when the driver on the way comes close to the pickup point.
    private void approaching(long tripId, long customerId, Location at) {
        if (jdbc.update("UPDATE trips t JOIN ride_requests r ON r.id = t.request_id SET t.approaching_at = CURRENT_TIMESTAMP(3) " +
            "WHERE t.id = ? AND t.status = 'DRIVER_EN_ROUTE' AND t.approaching_at IS NULL " +
            "AND ST_Distance_Sphere(POINT(r.pickup_lng, r.pickup_lat), POINT(?, ?)) <= ?",
            tripId, at.lng(), at.lat(), settings.intValue("approaching_radius_m", 500)) > 0)
            notifications.customer(customerId, NotificationType.DRIVER_APPROACHING, "tripId", tripId);
    }

    private void save(long driverId, Location l, boolean online) {
        new Geo.Point(l.lat(), l.lng()).checked("location");
        jdbc.update("INSERT INTO driver_presence (driver_id, online, lat, lng, accuracy_m, heading, updated_at) " +
            "VALUES (?,?,?,?,?,?, CURRENT_TIMESTAMP(3)) ON DUPLICATE KEY UPDATE online = VALUES(online), lat = VALUES(lat), " +
            "lng = VALUES(lng), accuracy_m = VALUES(accuracy_m), heading = VALUES(heading), updated_at = VALUES(updated_at)",
            driverId, online, l.lat(), l.lng(), l.accuracy(), l.heading());
    }

    public boolean isOnline(long driverId) {
        return !jdbc.queryForList("SELECT 1 FROM driver_presence WHERE driver_id = ? AND online", driverId).isEmpty();
    }

    private boolean hasRunningTrip(long driverId) {
        return !jdbc.queryForList("SELECT 1 FROM trips WHERE active_driver = ?", driverId).isEmpty();
    }

    public List<Map<String, Object>> list(String status, String search) {
        String like = search == null || search.isBlank() ? null : "%" + search.trim() + "%";
        return jdbc.queryForList("SELECT d.user_id AS id, u.full_name AS fullName, u.phone, u.status AS accountStatus, d.status, " +
            "d.review_note AS reviewNote, d.vehicle_type AS type, d.vehicle_make AS make, d.vehicle_model AS model, " +
            "d.vehicle_color AS color, d.plate, d.seats, COALESCE(p.online, FALSE) AS online, " +
            "(SELECT COUNT(*) FROM trips t WHERE t.driver_id = d.user_id AND t.status = 'COMPLETED') AS completedTrips " +
            "FROM driver_profiles d JOIN users u ON u.id = d.user_id LEFT JOIN driver_presence p ON p.driver_id = d.user_id " +
            "WHERE (? IS NULL OR d.status = ?) AND (? IS NULL OR u.full_name LIKE ? OR u.phone LIKE ? OR d.plate LIKE ?) " +
            "ORDER BY d.user_id DESC LIMIT 200", status, status, like, like, like, like);
    }

    @Transactional
    public Map<String, Object> setStatus(Long adminId, long driverId, String status, String note) {
        if (status == null || !Set.of("APPROVED", "REJECTED", "SUSPENDED", "PENDING", "NEEDS_INFO").contains(status))
            throw ApiException.invalid("status must be APPROVED, REJECTED, SUSPENDED, NEEDS_INFO or PENDING");
        if (profile(driverId) == null) throw new ApiException(404, "NOT_FOUND", "No such driver");
        String reason = note == null || note.isBlank() ? null : note.trim();
        if (reason != null && reason.length() > 500) throw ApiException.invalid("note is too long");
        if ("NEEDS_INFO".equals(status) && reason == null) throw ApiException.invalid("note must say what is needed");
        if ("APPROVED".equals(status)) {
            var missing = jdbc.queryForList("SELECT t.`key` FROM document_types t WHERE t.required AND t.enabled AND NOT EXISTS " +
                "(SELECT 1 FROM driver_documents d WHERE d.driver_id = ? AND d.type_key = t.`key` AND d.status <> 'REJECTED') " +
                "ORDER BY t.`key`", String.class, driverId);
            if (!missing.isEmpty())
                throw new ApiException(409, "MISSING_DOCUMENTS", "Required documents are missing or rejected", Map.of("missing", missing));
            jdbc.update("UPDATE driver_documents SET status = 'APPROVED', reviewed_by = ?, reviewed_at = CURRENT_TIMESTAMP(3) " +
                "WHERE driver_id = ? AND status = 'PENDING'", adminId, driverId);
        }
        jdbc.update("UPDATE driver_profiles SET status = ?, review_note = ? WHERE user_id = ?", status, reason, driverId);
        // A running trip is left to finish; no new work reaches a driver who is not approved.
        if (!"APPROVED".equals(status)) setOnline(driverId, false, null);
        audit.record(adminId, "DRIVER_" + status, AuditService.Subject.DRIVER, driverId, null, null, reason);
        if (!"PENDING".equals(status)) notifications.driver(driverId, NotificationType.valueOf("ACCOUNT_" + status));
        events.driver(driverId, "profile.updated");
        return new LinkedHashMap<>(profile(driverId));
    }

    private static String text(String s, String name, int max) {
        String v = s == null ? "" : s.trim();
        if (v.isEmpty() || v.length() > max) throw ApiException.invalid(name + " must be 1-" + max + " characters");
        return v;
    }
}
