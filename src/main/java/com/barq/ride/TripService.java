package com.barq.ride;

import com.barq.config.SettingsRepository;
import com.barq.notify.NotificationService;
import com.barq.notify.NotificationType;
import com.barq.common.ApiException;
import com.barq.ledger.LedgerService;
import com.barq.realtime.Events;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

// The trip's explicit state machine:
//   DRIVER_ASSIGNED -> DRIVER_EN_ROUTE -> DRIVER_ARRIVED -> IN_PROGRESS -> COMPLETED
//   CANCELLED from any state before IN_PROGRESS.
// A ride starts with the customer's code. A parcel is picked up without one and completed with the recipient's code.
// Each move locks the trip row. Asking for the state a trip is already in changes nothing, so retries are safe.
@Service
public class TripService {

    private static final int MAX_CODE_ATTEMPTS = 5;

    private static final String COLUMNS =
        "t.id, t.request_id AS requestId, t.status, t.fare, t.currency, t.payment_method AS paymentMethod, t.created_at AS createdAt, " +
        "t.completed_at AS completedAt, t.cash_confirmed_at AS cashConfirmedAt, " +
        "r.pickup_lat AS pickupLat, r.pickup_lng AS pickupLng, r.pickup_address AS pickupAddress, " +
        "r.dropoff_lat AS dropoffLat, r.dropoff_lng AS dropoffLng, r.dropoff_address AS dropoffAddress, " +
        "r.distance_m AS distanceMetres, r.duration_s AS durationSeconds, r.passengers, r.notes, r.service, " +
        "r.parcel_category AS parcelCategory, r.parcel_size AS parcelSize, r.parcel_description AS parcelDescription, " +
        "r.recipient_name AS recipientName, r.recipient_phone AS recipientPhone, t.delivered_at AS deliveredAt, t.paid_at AS paidAt, " +
        "(SELECT y.status FROM payments y WHERE y.trip_id = t.id ORDER BY y.status = 'FAILED', y.id DESC LIMIT 1) AS paymentStatus, " +
        "(SELECT y.reference FROM payments y WHERE y.trip_id = t.id ORDER BY y.status = 'FAILED', y.id DESC LIMIT 1) AS paymentReference";

    private final JdbcTemplate jdbc;
    private final LedgerService ledger;
    private final Events events;

    private final NotificationService notifications;

    private final SettingsRepository settings;
    private final RequestStops stops;

    public TripService(JdbcTemplate jdbc, LedgerService ledger, Events events, NotificationService notifications,
                       SettingsRepository settings, RequestStops stops) {
        this.stops = stops;
        this.settings = settings;
        this.notifications = notifications;
        this.jdbc = jdbc;
        this.ledger = ledger;
        this.events = events;
    }

    // ── reading ──────────────────────────────────────────────────────────────

    private static final String FOR_CUSTOMER = "SELECT " + COLUMNS + ", t.start_code AS startCode, " +
        "u.full_name AS driverName, u.phone AS driverPhone, d.vehicle_make AS make, d.vehicle_model AS model, " +
        "d.vehicle_color AS color, d.plate, p.lat AS driverLat, p.lng AS driverLng, " +
        "(SELECT g.stars FROM ratings g WHERE g.trip_id = t.id AND g.rater_id = t.customer_id) AS myRating, " +
        "(SELECT ROUND(AVG(g.stars), 1) FROM ratings g WHERE g.ratee_id = t.driver_id AND g.rater_role = 'CUSTOMER' " +
        " AND NOT g.hidden) AS otherRating FROM trips t " +
        "JOIN ride_requests r ON r.id = t.request_id JOIN users u ON u.id = t.driver_id " +
        "JOIN driver_profiles d ON d.user_id = t.driver_id LEFT JOIN driver_presence p ON p.driver_id = t.driver_id ";

    private static final String FOR_DRIVER = "SELECT " + COLUMNS + ", t.commission_amount AS commission, " +
        "u.full_name AS customerName, u.phone AS customerPhone, " +
        "(SELECT g.stars FROM ratings g WHERE g.trip_id = t.id AND g.rater_id = t.driver_id) AS myRating, " +
        "(SELECT ROUND(AVG(g.stars), 1) FROM ratings g WHERE g.ratee_id = t.customer_id AND g.rater_role = 'DRIVER' " +
        " AND NOT g.hidden) AS otherRating FROM trips t " +
        "JOIN ride_requests r ON r.id = t.request_id JOIN users u ON u.id = t.customer_id ";

