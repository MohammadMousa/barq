package com.barq.admin;

import com.barq.rating.RatingService;
import com.barq.auth.Role;
import com.barq.audit.AuditService;
import com.barq.common.ApiException;
import com.barq.config.SettingsRepository;
import com.barq.ride.TripService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// What the dashboard reads. Nothing here changes money or trips. Dates are whole days in UTC, both ends included.
@Service
public class ReportService {

    private final JdbcTemplate jdbc;
    private final SettingsRepository settings;
    private final TripService trips;
    private final AuditService audit;

    private final RatingService ratings;

    private final com.barq.ride.RequestStops stops;

    public ReportService(JdbcTemplate jdbc, SettingsRepository settings, TripService trips, AuditService audit, RatingService ratings,
                         com.barq.ride.RequestStops stops) {
        this.stops = stops;
        this.ratings = ratings;
        this.jdbc = jdbc;
        this.settings = settings;
        this.trips = trips;
        this.audit = audit;
    }

    private record Range(LocalDate from, LocalDate until) {}

    private static Range range(String from, String to) {
        try {
            LocalDate a = from == null || from.isBlank() ? LocalDate.of(2000, 1, 1) : LocalDate.parse(from);
            LocalDate b = to == null || to.isBlank() ? LocalDate.of(2999, 1, 1) : LocalDate.parse(to);
            return new Range(a, b.plusDays(1));
        } catch (DateTimeParseException e) {
            throw ApiException.invalid("Dates are yyyy-MM-dd");
        }
    }

    private long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    public Map<String, Object> overview(String from, String to) {
        Range r = range(from, to);
        String currency = settings.activeCountry().currency();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("currency", currency);
        out.put("customers", count("SELECT COUNT(*) FROM user_roles WHERE role = 'CUSTOMER'"));
        out.put("drivers", count("SELECT COUNT(*) FROM driver_profiles"));
        out.put("verifiedDrivers", count("SELECT COUNT(*) FROM driver_profiles WHERE status = 'APPROVED'"));
        out.put("pendingDrivers", count("SELECT COUNT(*) FROM driver_profiles WHERE status = 'PENDING'"));
        out.put("onlineDrivers", count("SELECT COUNT(*) FROM driver_presence WHERE online AND updated_at > CURRENT_TIMESTAMP(3) - INTERVAL ? SECOND",
            settings.intValue("location_stale_seconds", 60)));
        out.put("openRequests", count("SELECT COUNT(*) FROM ride_requests WHERE status = 'OPEN' AND expires_at > CURRENT_TIMESTAMP(3)"));
        out.put("activeTrips", count("SELECT COUNT(*) FROM trips WHERE active_driver IS NOT NULL"));
        out.put("completedTrips", count("SELECT COUNT(*) FROM trips WHERE status = 'COMPLETED' AND created_at >= ? AND created_at < ?", r.from(), r.until()));
        out.put("cancelledTrips", count("SELECT COUNT(*) FROM trips WHERE status = 'CANCELLED' AND created_at >= ? AND created_at < ?", r.from(), r.until()));
        out.put("grossVolume", jdbc.queryForObject("SELECT COALESCE(SUM(fare), 0) FROM trips WHERE status = 'COMPLETED' AND currency = ? " +
            "AND created_at >= ? AND created_at < ?", java.math.BigDecimal.class, currency, r.from(), r.until()));
        out.put("commissionRevenue", jdbc.queryForObject("SELECT COALESCE(-SUM(amount), 0) FROM ledger_entries WHERE type IN ('COMMISSION','COMMISSION_REVERSAL') " +
            "AND currency = ? AND created_at >= ? AND created_at < ?", java.math.BigDecimal.class, currency, r.from(), r.until()));
        out.put("daily", daily(from, to, currency));
        // Of the requests made in the period: how many found a driver, how many of those trips were cancelled, the usual fare.
        long requests = count("SELECT COUNT(*) FROM ride_requests WHERE created_at >= ? AND created_at < ?", r.from(), r.until());
        long matched = count("SELECT COUNT(*) FROM trips WHERE created_at >= ? AND created_at < ?", r.from(), r.until());
        long cancelled = (long) out.get("cancelledTrips"), completed = (long) out.get("completedTrips");
        out.put("requests", requests);
        out.put("acceptanceRate", requests == 0 ? null : java.math.BigDecimal.valueOf(matched * 100.0 / requests).setScale(1, java.math.RoundingMode.HALF_UP));
        out.put("cancellationRate", matched == 0 ? null : java.math.BigDecimal.valueOf(cancelled * 100.0 / matched).setScale(1, java.math.RoundingMode.HALF_UP));
        out.put("averageFare", completed == 0 ? null : ((java.math.BigDecimal) out.get("grossVolume"))
            .divide(java.math.BigDecimal.valueOf(completed), settings.activeCountry().currencyDecimals(), java.math.RoundingMode.HALF_UP));
        return out;
    }

