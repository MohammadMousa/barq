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

// Runs against the local MySQL (database barq_test). Routing uses the straight-line estimate.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
abstract class RideFlowTestSupport {

    static final ObjectMapper JSON = new ObjectMapper();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> "jdbc:mysql://localhost:3309/barq_test?createDatabaseIfNotExist=true"
            + "&useUnicode=true&characterEncoding=UTF-8&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true");
        r.add("spring.datasource.password", () -> System.getenv().getOrDefault("DB_ROOT_PASSWORD", "root"));
        r.add("spring.flyway.locations", () -> "filesystem:db/migrations");
        r.add("barq.routing.osrm-url", () -> "");
        // The test servers share one database, so none delivers on its own; a test that needs it calls deliver().
        r.add("barq.notifications.delay-ms", () -> "86400000");
        r.add("barq.payments.poll-ms", () -> "86400000");
    }

    @LocalServerPort int port;
    @Autowired UserRepository users;
    @Autowired SessionService sessions;
    @Autowired JdbcTemplate jdbc;
    final HttpClient http = HttpClient.newHttpClient();

    // Every test works in its own part of the map, so drivers left by other tests are never nearby.
    double lat, lng;

    @BeforeEach
    void newArea() {
        lat = ThreadLocalRandom.current().nextDouble(-60, 60);
        lng = ThreadLocalRandom.current().nextDouble(-170, 170);
    }

    record Answer(int status, JsonNode body) {
        String error() { return body.path("error").asText(); }
    }

    record Person(long id, String token) {}

    Answer call(String method, String path, Person who, Object body, String... headers) {
        try {
            var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
            if (who != null) request.header("Authorization", "Bearer " + who.token());
            if (headers.length > 0) request.headers(headers);
            var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Answer(response.statusCode(), JSON.readTree(response.body().isEmpty() ? "{}" : response.body()));
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    JsonNode ok(String method, String path, Person who, Object body) {
        var answer = call(method, path, who, body);
        assertEquals(200, answer.status(), method + " " + path + " " + answer.body());
        return answer.body();
    }

    Person person(Role role) {
        String phone = "+9665" + ThreadLocalRandom.current().nextLong(10_000_000, 99_999_999);
        long id = users.createByPhone(phone, role.name().toLowerCase(), "en").id();
        users.addRole(id, role);
        return new Person(id, sessions.create(id, role, null));
    }

    Person admin() {
        long id = users.createAdmin("admin-" + UUID.randomUUID(), "unused");
        return new Person(id, sessions.create(id, Role.ADMIN, null));
    }

    // An approved driver, online about 200 m from this test's pickup point.
    Person onlineDriver() {
        Person driver = person(Role.DRIVER);
        ok("PUT", "/api/driver/vehicle", driver, Map.of("make", "Toyota", "model", "Yaris", "color", "white", "plate", "ABC 123", "seats", 4));
        documents(driver);
        ok("POST", "/api/admin/drivers/" + driver.id() + "/status", admin(), Map.of("status", "APPROVED"));
        ok("PUT", "/api/driver/availability", driver, Map.of("online", true, "lat", lat + 0.002, "lng", lng));
        return driver;
    }

    // A smallest valid PNG header is enough for the type check.
    static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0};

    void documents(Person driver) {
        for (String type : List.of("PROFILE_PHOTO", "IDENTITY", "LICENSE", "REGISTRATION"))
            assertEquals(200, upload(driver, type, PNG).status(), type);
    }

    Answer upload(Person driver, String type, byte[] content) {
        try {
            var body = new java.io.ByteArrayOutputStream();
            body.write("--b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"f\"\r\n\r\n".getBytes());
            body.write(content);
            body.write("\r\n--b--\r\n".getBytes());
            var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/driver/documents/" + type))
                .header("Content-Type", "multipart/form-data; boundary=b").header("Authorization", "Bearer " + driver.token())
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()));
            var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Answer(response.statusCode(), JSON.readTree(response.body()));
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    Map<String, Object> ride(Object price) {
        return Map.of("pickup", Map.of("lat", lat, "lng", lng), "dropoff", Map.of("lat", lat + 0.05, "lng", lng),
            "passengers", 2, "price", price);
    }

    long request(Person customer) {
        return ok("POST", "/api/customer/requests", customer, ride(30)).path("requestId").asLong();
    }

    long offer(Person driver, long requestId, Object price) {
        return ok("POST", "/api/driver/requests/" + requestId + "/offers", driver, Map.of("price", price)).path("offerId").asLong();
    }

    String act(Person driver, long trip, String action, Object body) {
        return ok("POST", "/api/driver/trips/" + trip + "/" + action, driver, body).path("status").asText();
    }

    // Runs an accepted trip up to the confirmed cash.
    void drive(Person customer, Person driver, long trip) {
        act(driver, trip, "en-route", null);
        act(driver, trip, "arrived", null);
        String code = ok("GET", "/api/customer/trips/" + trip, customer, null).path("startCode").asText();
        act(driver, trip, "start", Map.of("code", code));
        act(driver, trip, "complete", null);
        act(driver, trip, "confirm-cash", null);
    }

    int status(String path, Person who) {
        try {
            var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
            if (who != null) request.header("Authorization", "Bearer " + who.token());
            return http.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }
}
