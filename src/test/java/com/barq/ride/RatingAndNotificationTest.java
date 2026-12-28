package com.barq.ride;

import com.barq.auth.Role;
import com.barq.notify.NotificationService;
import com.barq.notify.PushProvider;
import tools.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

// Ratings, notifications and payouts. The push service is a stand-in.
class RatingAndNotificationTest extends RideFlowTestSupport {

    @MockitoBean PushProvider push;
    @Autowired NotificationService notifications;

    @BeforeEach
    void pushWorks() {
        when(push.available()).thenReturn(true);
        when(push.send(anyLong(), anyString())).thenReturn(PushProvider.Result.SENT);
        // Whatever earlier runs left unsent.
        jdbc.update("UPDATE notifications SET push = 'SKIPPED' WHERE push = 'PENDING'");
    }

    private long completedTrip(Person customer, Person driver) {
        long requestId = request(customer);
        long offerId = offer(driver, requestId, 30);
        long tripId = ok("POST", "/api/customer/offers/" + offerId + "/accept", customer, null).path("id").asLong();
        String code = ok("GET", "/api/customer/current", customer, null).path("trip").path("startCode").asText();
        ok("POST", "/api/driver/trips/" + tripId + "/en-route", driver, null);
        ok("PUT", "/api/driver/location", driver, Map.of("lat", lat + 0.001, "lng", lng));
        ok("PUT", "/api/driver/location", driver, Map.of("lat", lat, "lng", lng));
        ok("POST", "/api/driver/trips/" + tripId + "/arrived", driver, null);
        ok("POST", "/api/driver/trips/" + tripId + "/start", driver, Map.of("code", code));
        ok("POST", "/api/driver/trips/" + tripId + "/complete", driver, null);
        ok("POST", "/api/driver/trips/" + tripId + "/confirm-cash", driver, null);
        return tripId;
    }

    private List<String> types(Person who) {
        List<String> out = new ArrayList<>();
        for (JsonNode n : ok("GET", "/api/notifications", who, null).path("items")) out.add(n.path("type").asText());
        return out;
    }

    private List<String> pushedTo(Person who) {
        var text = ArgumentCaptor.forClass(String.class);
        verify(push, atLeast(0)).send(eq(who.id()), text.capture());
        return text.getAllValues();
    }

    @Test
    void eachSideRatesTheOtherOnce() {
        Person customer = person(Role.CUSTOMER), driver = onlineDriver();
        long tripId = completedTrip(customer, driver);
        assertEquals(tripId, ok("GET", "/api/customer/current", customer, null).path("toRate").path("tripId").asLong());
        assertEquals("RIDE", ok("GET", "/api/customer/current", customer, null).path("toRate").path("service").asText());
        assertEquals(tripId, ok("GET", "/api/driver/current", driver, null).path("toRate").path("tripId").asLong());

        assertEquals(400, call("POST", "/api/customer/trips/" + tripId + "/rating", customer, Map.of("stars", 6)).status());
        ok("POST", "/api/customer/trips/" + tripId + "/rating", customer, Map.of("stars", 4, "review", "Careful driver"));
        assertEquals("ALREADY_RATED", call("POST", "/api/customer/trips/" + tripId + "/rating", customer, Map.of("stars", 1)).error());
        ok("POST", "/api/driver/trips/" + tripId + "/rating", driver, Map.of("stars", 5));
        assertEquals(404, call("POST", "/api/customer/trips/" + tripId + "/rating", person(Role.CUSTOMER), Map.of("stars", 1)).status());
        assertTrue(ok("GET", "/api/customer/current", customer, null).path("toRate").isNull());
        assertEquals(4, ok("GET", "/api/customer/trips", customer, null).get(0).path("myRating").asInt());
        assertEquals(4.0, ok("GET", "/api/driver/current", driver, null).path("rating").path("average").asDouble());

        // The next customer sees the driver's rating with the offer.
        Person next = person(Role.CUSTOMER);
        long requestId = request(next);
        assertEquals(5.0, ok("GET", "/api/driver/current", driver, null).path("rating").path("count").asDouble() * 5);
        offer(driver, requestId, 30);
        assertEquals(4.0, ok("GET", "/api/customer/current", next, null).path("offers").get(0).path("rating").asDouble());

        Person admin = admin();
        var received = ok("GET", "/api/admin/drivers/" + driver.id(), admin, null).path("ratings");
        assertEquals("Careful driver", received.get(0).path("review").asText());
        ok("POST", "/api/admin/ratings/" + received.get(0).path("id").asLong() + "/visibility", admin, Map.of("hidden", true));
        assertEquals(0, ok("GET", "/api/driver/current", driver, null).path("rating").path("count").asInt());
    }

