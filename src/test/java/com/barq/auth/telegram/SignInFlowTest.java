package com.barq.auth.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

// The whole sign-in against the local MySQL (docker compose up -d mysql), with a stand-in for Telegram's API.
// Uses its own database, barq_test.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SignInFlowTest {

    static final ObjectMapper JSON = new ObjectMapper();
    static final List<JsonNode> SENT = new CopyOnWriteArrayList<>();
    static final HttpServer TELEGRAM = telegramStub();

    static HttpServer telegramStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                byte[] body = exchange.getRequestBody().readAllBytes();
                String result = "true";
                if (exchange.getRequestURI().getPath().endsWith("/getMe")) result = "{\"username\":\"barq_test_bot\"}";
                else SENT.add(JSON.readTree(body));
                byte[] answer = ("{\"ok\":true,\"result\":" + result + "}").getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, answer.length);
                exchange.getResponseBody().write(answer);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void stop() {
        TELEGRAM.stop(0);
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> "jdbc:mysql://localhost:3309/barq_test?createDatabaseIfNotExist=true"
            + "&useUnicode=true&characterEncoding=UTF-8&connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true");
        r.add("spring.datasource.password", () -> System.getenv().getOrDefault("DB_ROOT_PASSWORD", "root"));
        r.add("spring.flyway.locations", () -> "filesystem:db/migrations");
        r.add("barq.telegram.bot-token", () -> "test-token");
        r.add("barq.telegram.api-url", () -> "http://127.0.0.1:" + TELEGRAM.getAddress().getPort());
        r.add("barq.telegram.polling-enabled", () -> "false");
        r.add("barq.bootstrap-admin.username", () -> "testadmin");
        r.add("barq.bootstrap-admin.password", () -> "test-password-1");
    }

    @LocalServerPort int port;
    @Autowired TelegramSignInService signIn;
    @Autowired JdbcTemplate jdbc;
    final HttpClient http = HttpClient.newHttpClient();

    record Answer(int status, JsonNode body) {}

    @BeforeEach
    void reset() {
        signIn.forgetAll();
        SENT.clear();
    }

    Answer call(String method, String path, String token, Object body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .header("Content-Type", "application/json")
            .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        if (token != null) request.header("Authorization", "Bearer " + token);
        var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        return new Answer(response.statusCode(), JSON.readTree(response.body().isEmpty() ? "{}" : response.body()));
    }

    static long newTelegramUser() {
        return ThreadLocalRandom.current().nextLong(1_000_000, 900_000_000);
    }

    static String newPhone() {
        return "+9665" + ThreadLocalRandom.current().nextInt(10_000_000, 99_999_999);
    }

    // What the bot receives when someone taps Start, then shares a contact.
    void bot(long sender, Map<String, Object> content) {
        Map<String, Object> message = new HashMap<>(content);
        message.put("chat", Map.of("id", sender, "type", "private"));
        message.put("from", Map.of("id", sender, "is_bot", false, "language_code", "en"));
        signIn.handle(JSON.valueToTree(Map.of("update_id", 1, "message", message)));
    }

    String lastCode() {
        var m = Pattern.compile("\\b(\\d{6})\\b").matcher(SENT.get(SENT.size() - 1).path("text").asText());
        assertTrue(m.find(), "no code in the last bot message");
        return m.group(1);
    }

    JsonNode startAndShare(String app, String phone, long telegramUser) throws Exception {
        var started = call("POST", "/api/auth/telegram/start", null, Map.of("app", app));
        assertEquals(200, started.status(), started.body().toString());
        String link = started.body().path("botLink").asText().replaceAll(".*start=", "");
        bot(telegramUser, Map.of("text", "/start " + link));
        bot(telegramUser, Map.of("contact", Map.of("user_id", telegramUser, "phone_number", phone, "first_name", "Sara")));
        return started.body();
    }

    Answer verify(JsonNode started, String code) throws Exception {
        return call("POST", "/api/auth/telegram/verify", null,
            Map.of("requestId", started.path("requestId").asText(), "code", code));
    }

    JsonNode signedIn(String app, String phone, long telegramUser) throws Exception {
        var started = startAndShare(app, phone, telegramUser);
        var answer = verify(started, lastCode());
        assertEquals(200, answer.status(), answer.body().toString());
        return answer.body();
    }

    @Test
    void publicConfigDescribesTheActiveCountry() throws Exception {
        var config = call("GET", "/api/public/config", null, null).body();
        assertEquals("SA", config.path("country").path("code").asText());
        assertEquals("SAR", config.path("country").path("currency").asText());
        assertEquals("السعودية", config.path("country").path("name").path("ar").asText());
        // Online methods are offered only when their account keys are set, which they are not here.
        assertEquals(1, config.path("paymentMethods").size());
        assertTrue(config.path("telegramSignIn").asBoolean());
    }

    @Test
    void firstSignInRegistersAndOneNumberCanBeCustomerAndDriver() throws Exception {
        String phone = newPhone();
        long telegramUser = newTelegramUser();

        var customer = signedIn("CUSTOMER", phone, telegramUser);
        assertTrue(customer.path("newAccount").asBoolean());
        assertEquals(phone, customer.path("user").path("phone").asText());
        assertEquals("CUSTOMER", customer.path("user").path("role").asText());

        var driver = signedIn("DRIVER", phone, telegramUser);
        assertTrue(driver.path("newAccount").asBoolean());
        assertEquals(customer.path("user").path("id").asLong(), driver.path("user").path("id").asLong());
        assertFalse(signedIn("CUSTOMER", phone, telegramUser).path("newAccount").asBoolean());

        String token = driver.path("token").asText();
        assertEquals("DRIVER", call("GET", "/api/me", token, null).body().path("role").asText());
        var updated = call("PUT", "/api/me", token, Map.of("fullName", "Sara A", "language", "ar"));
        assertEquals("ar", updated.body().path("language").asText());
        assertEquals(204, call("POST", "/api/auth/logout", token, null).status());
        assertEquals(401, call("GET", "/api/me", token, null).status());
        assertEquals(200, call("GET", "/api/me", customer.path("token").asText(), null).status());
    }

    @Test
    void aLinkedNumberGetsItsCodeAtOnce() throws Exception {
        String phone = newPhone();
        signedIn("CUSTOMER", phone, newTelegramUser());
        var started = call("POST", "/api/auth/telegram/start", null, Map.of("app", "CUSTOMER", "phone", phone)).body();
        assertTrue(started.path("codeSent").asBoolean());
        assertEquals(200, verify(started, lastCode()).status());
    }

    @Test
    void someoneElsesContactGetsNoCode() throws Exception {
        long telegramUser = newTelegramUser();
        var started = call("POST", "/api/auth/telegram/start", null, Map.of("app", "CUSTOMER")).body();
        bot(telegramUser, Map.of("text", "/start " + started.path("botLink").asText().replaceAll(".*start=", "")));
        bot(telegramUser, Map.of("contact", Map.of("user_id", telegramUser + 1, "phone_number", newPhone())));
        assertEquals("CODE_NOT_SENT", verify(started, "000000").body().path("error").asText());
    }

    @Test
    void fiveWrongCodesEndTheRequest() throws Exception {
        var started = startAndShare("CUSTOMER", newPhone(), newTelegramUser());
        String right = lastCode();
        String wrong = right.equals("000000") ? "111111" : "000000";
        for (int left = 4; left > 0; left--) {
            var answer = verify(started, wrong);
            assertEquals(401, answer.status());
            assertEquals(left, answer.body().path("attemptsLeft").asInt());
        }
        assertEquals(429, verify(started, wrong).status());
        assertEquals(404, verify(started, right).status());
    }

    @Test
    void suspensionStopsOpenSessionsAndNewOnes() throws Exception {
        String phone = newPhone();
        long telegramUser = newTelegramUser();
        String token = signedIn("CUSTOMER", phone, telegramUser).path("token").asText();
        jdbc.update("UPDATE users SET status = 'SUSPENDED' WHERE phone = ?", phone);
        assertEquals(401, call("GET", "/api/me", token, null).status());
        var started = startAndShare("CUSTOMER", phone, telegramUser);
        assertEquals("ACCOUNT_SUSPENDED", verify(started, lastCode()).body().path("error").asText());
    }

    @Test
    void theOldestSessionEndsAboveTheCap() throws Exception {
        String phone = newPhone();
        long telegramUser = newTelegramUser();
        List<String> tokens = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            signIn.forgetAll();
            tokens.add(signedIn("CUSTOMER", phone, telegramUser).path("token").asText());
            Thread.sleep(5);
        }
        assertEquals(401, call("GET", "/api/me", tokens.get(0), null).status());
        for (int i = 1; i < 6; i++) assertEquals(200, call("GET", "/api/me", tokens.get(i), null).status(), "session " + i);
    }

    @Test
    void administratorsUsePasswordsAndAreLockedOutAfterFiveTries() throws Exception {
        var ok = call("POST", "/api/auth/login", null, Map.of("username", "testadmin", "password", "test-password-1"));
        assertEquals(200, ok.status(), ok.body().toString());
        assertEquals("ADMIN", ok.body().path("user").path("role").asText());
        assertFalse(ok.body().toString().contains("password"));

        var guess = Map.of("username", "nobody-" + newTelegramUser(), "password", "wrong");
        for (int i = 0; i < 5; i++) assertEquals(401, call("POST", "/api/auth/login", null, guess).status());
        var locked = call("POST", "/api/auth/login", null, guess);
        assertEquals(429, locked.status());
        assertTrue(locked.body().path("retryAfterSeconds").asLong() > 0);
    }
}
