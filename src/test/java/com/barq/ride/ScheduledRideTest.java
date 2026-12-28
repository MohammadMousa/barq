package com.barq.ride;

import com.barq.auth.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ScheduledRideTest extends RideFlowTestSupport {

    @Autowired MarketplaceService market;

    @BeforeEach
    void on() {
        jdbc.update("UPDATE settings SET value = 'true' WHERE `key` = 'feature_scheduled_rides'");
    }

    @AfterEach
    void off() {
        jdbc.update("UPDATE settings SET value = 'false' WHERE `key` = 'feature_scheduled_rides'");
    }

    Map<String, Object> booking(Instant at) {
        Map<String, Object> body = new HashMap<>(ride(30));
        body.put("scheduledAt", at.toString());
        return body;
    }

    @Test
    void aBookingIsRefusedWhenTheFeatureIsOffOrTheTimeIsOutOfRange() {
        Person customer = person(Role.CUSTOMER);
        assertEquals(400, call("POST", "/api/customer/requests", customer, booking(Instant.now().plus(5, ChronoUnit.MINUTES))).status());
        assertEquals(400, call("POST", "/api/customer/requests", customer, booking(Instant.now().plus(30, ChronoUnit.DAYS))).status());
        jdbc.update("UPDATE settings SET value = 'false' WHERE `key` = 'feature_scheduled_rides'");
        var off = call("POST", "/api/customer/requests", customer, booking(Instant.now().plus(2, ChronoUnit.HOURS)));
        assertEquals(409, off.status());
        assertEquals("FEATURE_OFF", off.error());
    }

    @Test
    void aBookingWaitsHiddenThenOpensBeforeThePickupTimeAndCanBeCancelled() {
        Person customer = person(Role.CUSTOMER), driver = onlineDriver();
        long id = ok("POST", "/api/customer/requests", customer, booking(Instant.now().plus(2, ChronoUnit.HOURS))).path("requestId").asLong();

        var state = ok("GET", "/api/customer/current", customer, null);
        assertTrue(state.path("request").isNull());
        assertEquals(1, state.path("scheduled").size());
        assertEquals("SCHEDULED", state.path("scheduled").get(0).path("status").asText());
        assertEquals(0, ok("GET", "/api/driver/current", driver, null).path("requests").size(), "not shown to drivers yet");
        // An immediate request is still possible meanwhile.
        market.activateDue();
        assertEquals("SCHEDULED", jdbc.queryForObject("SELECT status FROM ride_requests WHERE id = ?", String.class, id), "too early to open");

        // The booked time comes near.
        jdbc.update("UPDATE ride_requests SET scheduled_at = CURRENT_TIMESTAMP(3) + INTERVAL 10 MINUTE WHERE id = ?", id);
        market.activateDue();
        assertEquals("OPEN", jdbc.queryForObject("SELECT status FROM ride_requests WHERE id = ?", String.class, id));
        assertEquals(id, ok("GET", "/api/customer/current", customer, null).path("request").path("id").asLong());
        var seen = ok("GET", "/api/driver/current", driver, null).path("requests");
        assertEquals(1, seen.size());
        assertFalse(seen.get(0).path("scheduledAt").isNull());
        assertTrue(offer(driver, id, 30) > 0);

        // A second booking can be cancelled before it opens.
        long second = ok("POST", "/api/customer/requests", customer, booking(Instant.now().plus(3, ChronoUnit.HOURS))).path("requestId").asLong();
        ok("POST", "/api/customer/requests/" + second + "/cancel", customer, null);
        assertEquals("CANCELLED", jdbc.queryForObject("SELECT status FROM ride_requests WHERE id = ?", String.class, second));
    }

    @Test
    void aBookingMissedByMoreThanTheRequestWindowExpires() {
        Person customer = person(Role.CUSTOMER);
        long id = ok("POST", "/api/customer/requests", customer, booking(Instant.now().plus(2, ChronoUnit.HOURS))).path("requestId").asLong();
        jdbc.update("UPDATE ride_requests SET scheduled_at = CURRENT_TIMESTAMP(3) - INTERVAL 1 HOUR WHERE id = ?", id);
        market.activateDue();
        assertEquals("EXPIRED", jdbc.queryForObject("SELECT status FROM ride_requests WHERE id = ?", String.class, id));
    }

    @Test
    void aCustomerHasAtMostTheConfiguredNumberOfBookings() {
        Person customer = person(Role.CUSTOMER);
        for (int i = 0; i < 3; i++)
            ok("POST", "/api/customer/requests", customer, booking(Instant.now().plus(2 + i, ChronoUnit.HOURS)));
        var fourth = call("POST", "/api/customer/requests", customer, booking(Instant.now().plus(6, ChronoUnit.HOURS)));
        assertEquals("TOO_MANY_BOOKINGS", fourth.error());
    }
}
