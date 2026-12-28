package com.barq.integration;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

import java.net.SocketTimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class IntegrationsTest {

    @BeforeAll
    static void fast() {
        Integrations.backoffMillis = 0;
    }

    @Test
    void aTransientFailureIsRetriedAndThenSucceeds() {
        var calls = new AtomicInteger();
        String answer = Integrations.call("t1", "read", 3, () -> {
            if (calls.incrementAndGet() < 3) throw new HttpServerErrorException(HttpStatus.BAD_GATEWAY);
            return "ok";
        });
        assertEquals("ok", answer);
        assertEquals(3, calls.get());
        assertNotNull(Integrations.lastCalls("t1").get("lastSuccessAt"));
        assertEquals("PROVIDER_ERROR", Integrations.lastCalls("t1").get("lastFailureCategory"));
    }

    @Test
    void aRefusalIsNotRetried() {
        var calls = new AtomicInteger();
        var e = assertThrows(Integrations.CallFailed.class, () -> Integrations.call("t2", "write", 3, () -> {
            calls.incrementAndGet();
            throw new HttpClientErrorException(HttpStatus.BAD_REQUEST);
        }));
        assertEquals(1, calls.get());
        assertEquals(Integrations.Category.REJECTED, e.category());
        assertEquals(400, e.httpStatus());
    }

    @Test
    void aCallThatIsNotSafeToRepeatIsTriedOnce() {
        var calls = new AtomicInteger();
        var e = assertThrows(Integrations.CallFailed.class, () -> Integrations.call("t3", "create", 1, () -> {
            calls.incrementAndGet();
            throw new ResourceAccessException("down", new SocketTimeoutException("Read timed out"));
        }));
        assertEquals(1, calls.get());
        assertEquals(Integrations.Category.TIMEOUT, e.category());
    }

    @Test
    void failuresAreCategorised() {
        assertEquals(Integrations.Category.RATE_LIMITED,
            Integrations.classify("p", "o", new HttpClientErrorException(HttpStatus.TOO_MANY_REQUESTS)).category());
        assertEquals(Integrations.Category.UNREACHABLE,
            Integrations.classify("p", "o", new ResourceAccessException("refused")).category());
        assertEquals(Integrations.Category.BAD_RESPONSE,
            Integrations.classify("p", "o", new IllegalStateException("x")).category());
    }

    @Test
    void theErrorMessageNeverCarriesTheProvidersBody() {
        var e = Integrations.classify("stripe", "POST /v1/refunds",
            new HttpClientErrorException(HttpStatus.BAD_REQUEST, "Bad", "{\"card\":\"4242424242424242\"}".getBytes(), null));
        assertFalse(e.getMessage().contains("4242"));
        assertEquals("stripe POST /v1/refunds: REJECTED 400", e.getMessage());
    }
}
