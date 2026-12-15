package com.barq.ride;

import com.barq.auth.Role;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

// Parcels, driver verification and the administrator API. Reuses the helpers of the ride tests.
class ParcelAndAdminTest extends RideFlowTestSupport {

    Map<String, Object> parcel(String size) {
        return Map.of("service", "PARCEL", "pickup", Map.of("lat", lat, "lng", lng), "dropoff", Map.of("lat", lat + 0.05, "lng", lng),
            "price", 30, "parcel", Map.of("category", "DOCUMENTS", "size", size, "description", "An envelope",
                "recipientName", "Rami", "recipientPhone", "+966503333333"));
    }

    @Test
    void aParcelIsDeliveredOnlyWithTheRecipientsCode() {
        Person customer = person(Role.CUSTOMER), driver = onlineDriver();
        long requestId = ok("POST", "/api/customer/requests", customer, parcel("SMALL")).path("requestId").asLong();
        var seen = ok("GET", "/api/driver/current", driver, null).path("requests").get(0);
        assertEquals("PARCEL", seen.path("service").asText());
        assertFalse(seen.has("recipientPhone"), "no recipient details before assignment");
        long offerId = offer(driver, requestId, 30);
        long tripId = ok("POST", "/api/customer/offers/" + offerId + "/accept", customer, null).path("id").asLong();

        var forCustomer = ok("GET", "/api/customer/current", customer, null).path("trip");
        var forDriver = ok("GET", "/api/driver/current", driver, null).path("trip");
        String code = forCustomer.path("startCode").asText();
        assertEquals(4, code.length());
        assertFalse(forDriver.has("startCode"), "the driver must not see the code");
        assertEquals("+966503333333", forDriver.path("recipientPhone").asText());

        for (String step : List.of("en-route", "arrived", "start"))
            ok("POST", "/api/driver/trips/" + tripId + "/" + step, driver, null);
        String wrong = code.equals("0000") ? "1111" : "0000";
        var refused = call("POST", "/api/driver/trips/" + tripId + "/complete", driver, Map.of("code", wrong));
        assertEquals("WRONG_CODE", refused.error());
        assertEquals("WRONG_CODE", call("POST", "/api/driver/trips/" + tripId + "/complete", driver, null).error());
        ok("POST", "/api/driver/trips/" + tripId + "/complete", driver, Map.of("code", code));
        var done = ok("GET", "/api/driver/current", driver, null).path("trip");
        assertEquals("COMPLETED", done.path("status").asText());
        assertFalse(done.path("deliveredAt").isNull());
        assertFalse(done.has("recipientPhone"), "contact details end with the trip");
    }

    @Test
    void aParcelNeedsAVehicleThatFitsIt() {
        Person customer = person(Role.CUSTOMER), car = onlineDriver();
        // A car takes up to medium.
        long requestId = ok("POST", "/api/customer/requests", customer, parcel("LARGE")).path("requestId").asLong();
        assertEquals(0, ok("GET", "/api/driver/current", car, null).path("requests").size());
        assertEquals(409, call("POST", "/api/driver/requests/" + requestId + "/offers", car, Map.of("price", 30)).status());
        var incomplete = new HashMap<>(parcel("SMALL"));
        incomplete.remove("parcel");
        assertEquals(400, call("POST", "/api/customer/requests", person(Role.CUSTOMER), incomplete).status());
    }

    @Test
    void documentsAreRequiredCheckedAndPrivate() {
        Person driver = person(Role.DRIVER), other = person(Role.DRIVER), admin = admin();
        assertEquals("NO_VEHICLE", upload(driver, "LICENSE", PNG).error());
        ok("PUT", "/api/driver/vehicle", driver, Map.of("make", "Kia", "model", "Rio", "color", "red", "plate", "XYZ 1", "seats", 4));
        var refused = call("POST", "/api/admin/drivers/" + driver.id() + "/status", admin, Map.of("status", "APPROVED"));
        assertEquals("MISSING_DOCUMENTS", refused.error());
        assertEquals("FILE_TYPE", upload(driver, "LICENSE", "<html>".getBytes()).error());
        byte[] big = Arrays.copyOf(PNG, 5 * 1024 * 1024 + 1);
        assertEquals("TOO_LARGE", upload(driver, "LICENSE", big).error());
        documents(driver);
        ok("POST", "/api/admin/drivers/" + driver.id() + "/status", admin, Map.of("status", "APPROVED"));

        var list = ok("GET", "/api/admin/drivers/" + driver.id(), admin, null).path("documents");
        assertEquals(4, list.size());
        long license = 0;
        for (var d : list) {
            assertEquals("APPROVED", d.path("status").asText());
            if (d.path("type").asText().equals("LICENSE")) license = d.path("id").asLong();
        }
        assertEquals(200, status("/api/driver/documents/" + license + "/content", driver));
        assertEquals(200, status("/api/admin/documents/" + license + "/content", admin));
        assertEquals(404, status("/api/driver/documents/" + license + "/content", other));
        assertEquals(401, status("/api/driver/documents/" + license + "/content", null));
        assertEquals(403, status("/api/admin/documents/" + license + "/content", driver));

        // Turning down a required document stops an approved driver.
        ok("POST", "/api/admin/documents/" + license + "/review", admin, Map.of("status", "REJECTED", "note", "Expired"));
        var profile = ok("GET", "/api/driver/current", driver, null).path("profile");
        assertEquals("NEEDS_INFO", profile.path("status").asText());
        assertEquals("Expired", profile.path("reviewNote").asText());
        assertEquals("NOT_APPROVED", call("PUT", "/api/driver/availability", driver, Map.of("online", true, "lat", lat, "lng", lng)).error());
        assertEquals(200, upload(driver, "LICENSE", PNG).status());
        assertEquals("PENDING", ok("GET", "/api/driver/current", driver, null).path("profile").path("status").asText());
    }

