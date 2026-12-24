package com.barq.ride;

import com.barq.auth.Role;
import com.barq.auth.SessionService;
import com.barq.auth.UserRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

// Cash rides end to end.
class RideFlowTest extends RideFlowTestSupport {

    @Test
    void aCashRideFromRequestToCommissionAndSettlement() {
        Person customer = person(Role.CUSTOMER), driver = onlineDriver(), other = onlineDriver();

        var estimate = ok("POST", "/api/customer/estimate", customer, ride(30));
        assertEquals("SAR", estimate.path("currency").asText());
        assertTrue(estimate.path("minPrice").asDouble() <= 30 && estimate.path("maxPrice").asDouble() >= 30, estimate.toString());

        long requestId = request(customer);
        var seen = ok("GET", "/api/driver/current", driver, null).path("requests");
        assertEquals(1, seen.size());
        assertEquals(requestId, seen.get(0).path("id").asLong());
        assertTrue(seen.get(0).path("customerPhone").isMissingNode(), "no phone before a trip");

        offer(driver, requestId, 40);
        long mine = offer(driver, requestId, 35);   // replaces the first
        long theirs = offer(other, requestId, 32);
        var offers = ok("GET", "/api/customer/current", customer, null).path("offers");
        assertEquals(2, offers.size());
        assertEquals(theirs, offers.get(0).path("id").asLong(), "cheapest first");
        assertTrue(offers.get(0).path("driverPhone").isMissingNode());

        var trip = ok("POST", "/api/customer/offers/" + mine + "/accept", customer, null);
        long tripId = trip.path("id").asLong();
        assertEquals("DRIVER_ASSIGNED", trip.path("status").asText());
        assertEquals(35.0, trip.path("fare").asDouble());
        assertEquals(4, trip.path("startCode").asText().length());
        assertEquals(tripId, ok("POST", "/api/customer/offers/" + mine + "/accept", customer, null).path("id").asLong(), "retry");
        assertEquals(409, call("POST", "/api/customer/offers/" + theirs + "/accept", customer, null).status());
        var driverView = ok("GET", "/api/driver/current", driver, null).path("trip");
        assertTrue(driverView.path("startCode").isMissingNode(), "the driver never sees the code");
        assertFalse(driverView.path("customerPhone").asText().isEmpty());

        // The commission rate is locked on the trip.
        jdbc.update("UPDATE settings SET value = '0.20' WHERE `key` = 'commission_rate'");
        try {
            // Out of order moves are refused.
            assertEquals("WRONG_STATE", call("POST", "/api/driver/trips/" + tripId + "/complete", driver, null).error());
            act(driver, tripId, "en-route", null);
            ok("PUT", "/api/driver/location", driver, Map.of("lat", lat + 0.001, "lng", lng));
            assertEquals(lat + 0.001, ok("GET", "/api/customer/trips/" + tripId, customer, null).path("driverLat").asDouble(), 1e-5);
            act(driver, tripId, "arrived", null);
            String code = trip.path("startCode").asText();
            var wrong = call("POST", "/api/driver/trips/" + tripId + "/start", driver, Map.of("code", code.equals("0000") ? "1111" : "0000"));
            assertEquals("WRONG_CODE", wrong.error());
            assertEquals(4, wrong.body().path("attemptsLeft").asInt());
            assertEquals("IN_PROGRESS", act(driver, tripId, "start", Map.of("code", code)));
            assertEquals("WRONG_STATE", call("POST", "/api/customer/trips/" + tripId + "/cancel", customer, null).error());
            assertEquals("COMPLETED", act(driver, tripId, "complete", null));
            assertEquals(0, ok("GET", "/api/driver/wallet", driver, null).path("debt").asDouble(), "nothing before the cash");
            act(driver, tripId, "confirm-cash", null);
            act(driver, tripId, "confirm-cash", null);
        } finally {
            jdbc.update("UPDATE settings SET value = '0.05' WHERE `key` = 'commission_rate'");
        }

        var wallet = ok("GET", "/api/driver/wallet", driver, null);
        assertEquals(35.0, wallet.path("cashCollected").asDouble());
        assertEquals(1.75, wallet.path("commission").asDouble());
        assertEquals(1.75, wallet.path("debt").asDouble());
        assertEquals(-1.75, wallet.path("balance").asDouble());

        Person admin = admin();
        var settlement = Map.of("amount", 1.75, "idempotencyKey", UUID.randomUUID().toString());
        ok("POST", "/api/admin/drivers/" + driver.id() + "/settlements", admin, settlement);
        var after = ok("POST", "/api/admin/drivers/" + driver.id() + "/settlements", admin, settlement);
        assertEquals(0, after.path("debt").asDouble());
        assertEquals(3, after.path("entries").size(), "one settlement although sent twice");
        assertThrows(Exception.class, () -> jdbc.update("UPDATE ledger_entries SET amount = 0 WHERE driver_id = ?", driver.id()));
        assertThrows(Exception.class, () -> jdbc.update("DELETE FROM ledger_entries WHERE driver_id = ?", driver.id()));
    }

