package com.barq.ride;

import com.barq.auth.Role;
import com.barq.payment.PaymentService;
import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;

// Stripe and MyFatoorah are played by a small local server, so the real provider classes are exercised.
class PaymentFlowTest extends RideFlowTestSupport {

    static final String WEBHOOK_SECRET = "whsec_test";
    static final Map<String, Map<String, String>> SESSIONS = new ConcurrentHashMap<>();
    static final Set<String> PAID = ConcurrentHashMap.newKeySet();
    static final List<String> REFUNDS = Collections.synchronizedList(new ArrayList<>());
    static final HttpServer FAKE = fake();

    @Autowired PaymentService payments;

    @DynamicPropertySource
    static void providers(DynamicPropertyRegistry r) {
        String url = "http://localhost:" + FAKE.getAddress().getPort();
        r.add("barq.stripe.secret-key", () -> "sk_test_fake");
        r.add("barq.stripe.api-url", () -> url);
        r.add("barq.stripe.webhook-secret", () -> WEBHOOK_SECRET);
        r.add("barq.myfatoorah.api-key", () -> "fake");
        r.add("barq.myfatoorah.webhook-secret", () -> "mf_secret");
        r.add("barq.myfatoorah.base-url", () -> url);
    }

    static HttpServer fake() {
        try {
            var server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                Object answer;
                if (path.equals("/v1/checkout/sessions")) {
                    var form = form(body);
                    String id = "cs_" + UUID.randomUUID().toString().replace("-", "");
                    SESSIONS.put(id, form);
                    answer = Map.of("id", id, "url", "https://pay.example/" + id);
                } else if (path.endsWith("/expire")) {
                    answer = Map.of();
                } else if (path.startsWith("/v1/checkout/sessions/")) {
                    String id = path.substring("/v1/checkout/sessions/".length());
                    var form = SESSIONS.get(id);
                    answer = Map.of("payment_status", PAID.contains(id) ? "paid" : "unpaid", "status", "open",
                        "client_reference_id", form.get("client_reference_id"), "payment_intent", "pi_" + id,
                        "amount_total", Long.parseLong(form.get("line_items[0][price_data][unit_amount]")),
                        "currency", form.get("line_items[0][price_data][currency]"));
                } else if (path.equals("/v1/refunds")) {
                    REFUNDS.add(form(body).get("amount"));
                    answer = Map.of("status", "succeeded");
                } else if (path.equals("/v2/ExecutePayment")) {
                    var in = JSON.readTree(body);
                    assertTrue(in.has("DisplayCurrencyIso"), "the amount must be given in the trip's currency");
                    String id = Long.toString(1_000_000 + new Random().nextInt(1_000_000_000));
                    SESSIONS.put(id, Map.of("reference", in.path("CustomerReference").asText(), "amount", in.path("InvoiceValue").asText()));
                    answer = Map.of("IsSuccess", true, "Data", Map.of("InvoiceId", id, "PaymentURL", "https://pay.example/" + id));
                } else if (path.equals("/v2/GetPaymentStatus")) {
                    String id = JSON.readTree(body).path("Key").asText();
                    var s = SESSIONS.get(id);
                    answer = Map.of("IsSuccess", true, "Data", Map.of("InvoiceStatus", PAID.contains(id) ? "Paid" : "Pending",
                        "InvoiceValue", 2.43, "InvoiceDisplayValue", s.get("amount") + " SR", "CustomerReference", s.get("reference")));
                } else if (path.equals("/v2/MakeRefund")) {
                    REFUNDS.add(JSON.readTree(body).path("Amount").asText());
                    answer = Map.of("IsSuccess", true, "Data", Map.of());
                } else {
                    answer = Map.of();
                }
                byte[] out = JSON.writeValueAsBytes(answer);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, out.length);
                exchange.getResponseBody().write(out);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    static Map<String, String> form(String body) {
        Map<String, String> fields = new HashMap<>();
        for (String pair : body.split("&")) {
            String[] p = pair.split("=", 2);
            fields.put(URLDecoder.decode(p[0], StandardCharsets.UTF_8), URLDecoder.decode(p.length > 1 ? p[1] : "", StandardCharsets.UTF_8));
        }
        return fields;
    }

    record Online(Person customer, Person driver, long trip) {}

    Online completedTrip(String method) {
        Person customer = person(Role.CUSTOMER), driver = onlineDriver();
        var body = new HashMap<>(ride(40));
        body.put("paymentMethod", method);
        long requestId = ok("POST", "/api/customer/requests", customer, body).path("requestId").asLong();
        long offerId = offer(driver, requestId, 40);
        long trip = ok("POST", "/api/customer/offers/" + offerId + "/accept", customer, null).path("id").asLong();
        act(driver, trip, "en-route", null);
        act(driver, trip, "arrived", null);
        act(driver, trip, "start", Map.of("code", ok("GET", "/api/customer/trips/" + trip, customer, null).path("startCode").asText()));
        act(driver, trip, "complete", null);
        return new Online(customer, driver, trip);
    }

    String pay(Online o) {
        String url = ok("POST", "/api/customer/trips/" + o.trip() + "/pay", o.customer(), null).path("url").asText();
        return url.substring(url.lastIndexOf('/') + 1);
    }

    JsonNode wallet(Person driver) {
        return ok("GET", "/api/driver/wallet", driver, null);
    }

    int returnFromProvider(long trip) {
        String reference = jdbc.queryForObject("SELECT reference FROM payments WHERE trip_id = ? ORDER BY id DESC LIMIT 1", String.class, trip);
        return status("/api/payments/return/" + reference, null);
    }

    long webhook(String sessionId, String secret) throws Exception {
        String payload = "{\"data\":{\"object\":{\"id\":\"" + sessionId + "\"}}}";
        long now = System.currentTimeMillis() / 1000;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(), "HmacSHA256"));
        String sign = HexFormat.of().formatHex(mac.doFinal((now + "." + payload).getBytes()));
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/payments/webhooks/stripe"))
            .header("Content-Type", "application/json").header("Stripe-Signature", "t=" + now + ",v1=" + sign)
            .POST(HttpRequest.BodyPublishers.ofString(payload)).build();
        return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    double balance(Person driver) {
        return wallet(driver).path("balance").asDouble();
    }