    // Whether this side may still cancel, by the configured rule.
    private Map<String, Object> canCancel(Map<String, Object> trip, boolean asDriver) {
        if (trip != null) trip.put("canCancel", cancellable((String) trip.get("status"), asDriver));
        return trip;
    }

    private boolean cancellable(String status, boolean asDriver) {
        List<String> order = List.of("DRIVER_ASSIGNED", "DRIVER_EN_ROUTE", "DRIVER_ARRIVED");
        String until = settings.value(asDriver ? "driver_cancel_until" : "customer_cancel_until");
        return order.contains(status) && order.indexOf(status) <= order.indexOf(until);
    }

    // The phone, the code and the driver's position are shown only while the trip runs.
    private static Map<String, Object> hide(Map<String, Object> trip) {
        if (List.of("COMPLETED", "CANCELLED").contains(trip.get("status")))
            for (String k : List.of("startCode", "driverPhone", "driverLat", "driverLng", "customerPhone", "recipientPhone")) trip.remove(k);
        return trip;
    }

    public Map<String, Object> runningForCustomer(long customerId) {
        return canCancel(stops.attach(first(jdbc.queryForList(FOR_CUSTOMER + "WHERE t.active_customer = ?", customerId)), "requestId"), false);
    }

    public Map<String, Object> forCustomer(long customerId, long tripId) {
        return stops.attach(required(jdbc.queryForList(FOR_CUSTOMER + "WHERE t.customer_id = ? AND t.id = ?", customerId, tripId)), "requestId");
    }

    public List<Map<String, Object>> historyForCustomer(long customerId) {
        var rows = jdbc.queryForList(FOR_CUSTOMER + "WHERE t.customer_id = ? ORDER BY t.id DESC LIMIT 50", customerId);
        rows.forEach(TripService::hide);
        return rows;
    }

    // A completed trip stays current until the driver confirms the cash.
    public Map<String, Object> currentForDriver(long driverId) {
        return canCancel(stops.attach(first(jdbc.queryForList(FOR_DRIVER + "WHERE t.driver_id = ? AND (t.active_driver IS NOT NULL " +
            "OR (t.status = 'COMPLETED' AND t.payment_method = 'cash' AND t.cash_confirmed_at IS NULL)) " +
            "ORDER BY t.active_driver IS NULL, t.id DESC LIMIT 1", driverId)), "requestId"), true);
    }

    /** What the driver did since midnight (server time): finished trips and what they earned after commission. */
    public Map<String, Object> todayForDriver(long driverId) {
        return jdbc.queryForMap("SELECT COUNT(*) AS trips, COALESCE(SUM(fare - commission_amount), 0) AS earnings, " +
            "COALESCE(MAX(currency), '') AS currency FROM trips WHERE driver_id = ? AND status = 'COMPLETED' " +
            "AND completed_at >= CURDATE()", driverId);
    }

    public Map<String, Object> forDriver(long driverId, long tripId) {
        return stops.attach(required(jdbc.queryForList(FOR_DRIVER + "WHERE t.driver_id = ? AND t.id = ?", driverId, tripId)), "requestId");
    }

    public List<Map<String, Object>> historyForDriver(long driverId) {
        var rows = jdbc.queryForList(FOR_DRIVER + "WHERE t.driver_id = ? ORDER BY t.id DESC LIMIT 50", driverId);
        rows.forEach(TripService::hide);
        return rows;
    }

    private static Map<String, Object> first(List<Map<String, Object>> rows) {
        return rows.isEmpty() ? null : hide(rows.get(0));
    }

    private static Map<String, Object> required(List<Map<String, Object>> rows) {
        if (rows.isEmpty()) throw new ApiException(404, "NOT_FOUND", "No such trip");
        return hide(rows.get(0));
    }

    // ── moving ───────────────────────────────────────────────────────────────

    private record Row(long id, long customerId, long driverId, String status, BigDecimal fare, BigDecimal commission,
                       String currency, String code, int attempts, boolean cashConfirmed, boolean parcel) {}