    @Test
    void onlyOneOfTwoSimultaneousAcceptsWins() throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 15; round++) {
                newArea();
                Person customer = person(Role.CUSTOMER);
                Person a = onlineDriver(), b = onlineDriver();
                long requestId = request(customer);
                long offerA = offer(a, requestId, 30), offerB = offer(b, requestId, 31);
                var results = together(pool,
                    () -> call("POST", "/api/customer/offers/" + offerA + "/accept", customer, null),
                    () -> call("POST", "/api/customer/offers/" + offerB + "/accept", customer, null));
                assertEquals(List.of(200, 409), results.stream().map(Answer::status).sorted().toList(), results.toString());
                assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM trips WHERE request_id = ?", Integer.class, requestId));
            }
        } finally {
            pool.shutdown();
        }
    }

    @Test
    void oneDriverCannotBeWonByTwoCustomersAtOnce() throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 15; round++) {
                newArea();
                Person first = person(Role.CUSTOMER), second = person(Role.CUSTOMER), driver = onlineDriver();
                long offer1 = offer(driver, request(first), 30), offer2 = offer(driver, request(second), 30);
                var results = together(pool,
                    () -> call("POST", "/api/customer/offers/" + offer1 + "/accept", first, null),
                    () -> call("POST", "/api/customer/offers/" + offer2 + "/accept", second, null));
                assertEquals(List.of(200, 409), results.stream().map(Answer::status).sorted().toList(), results.toString());
                assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM trips WHERE driver_id = ?", Integer.class, driver.id()));
            }
        } finally {
            pool.shutdown();
        }
    }

    // Two customers each accept a different driver while both drivers have bid on both requests.
    @Test
    void crossedBidsNeverFailWithAServerError() throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 10; round++) {
                newArea();
                Person first = person(Role.CUSTOMER), second = person(Role.CUSTOMER);
                Person a = onlineDriver(), b = onlineDriver();
                long r1 = request(first), r2 = request(second);
                long a1 = offer(a, r1, 30), b2 = offer(b, r2, 30);
                offer(a, r2, 31);
                offer(b, r1, 31);
                var results = together(pool,
                    () -> call("POST", "/api/customer/offers/" + a1 + "/accept", first, null),
                    () -> call("POST", "/api/customer/offers/" + b2 + "/accept", second, null));
                assertEquals(List.of(200, 200), results.stream().map(Answer::status).toList(), results.toString());
            }
        } finally {
            pool.shutdown();
        }
    }

    static List<Answer> together(ExecutorService pool, Callable<Answer> one, Callable<Answer> two) throws Exception {
        var gate = new CyclicBarrier(2);
        var futures = List.of(one, two).stream().map(c -> pool.submit(() -> {
            gate.await();
            return c.call();
        })).toList();
        return List.of(futures.get(0).get(30, TimeUnit.SECONDS), futures.get(1).get(30, TimeUnit.SECONDS));
    }

    @Test
    void pricesLimitsAndOneOpenRequest() {
        Person customer = person(Role.CUSTOMER), driver = onlineDriver();
        assertEquals("PRICE_OUT_OF_RANGE", call("POST", "/api/customer/requests", customer, ride(1)).error());
        assertEquals("PRICE_OUT_OF_RANGE", call("POST", "/api/customer/requests", customer, ride(5000)).error());
        assertEquals("PRICE_OUT_OF_RANGE", call("POST", "/api/customer/requests", customer, ride(30.001)).error());
        var first = call("POST", "/api/customer/requests", customer, ride(30), "Idempotency-Key", "k1");
        var again = call("POST", "/api/customer/requests", customer, ride(30), "Idempotency-Key", "k1");
        assertEquals(first.body(), again.body());
        assertEquals("REQUEST_OPEN", call("POST", "/api/customer/requests", customer, ride(30), "Idempotency-Key", "k2").error());
        long requestId = first.body().path("requestId").asLong();
        assertEquals("PRICE_OUT_OF_RANGE", call("POST", "/api/driver/requests/" + requestId + "/offers", driver, Map.of("price", 5000)).error());
    }

    @Test
    void expiredAndCancelledThingsCannotBeUsed() {
        Person customer = person(Role.CUSTOMER), driver = onlineDriver();
        long requestId = request(customer);
        long offerId = offer(driver, requestId, 30);
        jdbc.update("UPDATE offers SET expires_at = CURRENT_TIMESTAMP(3) - INTERVAL 1 SECOND WHERE id = ?", offerId);
        assertEquals(0, ok("GET", "/api/customer/current", customer, null).path("offers").size());
        assertEquals("OFFER_CLOSED", call("POST", "/api/customer/offers/" + offerId + "/accept", customer, null).error());
        ok("POST", "/api/customer/requests/" + requestId + "/cancel", customer, null);
        assertEquals("REQUEST_CLOSED", call("POST", "/api/driver/requests/" + requestId + "/offers", driver, Map.of("price", 30)).error());

        long second = request(customer);
        jdbc.update("UPDATE ride_requests SET expires_at = CURRENT_TIMESTAMP(3) - INTERVAL 1 SECOND WHERE id = ?", second);
        assertTrue(ok("GET", "/api/customer/current", customer, null).path("request").isNull());
        assertEquals("REQUEST_CLOSED", call("POST", "/api/driver/requests/" + second + "/offers", driver, Map.of("price", 30)).error());
        request(customer);
    }

    @Test
    void whoMayReceiveRequests() {
        Person customer = person(Role.CUSTOMER);
        long requestId = request(customer);

        Person pending = person(Role.DRIVER);
        ok("PUT", "/api/driver/vehicle", pending, Map.of("make", "a", "model", "b", "color", "c", "plate", "d", "seats", 4));
        assertEquals("NOT_APPROVED", call("PUT", "/api/driver/availability", pending, Map.of("online", true, "lat", lat, "lng", lng)).error());

        Person stale = onlineDriver();
        jdbc.update("UPDATE driver_presence SET updated_at = CURRENT_TIMESTAMP(3) - INTERVAL 5 MINUTE WHERE driver_id = ?", stale.id());
        assertEquals(0, ok("GET", "/api/driver/current", stale, null).path("requests").size());
        assertEquals("NOT_ELIGIBLE", call("POST", "/api/driver/requests/" + requestId + "/offers", stale, Map.of("price", 30)).error());

        Person far = onlineDriver();
        ok("PUT", "/api/driver/location", far, Map.of("lat", lat + 0.5, "lng", lng));
        assertEquals(0, ok("GET", "/api/driver/current", far, null).path("requests").size());

        Person indebted = onlineDriver();
        jdbc.update("INSERT INTO ledger_entries (driver_id, type, amount, currency, created_by) VALUES (?, 'ADJUSTMENT', -101, 'SAR', ?)",
            indebted.id(), indebted.id());
        assertTrue(ok("GET", "/api/driver/current", indebted, null).path("blocked").asBoolean());
        assertEquals("DEBT_LIMIT", call("POST", "/api/driver/requests/" + requestId + "/offers", indebted, Map.of("price", 30)).error());
    }

    @Test
    void noNewWorkUntilTheCashIsConfirmed() {
        Person customer = person(Role.CUSTOMER), driver = onlineDriver();
        long offerId = offer(driver, request(customer), 30);
        long trip = ok("POST", "/api/customer/offers/" + offerId + "/accept", customer, null).path("id").asLong();
        act(driver, trip, "en-route", null);
        act(driver, trip, "arrived", null);
        act(driver, trip, "start", Map.of("code", ok("GET", "/api/customer/trips/" + trip, customer, null).path("startCode").asText()));
        act(driver, trip, "complete", null);

        long next = request(person(Role.CUSTOMER));
        assertEquals("NOT_ELIGIBLE", call("POST", "/api/driver/requests/" + next + "/offers", driver, Map.of("price", 30)).error());
        act(driver, trip, "confirm-cash", null);
        offer(driver, next, 30);
    }

    @Test
    void othersCannotSeeOrTouchARide() {
        Person customer = person(Role.CUSTOMER), driver = onlineDriver();
        Person stranger = person(Role.CUSTOMER), otherDriver = onlineDriver();
        long requestId = request(customer);
        long offerId = offer(driver, requestId, 30);
        assertEquals(404, call("POST", "/api/customer/offers/" + offerId + "/accept", stranger, null).status());
        assertEquals(404, call("POST", "/api/customer/requests/" + requestId + "/cancel", stranger, null).status());
        long trip = ok("POST", "/api/customer/offers/" + offerId + "/accept", customer, null).path("id").asLong();
        assertEquals(404, call("GET", "/api/customer/trips/" + trip, stranger, null).status());
        assertEquals(404, call("GET", "/api/customer/trips/" + trip, stranger, null).status());
        assertEquals(404, call("POST", "/api/driver/trips/" + trip + "/en-route", otherDriver, null).status());
        assertEquals(403, call("GET", "/api/driver/current", customer, null).status());
        assertEquals(403, call("GET", "/api/admin/drivers", driver, null).status());
        assertEquals(401, call("GET", "/api/customer/current", null, null).status());

        // The driver cancels: the trip and its request end, and both are free again.
        assertEquals("CANCELLED", act(driver, trip, "cancel", null));
        var view = ok("GET", "/api/customer/trips/" + trip, customer, null);
        assertTrue(view.path("driverPhone").isMissingNode() && view.path("startCode").isMissingNode());
        offer(driver, request(customer), 30);
    }

    private final java.util.concurrent.atomic.AtomicBoolean notified = new java.util.concurrent.atomic.AtomicBoolean();

    @Test
    void eventsReachTheRightUsersOverTheSocket() throws Exception {
        Person customer = person(Role.CUSTOMER), driver = onlineDriver();
        var driverEvents = listen(driver);
        var customerEvents = listen(customer);
        notified.set(false);

        long requestId = request(customer);
        assertEquals("request.new", nextEvent(driverEvents).path("type").asText());
        offer(driver, requestId, 30);
        var offerEvent = nextEvent(customerEvents);
        assertEquals("offer.new", offerEvent.path("type").asText());
        assertEquals(requestId, offerEvent.path("requestId").asLong());
        ok("POST", "/api/customer/offers/" + offerEvent.path("offerId").asLong() + "/accept", customer, null);
        assertEquals("trip.updated", nextEvent(driverEvents).path("type").asText());
        ok("PUT", "/api/driver/location", driver, Map.of("lat", lat, "lng", lng));
        assertEquals("driver.location", nextEvent(customerEvents).path("type").asText());
        assertTrue(driverEvents.stream().allMatch(e -> e.path("type").asText().equals("notification.new")));
        // What the customer was told arrives in the open app as it is saved.
        assertTrue(notified.get(), "a notification event arrives for the customer");
    }

    // The next event that is not a notification; seeing one for the customer is noted.
    private JsonNode nextEvent(BlockingQueue<JsonNode> queue) throws Exception {
        while (true) {
            var event = next(queue);
            if (!event.path("type").asText().equals("notification.new")) return event;
            notified.set(true);
        }
    }

    BlockingQueue<JsonNode> listen(Person who) throws Exception {
        BlockingQueue<JsonNode> received = new LinkedBlockingQueue<>();
        var socket = http.newWebSocketBuilder().buildAsync(URI.create("ws://localhost:" + port + "/ws"), new WebSocket.Listener() {
            final StringBuilder text = new StringBuilder();

            @Override
            public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
                text.append(data);
                if (last) {
                    try {
                        received.add(JSON.readTree(text.toString()));
                    } catch (Exception e) {
                        throw new AssertionError(e);
                    }
                    text.setLength(0);
                }
                ws.request(1);
                return null;
            }
        }).get(10, TimeUnit.SECONDS);
        socket.sendText(JSON.writeValueAsString(Map.of("type", "auth", "token", who.token())), true).get(10, TimeUnit.SECONDS);
        assertEquals("ready", next(received).path("type").asText());
        return received;
    }

    static JsonNode next(BlockingQueue<JsonNode> events) throws InterruptedException {
        JsonNode event = events.poll(10, TimeUnit.SECONDS);
        assertNotNull(event, "no event arrived");
        return event;
    }
}