    @Test
    void anOnlineTripIsPaidOnlyWhenTheProviderSaysSo() throws Exception {
        Online o = completedTrip("stripe");

        // The driver is free, has nothing to confirm, and the customer owes.
        var driverNow = ok("GET", "/api/driver/current", o.driver(), null);
        assertTrue(driverNow.path("trip").isNull());
        assertEquals(o.trip(), driverNow.path("awaitingPayment").get(0).path("tripId").asLong());
        assertEquals(o.trip(), ok("GET", "/api/customer/current", o.customer(), null).path("unpaid").path("tripId").asLong());
        assertEquals("UNPAID_TRIP", call("POST", "/api/customer/requests", o.customer(), ride(30)).error());
        assertEquals("WRONG_STATE", call("POST", "/api/driver/trips/" + o.trip() + "/confirm-cash", o.driver(), null).error());

        String session = pay(o);
        assertEquals(session, pay(o), "pressing pay again opens the same checkout");

        // Returning or calling the webhook without paying changes nothing.
        assertEquals(200, returnFromProvider(o.trip()));
        assertEquals(400, webhook(session, "whsec_wrong"));
        assertEquals(200, webhook(session, WEBHOOK_SECRET));
        assertEquals(0, balance(o.driver()), 0.001);

        PAID.add(session);
        assertEquals(200, webhook(session, WEBHOOK_SECRET));
        assertEquals(200, webhook(session, WEBHOOK_SECRET));
        payments.poll();

        assertEquals(38.0, balance(o.driver()), 0.001, "fare 40 less 5% commission, once");
        var trip = ok("GET", "/api/customer/trips/" + o.trip(), o.customer(), null);
        assertEquals("PAID", trip.path("paymentStatus").asText());
        assertTrue(ok("GET", "/api/customer/current", o.customer(), null).path("unpaid").isNull());
        assertEquals("ALREADY_PAID", call("POST", "/api/customer/trips/" + o.trip() + "/pay", o.customer(), null).error());
    }

    @Test
    void refundsAreLimitedRecordedOnceAndCanComeFromTheDriver() {
        Online o = completedTrip("myfatoorah");
        PAID.add(pay(o));
        assertEquals(200, returnFromProvider(o.trip()));
        assertEquals(38.0, balance(o.driver()), 0.001);

        Person admin = admin();
        long payment = jdbc.queryForObject("SELECT id FROM payments WHERE trip_id = ?", Long.class, o.trip());
        var half = Map.of("amount", 20, "chargeDriver", true, "reason", "Wrong route", "idempotencyKey", UUID.randomUUID().toString());
        ok("POST", "/api/admin/payments/" + payment + "/refunds", admin, half);
        ok("POST", "/api/admin/payments/" + payment + "/refunds", admin, half);

        assertEquals(19.0, balance(o.driver()), 0.001, "half the fare back, half the commission returned");
        assertEquals("1.215", REFUNDS.get(REFUNDS.size() - 1), "half, in the account's own currency");
        assertEquals("INVALID_REQUEST", call("POST", "/api/admin/payments/" + payment + "/refunds", admin,
            Map.of("amount", 21, "reason", "too much", "idempotencyKey", UUID.randomUUID().toString())).error());
        ok("POST", "/api/admin/payments/" + payment + "/refunds", admin,
            Map.of("amount", 20, "reason", "Goodwill", "idempotencyKey", UUID.randomUUID().toString()));
        assertEquals(19.0, balance(o.driver()), 0.001, "borne by the platform");
        assertEquals("REFUNDED", jdbc.queryForObject("SELECT status FROM payments WHERE id = ?", String.class, payment));
    }

