package com.barq.ride;

import com.barq.auth.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class FeatureFlagTest extends RideFlowTestSupport {

    @AfterEach
    void restore() {
        jdbc.update("UPDATE settings SET value = 'true' WHERE `key` IN ('feature_bidding','feature_cash_payment','feature_online_payment')");
        jdbc.update("UPDATE settings SET value = 'false' WHERE `key` IN ('feature_scheduled_rides','feature_multiple_stops')");
    }

    @Test
    void theConfigurationShowsTheFlagsAndAnAdministratorChangesThem() {
        var features = ok("GET", "/api/public/config", null, null).path("features");
        assertTrue(features.path("bidding").asBoolean());
        assertFalse(features.path("scheduled_rides").asBoolean());

        var admin = admin();
        ok("PUT", "/api/admin/config/settings", admin, Map.of("feature_scheduled_rides", "true"));
        assertTrue(ok("GET", "/api/public/config", null, null).path("features").path("scheduled_rides").asBoolean());
        assertEquals(400, call("PUT", "/api/admin/config/settings", admin, Map.of("feature_bidding", "maybe")).status());
        assertEquals(400, call("PUT", "/api/admin/config/settings", admin, Map.of("feature_unknown", "true")).status());
    }

    @Test
    void withBiddingOffADriverCanOnlyAcceptTheProposedPrice() {
        Person customer = person(Role.CUSTOMER), driver = onlineDriver();
        long requestId = request(customer);   // proposed 30
        jdbc.update("UPDATE settings SET value = 'false' WHERE `key` = 'feature_bidding'");

        var other = call("POST", "/api/driver/requests/" + requestId + "/offers", driver, Map.of("price", 35));
        assertEquals(409, other.status());
        assertEquals("BIDDING_OFF", other.error());
        assertTrue(offer(driver, requestId, 30) > 0);
    }

    @Test
    void aSwitchedOffPaymentKindIsNotOffered() {
        jdbc.update("UPDATE settings SET value = 'false' WHERE `key` = 'feature_cash_payment'");
        var methods = ok("GET", "/api/public/config", null, null).path("paymentMethods");
        for (var m : methods) assertTrue(m.path("online").asBoolean(), m.toString());
    }
}
