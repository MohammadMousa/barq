package com.barq.ride;

import com.barq.auth.Role;
import com.barq.driver.DocumentService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SafetyTest extends RideFlowTestSupport {

    @Autowired DocumentService documents;

    long runningTrip(Person customer, Person driver) {
        long requestId = request(customer);
        long offer = offer(driver, requestId, 30);
        return ok("POST", "/api/customer/offers/" + offer + "/accept", customer, null).path("id").asLong();
    }

    @Test
    void aSharedTripCanBeFollowedWithoutSigningInAndShowsLittle() {
        Person customer = person(Role.CUSTOMER), driver = onlineDriver(), stranger = person(Role.CUSTOMER);
        long trip = runningTrip(customer, driver);

        assertEquals(404, call("POST", "/api/customer/trips/" + trip + "/share", stranger, null).status(), "only the customer can share");
        var link = ok("POST", "/api/customer/trips/" + trip + "/share", customer, null);
        assertEquals(link.path("token").asText(), ok("POST", "/api/customer/trips/" + trip + "/share", customer, null).path("token").asText());

        String token = link.path("token").asText();
        var seen = call("GET", "/api/public/trips/" + token, null, null);
        assertEquals(200, seen.status());
        assertEquals("DRIVER_ASSIGNED", seen.body().path("status").asText());
        assertEquals("ABC 123", seen.body().path("plate").asText());
        assertTrue(seen.body().path("driverFirstName").asText().length() > 0);
        assertFalse(seen.body().toString().toLowerCase().contains("phone"), "no phone numbers");
        assertFalse(seen.body().has("fare") || seen.body().has("customerName"));
        assertEquals(404, call("GET", "/api/public/trips/" + "0".repeat(32), null, null).status());
        assertEquals(404, call("GET", "/api/public/trips/not-a-token", null, null).status());
        assertEquals(200, status("/api/public/track/" + token, null));

        // After the trip, the link works for a short while, without the driver's position; then it stops.
        drive(customer, driver, trip);
        var after = ok("GET", "/api/public/trips/" + token, null, null);
        assertTrue(after.path("lat").isNull());
        jdbc.update("UPDATE trips SET completed_at = CURRENT_TIMESTAMP(3) - INTERVAL 2 HOUR WHERE id = ?", trip);
        assertEquals(404, call("GET", "/api/public/trips/" + token, null, null).status());
        assertEquals(409, call("POST", "/api/customer/trips/" + trip + "/share", customer, null).status());
    }

    int openFor(Person admin, long trip) {
        int n = 0;
        for (var a : ok("GET", "/api/admin/sos?onlyOpen=true", admin, null)) if (a.path("tripId").asLong() == trip) n++;
        return n;
    }

    @Test
    void anSosReachesTheAdministratorsOnceAndCanBeClosed() {
        Person customer = person(Role.CUSTOMER), driver = onlineDriver(), admin = admin();
        long trip = runningTrip(customer, driver);

        assertEquals(404, call("POST", "/api/driver/trips/" + trip + "/sos", person(Role.DRIVER), null).status());
        assertEquals(400, call("POST", "/api/customer/trips/" + trip + "/sos", customer, Map.of("lat", 123, "lng", 0)).status());
        long first = ok("POST", "/api/customer/trips/" + trip + "/sos", customer, Map.of("lat", lat, "lng", lng)).path("id").asLong();
        assertEquals(first, ok("POST", "/api/customer/trips/" + trip + "/sos", customer, null).path("id").asLong(), "pressing again adds nothing");
        long second = ok("POST", "/api/driver/trips/" + trip + "/sos", driver, null).path("id").asLong();
        assertNotEquals(first, second, "each person has their own alert");

        assertEquals(2, openFor(admin, trip));
        assertEquals(403, call("GET", "/api/admin/sos", customer, null).status());

        ok("POST", "/api/admin/sos/" + first + "/resolve", admin, Map.of("note", "called both, fine"));
        assertEquals(1, openFor(admin, trip));
        // Once closed, the same person can raise a new one.
        assertNotEquals(first, ok("POST", "/api/customer/trips/" + trip + "/sos", customer, null).path("id").asLong());

        drive(customer, driver, trip);
        assertEquals(409, call("POST", "/api/customer/trips/" + trip + "/sos", customer, null).status(), "the trip is over");
    }

    @Test
    void aDocumentNearItsEndIsWarnedAboutAndOnceExpiredTheDriverNeedsToUploadAgain() {
        Person driver = onlineDriver(), admin = admin();
        long doc = jdbc.queryForObject("SELECT id FROM driver_documents WHERE driver_id = ? AND type_key = 'LICENSE'", Long.class, driver.id());

        assertEquals(400, call("POST", "/api/admin/documents/" + doc + "/review", admin, Map.of("status", "APPROVED", "expiresOn", "2001-01-01")).status());
        assertEquals(400, call("POST", "/api/admin/documents/" + doc + "/review", admin, Map.of("status", "APPROVED", "expiresOn", "tomorrow")).status());
        assertEquals(400, call("POST", "/api/admin/documents/" + doc + "/review", admin, Map.of("status", "REJECTED", "expiresOn", "2099-01-01")).status());
        String soon = java.time.LocalDate.now().plusDays(5).toString();
        ok("POST", "/api/admin/documents/" + doc + "/review", admin, Map.of("status", "APPROVED", "expiresOn", soon));
        var shown = ok("GET", "/api/admin/drivers/" + driver.id(), admin, null).path("documents");
        String dated = null;
        for (var d : shown) if (d.path("id").asLong() == doc) dated = d.path("expiresOn").asText();
        assertEquals(soon, dated, "the dashboard can show the date");

        documents.checkExpiry();
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM notifications WHERE user_id = ? AND type = 'DOCUMENT_EXPIRING'", Integer.class, driver.id()));
        documents.checkExpiry();
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM notifications WHERE user_id = ? AND type = 'DOCUMENT_EXPIRING'", Integer.class, driver.id()), "told once");

        jdbc.update("UPDATE driver_documents SET expires_on = CURRENT_DATE - INTERVAL 1 DAY WHERE id = ?", doc);
        documents.checkExpiry();
        assertEquals("REJECTED", jdbc.queryForObject("SELECT status FROM driver_documents WHERE id = ?", String.class, doc));
        assertEquals("NEEDS_INFO", jdbc.queryForObject("SELECT status FROM driver_profiles WHERE user_id = ?", String.class, driver.id()));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM notifications WHERE user_id = ? AND type = 'DOCUMENT_EXPIRED'", Integer.class, driver.id()));

        // A new upload starts the review again and carries no old date.
        assertEquals(200, upload(driver, "LICENSE", PNG).status());
        assertNull(jdbc.queryForObject("SELECT expires_on FROM driver_documents WHERE id = ?", java.sql.Date.class, doc));
    }
}