    @Test
    void aDriverCanTakeCashInsteadAndALatePaymentIsFlagged() {
        Online o = completedTrip("stripe");
        String session = pay(o);
        ok("POST", "/api/driver/trips/" + o.trip() + "/cash-instead", o.driver(), null);

        assertEquals(-2.0, balance(o.driver()), 0.001, "cash in hand, commission owed");
        assertTrue(ok("GET", "/api/customer/current", o.customer(), null).path("unpaid").isNull());

        PAID.add(session);
        payments.poll();
        assertEquals(-2.0, balance(o.driver()), 0.001);
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM payments WHERE trip_id = ? AND needs_refund AND status = 'PAID'",
            Integer.class, o.trip()));
    }

    @Test
    void cancellationFollowsTheConfiguredState() {
        Person customer = person(Role.CUSTOMER), driver = onlineDriver(), admin = admin();
        long offerId = offer(driver, request(customer), 30);
        long trip = ok("POST", "/api/customer/offers/" + offerId + "/accept", customer, null).path("id").asLong();
        try {
            ok("PUT", "/api/admin/config/settings", admin, Map.of("customer_cancel_until", "DRIVER_ASSIGNED"));
            act(driver, trip, "en-route", null);
            assertFalse(ok("GET", "/api/customer/current", customer, null).path("trip").path("canCancel").asBoolean());
            assertEquals("WRONG_STATE", call("POST", "/api/customer/trips/" + trip + "/cancel", customer, null).error());
        } finally {
            ok("PUT", "/api/admin/config/settings", admin, Map.of("customer_cancel_until", "DRIVER_ARRIVED"));
        }
        ok("POST", "/api/customer/trips/" + trip + "/cancel", customer, null);
    }

    @Test
    void aMyFatoorahWebhookMustBeSigned() throws Exception {
        String payload = "{\"Event\":{\"Name\":\"PAYMENT_STATUS_CHANGED\"},\"Data\":{\"Invoice\":{\"Id\":\"7323798\"," +
            "\"Status\":\"PAID\",\"ExternalIdentifier\":null},\"Transaction\":{\"Status\":\"SUCCESS\",\"PaymentId\":\"0707\"}}}";
        String signed = "Invoice.Id=7323798,Invoice.Status=PAID,Transaction.Status=SUCCESS,Transaction.PaymentId=0707,Invoice.ExternalIdentifier=";
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("mf_secret".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String good = Base64.getEncoder().encodeToString(mac.doFinal(signed.getBytes(StandardCharsets.UTF_8)));
        assertEquals(400, myfatoorahWebhook(payload, null));
        assertEquals(400, myfatoorahWebhook(payload, "bad"));
        assertEquals(200, myfatoorahWebhook(payload, good));
        assertEquals(400, myfatoorahWebhook(payload.replace("PAID", "FAILED"), good), "a changed body no longer matches");
    }

    int myfatoorahWebhook(String payload, String signature) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/payments/webhooks/myfatoorah"))
            .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(payload));
        if (signature != null) request.header("MyFatoorah-Signature", signature);
        return http.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    @Test
    void aLatePaymentIsFoundByTheNightlyCheck() {
        Online o = completedTrip("stripe");
        String session = pay(o);
        long id = jdbc.queryForObject("SELECT id FROM payments WHERE trip_id = ?", Long.class, o.trip());
        // The 15-second poll has given up on it: it is older than a day. Then the customer pays late.
        jdbc.update("UPDATE payments SET created_at = CURRENT_TIMESTAMP(3) - INTERVAL 2 DAY WHERE id = ?", id);
        assertEquals(0, payments.reconcile(), "nothing paid yet, so nothing found");
        assertEquals("PROCESSING", jdbc.queryForObject("SELECT status FROM payments WHERE id = ?", String.class, id));
        PAID.add(session);
        assertTrue(payments.reconcile() >= 1);
        assertEquals("PAID", jdbc.queryForObject("SELECT status FROM payments WHERE id = ?", String.class, id));
        assertNotNull(jdbc.queryForObject("SELECT paid_at FROM trips WHERE id = ?", java.sql.Timestamp.class, o.trip()));
    }
}