    /** Completed trips and their fares per UTC day, for the chart. Without dates: the last 30 days. Days without trips are 0. */
    private List<Map<String, Object>> daily(String from, String to, String currency) {
        boolean open = from == null || from.isBlank();
        Range r = open ? new Range(LocalDate.now(java.time.ZoneOffset.UTC).minusDays(29), LocalDate.now(java.time.ZoneOffset.UTC).plusDays(1)) : range(from, to);
        LocalDate last = r.until().isAfter(LocalDate.now(java.time.ZoneOffset.UTC).plusDays(1)) ? LocalDate.now(java.time.ZoneOffset.UTC).plusDays(1) : r.until();
        // At most one year of bars.
        LocalDate first = r.from().isBefore(last.minusDays(366)) ? last.minusDays(366) : r.from();
        Map<LocalDate, Map<String, Object>> byDay = new java.util.TreeMap<>();
        for (LocalDate d = first; d.isBefore(last); d = d.plusDays(1)) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("day", d.toString());
            row.put("completed", 0L);
            row.put("gross", java.math.BigDecimal.ZERO);
            byDay.put(d, row);
        }
        for (Map<String, Object> row : jdbc.queryForList("SELECT DATE(created_at) AS day, COUNT(*) AS completed, COALESCE(SUM(fare), 0) AS gross FROM trips " +
            "WHERE status = 'COMPLETED' AND currency = ? AND created_at >= ? AND created_at < ? GROUP BY DATE(created_at)", currency, first, last)) {
            Map<String, Object> target = byDay.get(LocalDate.parse(row.get("day").toString()));
            if (target != null) {
                target.put("completed", row.get("completed"));
                target.put("gross", row.get("gross"));
            }
        }
        return new java.util.ArrayList<>(byDay.values());
    }

    private static final String CUSTOMERS =
        "SELECT u.id, u.full_name AS fullName, u.phone, u.status, u.created_at AS createdAt, " +
        "(SELECT COUNT(*) FROM trips t WHERE t.customer_id = u.id AND t.status = 'COMPLETED') AS completedTrips, " +
        "(SELECT COUNT(*) FROM trips t WHERE t.customer_id = u.id AND t.status = 'CANCELLED') AS cancelledTrips " +
        "FROM users u JOIN user_roles r ON r.user_id = u.id AND r.role = 'CUSTOMER' ";

    public List<Map<String, Object>> customers(String search) {
        String like = search == null || search.isBlank() ? null : "%" + search.trim() + "%";
        return jdbc.queryForList(CUSTOMERS + "WHERE ? IS NULL OR u.full_name LIKE ? OR u.phone LIKE ? ORDER BY u.id DESC LIMIT 1000",
            like, like, like);
    }

    public Map<String, Object> customer(long id) {
        var rows = jdbc.queryForList(CUSTOMERS + "WHERE u.id = ?", id);
        if (rows.isEmpty()) throw new ApiException(404, "NOT_FOUND", "No such customer");
        return Map.of("customer", rows.get(0), "trips", trips.historyForCustomer(id),
            "rating", ratings.summary(id, Role.CUSTOMER), "ratings", ratings.received(id, Role.CUSTOMER));
    }

    @Transactional
    public void setUserStatus(long adminId, long userId, String status) {
        if (!"ACTIVE".equals(status) && !"SUSPENDED".equals(status)) throw ApiException.invalid("status must be ACTIVE or SUSPENDED");
        // Administrators are not managed from here, so one cannot lock out another.
        if (count("SELECT COUNT(*) FROM users u WHERE u.id = ? AND u.phone IS NOT NULL " +
            "AND NOT EXISTS (SELECT 1 FROM user_roles r WHERE r.user_id = u.id AND r.role = 'ADMIN')", userId) == 0)
            throw new ApiException(404, "NOT_FOUND", "No such user");
        // Suspending signs the account out, which would leave a driver's passenger with nobody to finish the trip.
        // The driver status "SUSPENDED" stops new work at once and lets this one end.
        if (status.equals("SUSPENDED") && count("SELECT COUNT(*) FROM trips WHERE active_driver = ?", userId) > 0)
            throw new ApiException(409, "TRIP_RUNNING", "This driver is on a trip. Suspend them as a driver now, and the account when it ends");
        jdbc.update("UPDATE users SET status = ? WHERE id = ?", status, userId);
        if (status.equals("SUSPENDED")) {
            jdbc.update("UPDATE driver_presence SET online = FALSE WHERE driver_id = ?", userId);
            jdbc.update("UPDATE offers SET status = 'WITHDRAWN' WHERE driver_id = ? AND status = 'PENDING'", userId);
            jdbc.update("UPDATE ride_requests SET status = 'CANCELLED' WHERE customer_id = ? AND status IN ('OPEN','SCHEDULED')", userId);
        }
        audit.record(adminId, "USER_" + status, AuditService.Subject.USER, userId);
    }

    // Bookings waiting for their time, soonest first.
    public List<Map<String, Object>> scheduledRequests() {
        return stops.attachBatch(jdbc.queryForList("SELECT r.id, r.service, r.proposed_price AS proposedPrice, r.currency, " +
            "r.pickup_lat AS pickupLat, r.pickup_lng AS pickupLng, r.dropoff_lat AS dropoffLat, r.dropoff_lng AS dropoffLng, " +
            "r.distance_m AS distanceMetres, r.created_at AS createdAt, r.scheduled_at AS scheduledAt, " +
            "u.full_name AS customerName, u.phone AS customerPhone FROM ride_requests r JOIN users u ON u.id = r.customer_id " +
            "WHERE r.status = 'SCHEDULED' ORDER BY r.scheduled_at LIMIT 1000"), "id");
    }

    public List<Map<String, Object>> openRequests() {
        return stops.attachBatch(openRequestRows(), "id");
    }

    private List<Map<String, Object>> openRequestRows() {
        return jdbc.queryForList("SELECT r.id, r.service, r.proposed_price AS proposedPrice, r.currency, r.pickup_lat AS pickupLat, " +
            "r.pickup_lng AS pickupLng, r.dropoff_lat AS dropoffLat, r.dropoff_lng AS dropoffLng, r.distance_m AS distanceMetres, " +
            "r.created_at AS createdAt, r.expires_at AS expiresAt, r.scheduled_at AS scheduledAt, u.full_name AS customerName, u.phone AS customerPhone, " +
            "(SELECT COUNT(*) FROM offers o WHERE o.request_id = r.id AND o.status = 'PENDING' AND o.expires_at > CURRENT_TIMESTAMP(3)) AS pendingOffers " +
            "FROM ride_requests r JOIN users u ON u.id = r.customer_id " +
            "WHERE r.status = 'OPEN' AND r.expires_at > CURRENT_TIMESTAMP(3) ORDER BY r.id DESC LIMIT 1000");
    }

    public List<Map<String, Object>> trips(String status, String from, String to) {
        Range r = range(from, to);
        // "ACTIVE" is every state before the end.
        return stops.attachBatch(jdbc.queryForList("SELECT t.id, t.request_id AS requestId, t.status, r.service, t.fare, t.currency, t.commission_amount AS commission, " +
            "t.payment_method AS paymentMethod, t.cash_confirmed_at AS cashConfirmedAt, t.paid_at AS paidAt, t.created_at AS createdAt, " +
            "t.completed_at AS completedAt, r.pickup_lat AS pickupLat, r.pickup_lng AS pickupLng, r.dropoff_lat AS dropoffLat, " +
            "r.dropoff_lng AS dropoffLng, r.distance_m AS distanceMetres, c.full_name AS customerName, c.phone AS customerPhone, " +
            "d.full_name AS driverName, d.phone AS driverPhone, p.lat AS driverLat, p.lng AS driverLng " +
            "FROM trips t JOIN ride_requests r ON r.id = t.request_id JOIN users c ON c.id = t.customer_id " +
            "JOIN users d ON d.id = t.driver_id LEFT JOIN driver_presence p ON p.driver_id = t.driver_id AND t.active_driver IS NOT NULL " +
            "WHERE t.created_at >= ? AND t.created_at < ? AND (? IS NULL OR t.status = ? OR (? = 'ACTIVE' AND t.active_driver IS NOT NULL)) " +
            "ORDER BY t.id DESC LIMIT 1000", r.from(), r.until(), status, status, status), "requestId");
    }

    public Map<String, Object> finance(String from, String to) {
        Range r = range(from, to);
        String currency = settings.activeCountry().currency();
        Map<String, Object> out = new LinkedHashMap<>(jdbc.queryForMap(
            "SELECT COALESCE(SUM(IF(type = 'CASH_COLLECTED', amount, 0)), 0) AS cashCollected, " +
            "COALESCE(-SUM(IF(type IN ('COMMISSION','COMMISSION_REVERSAL'), amount, 0)), 0) AS commission, " +
            "COALESCE(SUM(IF(type = 'ONLINE_PAYMENT', amount, 0)), 0) AS onlinePayments, " +
            "COALESCE(-SUM(IF(type = 'REFUND', amount, 0)), 0) AS refundedFromDrivers, " +
            "COALESCE(SUM(IF(type = 'SETTLEMENT', amount, 0)), 0) AS settled, " +
            "COALESCE(-SUM(IF(type = 'PAYOUT', amount, 0)), 0) AS paidOut, " +
            "COALESCE(SUM(IF(type = 'ADJUSTMENT', amount, 0)), 0) AS adjustments " +
            "FROM ledger_entries WHERE currency = ? AND created_at >= ? AND created_at < ?", currency, r.from(), r.until()));
        out.put("currency", currency);
        var balances = jdbc.queryForList("SELECT l.driver_id AS id, u.full_name AS fullName, u.phone, SUM(l.amount) AS balance " +
            "FROM ledger_entries l JOIN users u ON u.id = l.driver_id WHERE l.currency = ? AND l.type <> 'CASH_COLLECTED' " +
            "GROUP BY l.driver_id, u.full_name, u.phone HAVING SUM(l.amount) <> 0 ORDER BY balance LIMIT 1000", currency);
        out.put("balances", balances);
        out.put("outstandingDebt", balances.stream().map(b -> (java.math.BigDecimal) b.get("balance"))
            .filter(b -> b.signum() < 0).map(java.math.BigDecimal::negate).reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add));
        out.put("entries", jdbc.queryForList("SELECT l.id, l.type, l.amount, l.currency, l.trip_id AS tripId, l.note, " +
            "l.created_at AS createdAt, u.full_name AS driverName FROM ledger_entries l JOIN users u ON u.id = l.driver_id " +
            "WHERE l.created_at >= ? AND l.created_at < ? ORDER BY l.id DESC LIMIT 1000", r.from(), r.until()));
        return out;
    }


    /** The newest entries, with the person or rating in the details named, so the dashboard need not show ids. */
    // Newest first. Each entry has an action code and what it was about; screens word it in their language.
    public List<Map<String, Object>> audit() {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT a.id, a.action, a.details, a.subject_type AS subjectType, " +
            "a.subject_id AS subjectId, a.amount, a.currency, a.note, a.created_at AS createdAt, " +
            "COALESCE(u.full_name, u.username, u.phone) AS actor FROM audit_log a LEFT JOIN users u ON u.id = a.actor_user_id " +
            "ORDER BY a.created_at DESC, a.id DESC LIMIT 300");
        for (Map<String, Object> row : rows) {
            Object type = row.get("subjectType"), id = row.get("subjectId");
            if (type == null || id == null) continue;
            long subjectId = ((Number) id).longValue();
            switch (type.toString()) {
                case "DRIVER", "CUSTOMER", "USER" -> jdbc.queryForList("SELECT full_name FROM users WHERE id = ?", subjectId)
                    .stream().findFirst().ifPresent(u -> row.put("subject", u.get("full_name")));
                case "RATING" -> jdbc.queryForList("SELECT r.stars, rater.full_name AS rater, ratee.full_name AS ratee FROM ratings r " +
                    "JOIN users rater ON rater.id = r.rater_id JOIN users ratee ON ratee.id = r.ratee_id WHERE r.id = ?", subjectId)
                    .stream().findFirst().ifPresent(r -> {
                        row.put("stars", r.get("stars"));
                        row.put("rater", r.get("rater"));
                        row.put("ratee", r.get("ratee"));
                    });
                case "PAYMENT" -> jdbc.queryForList("SELECT u.full_name FROM payments p JOIN trips t ON t.id = p.trip_id " +
                    "JOIN users u ON u.id = t.customer_id WHERE p.id = ?", subjectId)
                    .stream().findFirst().ifPresent(u -> row.put("subject", u.get("full_name")));
                case "REFUND" -> jdbc.queryForList("SELECT u.full_name FROM refunds f JOIN payments p ON p.id = f.payment_id " +
                    "JOIN trips t ON t.id = p.trip_id JOIN users u ON u.id = t.customer_id WHERE f.id = ?", subjectId)
                    .stream().findFirst().ifPresent(u -> row.put("subject", u.get("full_name")));
                case "TRIP" -> jdbc.queryForList("SELECT u.full_name FROM trips t JOIN users u ON u.id = t.customer_id WHERE t.id = ?", subjectId)
                    .stream().findFirst().ifPresent(u -> row.put("subject", u.get("full_name")));
                default -> { }
            }
        }
        return rows;
    }
}