    private Row lock(long tripId, long userId, boolean asDriver) {
        return jdbc.query("SELECT t.*, r.service FROM trips t JOIN ride_requests r ON r.id = t.request_id " +
                    "WHERE t.id = ? AND t." + (asDriver ? "driver_id" : "customer_id") + " = ? FOR UPDATE OF t",
                (rs, i) -> new Row(rs.getLong("id"), rs.getLong("customer_id"), rs.getLong("driver_id"), rs.getString("status"),
                    rs.getBigDecimal("fare"), rs.getBigDecimal("commission_amount"), rs.getString("currency"),
                    rs.getString("start_code"), rs.getInt("start_attempts"), rs.getTimestamp("cash_confirmed_at") != null, "PARCEL".equals(rs.getString("service"))),
                tripId, userId).stream().findFirst()
            .orElseThrow(() -> new ApiException(404, "NOT_FOUND", "No such trip"));
    }

    private void move(Row trip, String from, String to, long actor) {
        if (trip.status().equals(to)) return;
        if (!trip.status().equals(from))
            throw new ApiException(409, "WRONG_STATE", "The trip is " + trip.status(), Map.of("status", trip.status()));
        jdbc.update("UPDATE trips SET status = ?, completed_at = IF(? = 'COMPLETED', CURRENT_TIMESTAMP(3), completed_at) WHERE id = ?",
            to, to, trip.id());
        changed(trip, to, actor);
    }

    private static String service(Row trip) {
        return trip.parcel() ? "PARCEL" : "RIDE";
    }

