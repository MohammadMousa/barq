package com.barq.ride;

import com.barq.auth.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MultipleStopsTest extends RideFlowTestSupport {

    @BeforeEach
    void on() {
        jdbc.update("UPDATE settings SET value = 'true' WHERE `key` = 'feature_multiple_stops'");
    }

    @AfterEach
    void off() {
        jdbc.update("UPDATE settings SET value = 'false' WHERE `key` = 'feature_multiple_stops'");
    }

    Map<String, Object> stop(double dLat, double dLng) {
        return Map.of("lat", lat + dLat, "lng", lng + dLng, "address", "Stop");
    }

    Map<String, Object> withStops(List<Map<String, Object>> stops) {
        Map<String, Object> body = new HashMap<>(ride(60));
        body.put("stops", stops);
        return body;
    }

    @Test
    void stopsNeedTheFeatureAndStayWithinTheLimit() {
        Person customer = person(Role.CUSTOMER);
        var tooMany = call("POST", "/api/customer/requests", customer,
            withStops(List.of(stop(0.01, 0), stop(0.02, 0), stop(0.03, 0), stop(0.04, 0))));
        assertEquals(400, tooMany.status());
        assertEquals("TOO_MANY_STOPS", tooMany.error());
        assertEquals(400, call("POST", "/api/customer/requests", customer, withStops(List.of(Map.of("lat", 1.0)))).status());
        jdbc.update("UPDATE settings SET value = 'false' WHERE `key` = 'feature_multiple_stops'");
        assertEquals("FEATURE_OFF", call("POST", "/api/customer/requests", customer, withStops(List.of(stop(0.01, 0)))).error());
    }

    @Test
    void theFareFollowsTheWholeRouteAndTheDriverWorksThroughTheStopsInOrder() {
        Person customer = person(Role.CUSTOMER), driver = onlineDriver();
        var direct = ok("POST", "/api/customer/estimate", customer, ride(60));
        var detour = ok("POST", "/api/customer/estimate", customer, withStops(List.of(stop(0.02, 0.05), stop(0.04, -0.05))));
        assertTrue(detour.path("distanceMetres").asInt() > direct.path("distanceMetres").asInt(), "the detour is longer");

        long requestId = ok("POST", "/api/customer/requests", customer, withStops(List.of(stop(0.02, 0.05), stop(0.04, -0.05)))).path("requestId").asLong();
        assertEquals(2, ok("GET", "/api/customer/current", customer, null).path("request").path("stops").size());
        var seen = ok("GET", "/api/driver/current", driver, null).path("requests");
        assertEquals(2, seen.get(0).path("stops").size());

        long offer = offer(driver, requestId, 60);
        long trip = ok("POST", "/api/customer/offers/" + offer + "/accept", customer, null).path("id").asLong();
        assertEquals(2, ok("GET", "/api/customer/trips/" + trip, customer, null).path("stops").size());

        assertEquals(409, call("POST", "/api/driver/trips/" + trip + "/stops/1/reached", driver, null).status(), "trip not started");
        act(driver, trip, "en-route", null);
        act(driver, trip, "arrived", null);
        act(driver, trip, "start", Map.of("code", ok("GET", "/api/customer/trips/" + trip, customer, null).path("startCode").asText()));

        var order = call("POST", "/api/driver/trips/" + trip + "/stops/2/reached", driver, null);
        assertEquals("STOP_ORDER", order.error());
        var first = ok("POST", "/api/driver/trips/" + trip + "/stops/1/reached", driver, null);
        assertFalse(first.path("stops").get(0).path("reachedAt").isNull());
        assertTrue(first.path("stops").get(1).path("reachedAt").isNull());
        ok("POST", "/api/driver/trips/" + trip + "/stops/1/reached", driver, null);   // repeating is harmless
        ok("POST", "/api/driver/trips/" + trip + "/stops/2/reached", driver, null);
        assertEquals(404, call("POST", "/api/driver/trips/" + trip + "/stops/3/reached", driver, null).status());
        assertEquals(404, call("POST", "/api/driver/trips/" + trip + "/stops/1/reached", person(Role.DRIVER), null).status());
    }

    @Test
    void aRideWithoutStopsIsUnchanged() {
        Person customer = person(Role.CUSTOMER);
        request(customer);
        assertEquals(0, ok("GET", "/api/customer/current", customer, null).path("request").path("stops").size());
    }

    @Test
    void theConfigurationAndTheDashboardShowStopsAndBookings() {
        var config = ok("GET", "/api/public/config", null, null);
        assertEquals(3, config.path("maxStops").asInt());
        assertEquals(30, config.path("scheduling").path("minLeadMinutes").asInt());

        Person customer = person(Role.CUSTOMER), admin = admin();
        request(customer);   // open, no stops
        long id = jdbc.queryForObject("SELECT id FROM ride_requests WHERE customer_id = ? ORDER BY id DESC LIMIT 1", Long.class, customer.id());
        jdbc.update("INSERT INTO request_stops (request_id, position, lat, lng) VALUES (?,1,?,?)", id, lat + 0.01, lng);
        var open = ok("GET", "/api/admin/requests", admin, null);
        boolean found = false;
        for (var r : open) if (r.path("id").asLong() == id) {
            found = true;
            assertEquals(1, r.path("stops").size());
        }
        assertTrue(found);
        assertTrue(ok("GET", "/api/admin/requests/scheduled", admin, null).isArray());
        assertEquals(403, call("GET", "/api/admin/requests/scheduled", person(Role.CUSTOMER), null).status());
        for (var t : ok("GET", "/api/admin/trips", admin, null)) assertTrue(t.path("stops").isArray());
    }
}
