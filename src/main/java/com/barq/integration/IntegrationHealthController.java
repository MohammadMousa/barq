package com.barq.integration;

import com.barq.auth.Role;
import com.barq.auth.SessionService;
import com.barq.auth.telegram.TelegramClient;
import com.barq.geo.Maps;
import com.barq.payment.PaymentProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

// What each integration is set up to do, for the dashboard. It reads configuration only and calls no provider, so it is
// cheap and never reveals a key. "configured" is not "reachable": a failing call shows in the logs with its cid.
@RestController
public class IntegrationHealthController {

    private final SessionService sessions;
    private final JdbcTemplate jdbc;
    private final List<PaymentProvider> payments;
    private final Maps maps;
    private final TelegramClient telegram;
    private final com.barq.integration.email.EmailService email;

    public IntegrationHealthController(SessionService sessions, JdbcTemplate jdbc, List<PaymentProvider> payments,
                                       Maps maps, TelegramClient telegram,
                                       com.barq.integration.email.EmailService email) {
        this.email = email;
        this.sessions = sessions;
        this.jdbc = jdbc;
        this.payments = payments;
        this.maps = maps;
        this.telegram = telegram;
    }

    // status: UP (ready), DOWN (needed and failing) or OFF (not configured; the feature is simply unavailable).
    @GetMapping("/api/admin/integrations/health")
    public Map<String, Object> health(@RequestHeader(value = "Authorization", required = false) String auth) {
        sessions.require(auth, Role.ADMIN);
        List<Map<String, String>> items = new ArrayList<>();
        items.add(item("database", "database", database()));
        for (PaymentProvider p : payments) items.add(item("payment", p.key(), p.configured() ? "UP" : "OFF"));
        items.add(item("maps", "routing-" + maps.providerKey(), maps.exactRouting() ? "UP" : "OFF"));
        items.add(item("maps", "address-search-" + maps.providerKey(), maps.searchEnabled() ? "UP" : "OFF"));
        items.add(item("messaging", "email-" + email.providerKey(), email.enabled() ? "UP" : "OFF"));
        items.add(item("messaging", "telegram", telegram.enabled() ? "UP" : "OFF"));
        // Recent outcomes of real calls (kept in memory since the server started).
        List<Map<String, Object>> recent = new ArrayList<>();
        for (String name : Integrations.knownProviders()) {
            var last = new java.util.LinkedHashMap<String, Object>(Integrations.lastCalls(name));
            last.put("name", name);
            recent.add(last);
        }
        boolean down = items.stream().anyMatch(i -> i.get("status").equals("DOWN"));
        return Map.of("status", down ? "DOWN" : "UP", "integrations", items, "recentCalls", recent);
    }

    private static Map<String, String> item(String kind, String name, String status) {
        return Map.of("kind", kind, "name", name, "status", status);
    }

    private String database() {
        try {
            jdbc.queryForObject("SELECT 1", Integer.class);
            return "UP";
        } catch (RuntimeException e) {
            return "DOWN";
        }
    }
}
