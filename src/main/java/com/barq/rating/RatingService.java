package com.barq.rating;

import com.barq.audit.AuditService;
import com.barq.auth.Role;
import com.barq.common.ApiException;
import com.barq.realtime.Events;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

// After a completed trip each side may rate the other, once. A rating cannot be changed; an administrator can hide
// one, which removes it from the average.
@Service
public class RatingService {

    private final JdbcTemplate jdbc;
    private final AuditService audit;
    private final Events events;

    public RatingService(JdbcTemplate jdbc, AuditService audit, Events events) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.events = events;
    }

    public void rate(long raterId, Role role, long tripId, Integer stars, String review) {
        if (stars == null || stars < 1 || stars > 5) throw ApiException.invalid("stars must be 1-5");
        String text = review == null || review.isBlank() ? null : review.trim();
        if (text != null && text.length() > 500) throw ApiException.invalid("review is at most 500 characters");
        boolean driver = role == Role.DRIVER;
        var trips = jdbc.queryForList("SELECT customer_id, driver_id, status FROM trips WHERE id = ? AND " +
            (driver ? "driver_id" : "customer_id") + " = ?", tripId, raterId);
        if (trips.isEmpty()) throw new ApiException(404, "NOT_FOUND", "No such trip");
        if (!"COMPLETED".equals(trips.get(0).get("status")))
            throw new ApiException(409, "WRONG_STATE", "Only a completed trip can be rated");
        try {
            jdbc.update("INSERT INTO ratings (trip_id, rater_id, ratee_id, rater_role, stars, review) VALUES (?,?,?,?,?,?)",
                tripId, raterId, trips.get(0).get(driver ? "customer_id" : "driver_id"), role.name(), stars, text);
        } catch (DuplicateKeyException e) {
            throw new ApiException(409, "ALREADY_RATED", "You already rated this trip");
        }
        if (driver) events.driver(raterId, "trip.updated", "tripId", tripId);
        else events.customer(raterId, "trip.updated", "tripId", tripId);
    }

    // The newest finished trip of the last day that this side has not rated yet, or null.
    public Map<String, Object> awaiting(long userId, Role role) {
        boolean driver = role == Role.DRIVER;
        return jdbc.queryForList("SELECT t.id AS tripId, u.full_name AS name, r.service AS service FROM trips t " +
            "JOIN ride_requests r ON r.id = t.request_id JOIN users u ON u.id = t." + (driver ? "customer_id" : "driver_id") +
            " WHERE t." + (driver ? "driver_id" : "customer_id") + " = ? AND t.status = 'COMPLETED' " +
            (driver ? "AND (t.cash_confirmed_at IS NOT NULL OR t.payment_method <> 'cash') " : "") +
            "AND t.completed_at > CURRENT_TIMESTAMP(3) - INTERVAL 1 DAY " +
            "AND NOT EXISTS (SELECT 1 FROM ratings g WHERE g.trip_id = t.id AND g.rater_id = ?) " +
            "ORDER BY t.id DESC LIMIT 1", userId, userId).stream().findFirst().orElse(null);
    }

    // What others said about this person in the given role.
    public Map<String, Object> summary(long userId, Role role) {
        return jdbc.queryForMap("SELECT ROUND(AVG(stars), 1) AS average, COUNT(*) AS count FROM ratings " +
            "WHERE ratee_id = ? AND rater_role = ? AND NOT hidden", userId, role == Role.DRIVER ? "CUSTOMER" : "DRIVER");
    }

    public List<Map<String, Object>> received(long userId, Role role) {
        return jdbc.queryForList("SELECT g.id, g.trip_id AS tripId, g.stars, g.review, g.hidden, g.created_at AS createdAt, " +
            "u.full_name AS raterName FROM ratings g JOIN users u ON u.id = g.rater_id " +
            "WHERE g.ratee_id = ? AND g.rater_role = ? ORDER BY g.id DESC LIMIT 100", userId, role == Role.DRIVER ? "CUSTOMER" : "DRIVER");
    }

    @Transactional
    public void setHidden(long adminId, long ratingId, boolean hidden) {
        if (jdbc.queryForList("SELECT 1 FROM ratings WHERE id = ?", ratingId).isEmpty())
            throw new ApiException(404, "NOT_FOUND", "No such rating");
        jdbc.update("UPDATE ratings SET hidden = ? WHERE id = ?", hidden, ratingId);
        audit.record(adminId, hidden ? "RATING_HIDDEN" : "RATING_RESTORED", AuditService.Subject.RATING, ratingId);
    }
}