    @Test
    void bothSidesAreToldWhatHappensAndTheImportantPartIsPushed() {
        Person customer = person(Role.CUSTOMER), driver = onlineDriver();
        completedTrip(customer, driver);
        var forCustomer = types(customer);
        assertTrue(forCustomer.containsAll(List.of("REQUEST_CREATED", "OFFER_RECEIVED", "DRIVER_ASSIGNED", "DRIVER_APPROACHING",
            "DRIVER_ARRIVED", "TRIP_STARTED", "TRIP_COMPLETED", "PAYMENT_CONFIRMED")), forCustomer.toString());
        assertEquals(1, Collections.frequency(forCustomer, "DRIVER_APPROACHING"), "told once");
        for (JsonNode n : ok("GET", "/api/notifications", customer, null).path("items"))
            if (List.of("DRIVER_ASSIGNED", "TRIP_STARTED", "TRIP_COMPLETED").contains(n.path("type").asText()))
                assertEquals("RIDE", n.path("data").path("service").asText(), n.toString());
        assertTrue(types(driver).containsAll(List.of("ACCOUNT_APPROVED", "NEW_REQUEST", "OFFER_ACCEPTED", "PAYMENT_CONFIRMED")));

        notifications.deliver();
        notifications.deliver();
        assertTrue(pushedTo(customer).stream().anyMatch(t -> t.contains("30")), "the offer, with its price");
        assertTrue(pushedTo(customer).contains("Barq: Your driver has arrived."));
        assertFalse(pushedTo(driver).isEmpty());

        var list = ok("GET", "/api/notifications", customer, null).path("items");
        int unread = ok("GET", "/api/customer/current", customer, null).path("unread").asInt();
        assertEquals(list.size(), unread);
        ok("POST", "/api/notifications/read", customer, Map.of("upToId", list.get(0).path("id").asLong()));
        assertEquals(0, ok("GET", "/api/customer/current", customer, null).path("unread").asInt());
    }

    @Test
    void aUserCanTurnPushOffAndAFailingServiceGivesUp() {
        Person quiet = person(Role.CUSTOMER), unlucky = person(Role.CUSTOMER);
        ok("PUT", "/api/notifications/alerts", quiet, Map.of("enabled", false));
        notifications.customer(quiet.id(), com.barq.notify.NotificationType.DRIVER_ARRIVED);
        notifications.customer(unlucky.id(), com.barq.notify.NotificationType.DRIVER_ARRIVED);
        when(push.send(eq(unlucky.id()), anyString())).thenReturn(PushProvider.Result.RETRY);
        for (int i = 0; i < 5; i++) notifications.deliver();
        verify(push, never()).send(eq(quiet.id()), anyString());
        verify(push, times(3)).send(eq(unlucky.id()), anyString());
        assertEquals("FAILED", jdbc.queryForObject("SELECT push FROM notifications WHERE user_id = ?", String.class, unlucky.id()));
    }

    @Test
    void thePlatformPaysADriverOnlyWhatItOwesThem() {
        Person driver = onlineDriver(), admin = admin();
        String adjust = "/api/admin/drivers/" + driver.id() + "/adjustments", pay = "/api/admin/drivers/" + driver.id() + "/payouts";
        ok("POST", adjust, admin, Map.of("amount", 8, "note", "Compensation", "idempotencyKey", UUID.randomUUID().toString()));
        assertEquals(400, call("POST", pay, admin, Map.of("amount", 9, "idempotencyKey", UUID.randomUUID().toString())).status());
        var body = Map.of("amount", 5, "idempotencyKey", UUID.randomUUID().toString());
        var wallet = ok("POST", pay, admin, body);
        assertEquals(3, wallet.path("payable").asDouble());
        assertEquals(5, wallet.path("paidOut").asDouble());
        assertEquals(3, ok("POST", pay, admin, body).path("payable").asDouble(), "a repeat pays nothing more");
        assertTrue(types(driver).contains("PAYOUT_RECORDED"));
    }
}
