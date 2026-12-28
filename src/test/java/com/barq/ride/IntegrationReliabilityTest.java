package com.barq.ride;

import com.barq.auth.Role;
import com.barq.integration.WebhookEvents;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class IntegrationReliabilityTest extends RideFlowTestSupport {

    @Autowired WebhookEvents events;

    @Test
    void aRepeatedWebhookDoesTheWorkOnce() {
        String key = "evt_" + UUID.randomUUID();
        var runs = new AtomicInteger();
        assertTrue(events.once("stripe", key, runs::incrementAndGet));
        assertFalse(events.once("stripe", key, runs::incrementAndGet));
        assertEquals(1, runs.get());
        assertTrue(events.once("myfatoorah", key, runs::incrementAndGet), "another provider's id is another event");
    }

    @Test
    void aFailedWebhookIsProcessedWhenTheProviderRetries() {
        String key = "evt_" + UUID.randomUUID();
        assertThrows(IllegalStateException.class, () -> events.once("stripe", key, () -> { throw new IllegalStateException(); }));
        assertTrue(events.once("stripe", key, () -> { }));
    }

    @Test
    void everyAnswerCarriesACorrelationIdAndACallersIdIsKept() throws Exception {
        var plain = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://localhost:" + port + "/api/public/config")).build(),
            java.net.http.HttpResponse.BodyHandlers.discarding());
        assertTrue(plain.headers().firstValue("X-Correlation-Id").orElse("").length() >= 8);
        var own = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://localhost:" + port + "/api/public/config"))
            .header("X-Correlation-Id", "trace-12345678").build(), java.net.http.HttpResponse.BodyHandlers.discarding());
        assertEquals("trace-12345678", own.headers().firstValue("X-Correlation-Id").orElse(""));
    }

    @Test
    void theHealthPageIsForAdministratorsAndShowsNoSecrets() {
        assertEquals(401, call("GET", "/api/admin/integrations/health", null, null).status());
        assertEquals(403, call("GET", "/api/admin/integrations/health", person(Role.CUSTOMER), null).status());
        var health = ok("GET", "/api/admin/integrations/health", admin(), null);
        assertEquals("UP", health.path("status").asText());
        assertTrue(health.toString().contains("\"database\""));
        assertFalse(health.toString().toLowerCase().contains("sk_"));
    }
}