    private void changed(Row trip, String status, long actor) {
        jdbc.update("INSERT INTO trip_events (trip_id, status, actor_user_id) VALUES (?,?,?)", trip.id(), status, actor);
        events.customer(trip.customerId(), "trip.updated", "tripId", trip.id(), "status", status);
        events.driver(trip.driverId(), "trip.updated", "tripId", trip.id(), "status", status);
        switch (status) {
            case "DRIVER_ARRIVED" -> notifications.customer(trip.customerId(), NotificationType.DRIVER_ARRIVED, "tripId", trip.id());
            case "IN_PROGRESS" -> notifications.customer(trip.customerId(), NotificationType.TRIP_STARTED, "tripId", trip.id(), "service", service(trip));
            case "COMPLETED" -> notifications.customer(trip.customerId(), NotificationType.TRIP_COMPLETED,
                "tripId", trip.id(), "price", trip.fare(), "currency", trip.currency(), "service", service(trip));
            // The side that cancelled already knows.
            case "CANCELLED" -> {
                if (actor == trip.driverId()) notifications.customer(trip.customerId(), NotificationType.TRIP_CANCELLED, "tripId", trip.id());
                else notifications.driver(trip.driverId(), NotificationType.TRIP_CANCELLED, "tripId", trip.id());
            }
            default -> { }
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void enRoute(long driverId, long tripId) {
        move(lock(tripId, driverId, true), "DRIVER_ASSIGNED", "DRIVER_EN_ROUTE", driverId);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void arrived(long driverId, long tripId) {
        move(lock(tripId, driverId, true), "DRIVER_EN_ROUTE", "DRIVER_ARRIVED", driverId);
    }

    // The driver reached a stop. Stops are taken in order, only while the trip is in progress; repeating is harmless.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void stopReached(long driverId, long tripId, int position) {
        Row trip = lock(tripId, driverId, true);
        if (!trip.status().equals("IN_PROGRESS"))
            throw new ApiException(409, "WRONG_STATE", "The trip is " + trip.status(), Map.of("status", trip.status()));
        long requestId = jdbc.queryForObject("SELECT request_id FROM trips WHERE id = ?", Long.class, tripId);
        var rows = jdbc.queryForList("SELECT reached_at IS NOT NULL FROM request_stops WHERE request_id = ? AND position = ?",
            Boolean.class, requestId, position);
        if (rows.isEmpty()) throw new ApiException(404, "NOT_FOUND", "No such stop");
        if (rows.get(0)) return;
        if (position > 1 && jdbc.queryForList("SELECT 1 FROM request_stops WHERE request_id = ? AND position = ? AND reached_at IS NOT NULL",
                requestId, position - 1).isEmpty())
            throw new ApiException(409, "STOP_ORDER", "Reach the earlier stop first");
        jdbc.update("UPDATE request_stops SET reached_at = CURRENT_TIMESTAMP(3) WHERE request_id = ? AND position = ?", requestId, position);
        events.customer(trip.customerId(), "trip.updated", "tripId", tripId, "status", trip.status());
    }

    // A wrong code must still be counted, so the refusal does not roll the transaction back.
    @Transactional(isolation = Isolation.READ_COMMITTED, noRollbackFor = ApiException.class)
    public void start(long driverId, long tripId, String code) {
        Row trip = lock(tripId, driverId, true);
        if (trip.status().equals("IN_PROGRESS")) return;
        if (!trip.parcel() && trip.status().equals("DRIVER_ARRIVED")) checkCode(trip, code);
        move(trip, "DRIVER_ARRIVED", "IN_PROGRESS", driverId);
    }

    private void checkCode(Row trip, String code) {
        if (trip.attempts() >= MAX_CODE_ATTEMPTS)
            throw new ApiException(429, "TOO_MANY_ATTEMPTS", "Too many wrong codes; contact support");
        if (!trip.code().equals(code == null ? "" : code.trim())) {
            jdbc.update("UPDATE trips SET start_attempts = start_attempts + 1 WHERE id = ?", trip.id());
            throw new ApiException(400, "WRONG_CODE", "That code is not right",
                Map.of("attemptsLeft", MAX_CODE_ATTEMPTS - trip.attempts() - 1));
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, noRollbackFor = ApiException.class)
    public void complete(long driverId, long tripId, String code) {
        Row trip = lock(tripId, driverId, true);
        if (trip.parcel() && trip.status().equals("IN_PROGRESS")) {
            checkCode(trip, code);
            jdbc.update("UPDATE trips SET delivered_at = CURRENT_TIMESTAMP(3) WHERE id = ?", tripId);
        }
        move(trip, "IN_PROGRESS", "COMPLETED", driverId);
    }

    // Records the cash and posts the commission, once.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void confirmCash(long driverId, long tripId) {
        Row trip = lock(tripId, driverId, true);
        if (!trip.status().equals("COMPLETED"))
            throw new ApiException(409, "WRONG_STATE", "The trip is not completed", Map.of("status", trip.status()));
        if (trip.cashConfirmed()) return;
        if (!"cash".equals(jdbc.queryForObject("SELECT payment_method FROM trips WHERE id = ?", String.class, tripId)))
            throw new ApiException(409, "WRONG_STATE", "This trip is paid online");
        jdbc.update("UPDATE trips SET cash_confirmed_at = CURRENT_TIMESTAMP(3) WHERE id = ?", tripId);
        boolean blockedBefore = ledger.overDebtLimit(driverId);
        ledger.recordCashTrip(driverId, tripId, trip.fare(), trip.commission(), trip.currency());
        notifications.customer(trip.customerId(), NotificationType.PAYMENT_CONFIRMED,
            "tripId", tripId, "amount", trip.fare(), "currency", trip.currency());
        notifications.driver(driverId, NotificationType.PAYMENT_CONFIRMED, "tripId", tripId, "amount", trip.fare(), "currency", trip.currency());
        if (!blockedBefore && ledger.overDebtLimit(driverId)) notifications.driver(driverId, NotificationType.DEBT_LIMIT);
        events.customer(trip.customerId(), "trip.updated", "tripId", tripId, "status", "COMPLETED");
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void cancel(long userId, long tripId, boolean asDriver) {
        Row trip = lock(tripId, userId, asDriver);
        if (trip.status().equals("CANCELLED")) return;
        if (!cancellable(trip.status(), asDriver))
            throw new ApiException(409, "WRONG_STATE", "This trip can no longer be cancelled", Map.of("status", trip.status()));
        jdbc.update("UPDATE trips SET status = 'CANCELLED', cancelled_by = ? WHERE id = ?", userId, tripId);
        jdbc.update("UPDATE ride_requests r JOIN trips t ON t.request_id = r.id SET r.status = 'CANCELLED' WHERE t.id = ?", tripId);
        changed(trip, "CANCELLED", userId);
    }
}