    @Test
    void theAdministratorSeesTheBusinessAndSuspendsAccounts() {
        Person customer = person(Role.CUSTOMER), driver = onlineDriver(), admin = admin();
        long requestId = request(customer);
        assertTrue(ok("GET", "/api/admin/requests", admin, null).size() >= 1);
        long offerId = offer(driver, requestId, 30);
        ok("POST", "/api/customer/offers/" + offerId + "/accept", customer, null);

        assertTrue(ok("GET", "/api/admin/overview", admin, null).path("activeTrips").asInt() >= 1);
        assertTrue(ok("GET", "/api/admin/trips?status=ACTIVE", admin, null).size() >= 1);
        assertTrue(ok("GET", "/api/admin/finance", admin, null).has("outstandingDebt"));
        assertEquals(1, ok("GET", "/api/admin/customers/" + customer.id(), admin, null).path("trips").size());
        assertEquals("TRIP_RUNNING", call("POST", "/api/admin/users/" + driver.id() + "/status", admin, Map.of("status", "SUSPENDED")).error());
        assertEquals(404, call("POST", "/api/admin/users/" + admin.id() + "/status", admin, Map.of("status", "SUSPENDED")).status());
        ok("POST", "/api/admin/users/" + customer.id() + "/status", admin, Map.of("status", "SUSPENDED"));
        assertEquals(401, call("GET", "/api/customer/current", customer, null).status());
        assertEquals(403, call("GET", "/api/admin/overview", driver, null).status());
        assertTrue(ok("GET", "/api/admin/audit", admin, null).size() >= 1);
    }

    @Test
    void correctionsAreNewLedgerEntries() {
        Person driver = onlineDriver(), admin = admin();
        String path = "/api/admin/drivers/" + driver.id() + "/adjustments";
        var body = Map.of("amount", -5, "note", "Fee", "idempotencyKey", UUID.randomUUID().toString());
        assertEquals(5, ok("POST", path, admin, body).path("debt").asDouble());
        assertEquals(5, ok("POST", path, admin, body).path("debt").asDouble(), "a repeated submission adds nothing");
        assertEquals(400, call("POST", path, admin, Map.of("amount", 1, "idempotencyKey", "no-note")).status());
        assertEquals(403, call("POST", path, driver, body).status());
    }

    @Test
    void configurationChangesAreCheckedAndTakeEffect() {
        Person admin = admin();
        var config = ok("GET", "/api/admin/config", admin, null);
        assertTrue(config.path("fareRules").size() >= 3);
        assertEquals(400, call("PUT", "/api/admin/config/settings", admin, Map.of("commission_rate", "0.9")).status());
        assertEquals(400, call("PUT", "/api/admin/config/settings", admin, Map.of("nonsense", "1")).status());
        ok("PUT", "/api/admin/config/settings", admin, Map.of("service_parcel_enabled", "false"));
        try {
            assertEquals("SERVICE_UNAVAILABLE", call("POST", "/api/customer/requests", person(Role.CUSTOMER), parcel("SMALL")).error());
        } finally {
            ok("PUT", "/api/admin/config/settings", admin, Map.of("service_parcel_enabled", "true"));
        }
        assertEquals(400, call("PUT", "/api/admin/config/payment-methods/cash", admin, Map.of("enabled", false, "countries", List.of())).status());
        ok("PUT", "/api/admin/config/parcel-categories/BOOKS", admin, Map.of("nameEn", "Books", "nameAr", "كتب", "enabled", false));
        for (var c : ok("GET", "/api/public/config", null, null).path("parcelCategories"))
            assertNotEquals("BOOKS", c.path("key").asText());
        assertEquals("WRONG_PASSWORD", call("PUT", "/api/admin/password", admin, Map.of("currentPassword", "x", "newPassword", "longenough1")).error());
    }
}
