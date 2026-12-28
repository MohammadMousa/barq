package com.barq.admin;

import com.barq.auth.Role;
import com.barq.auth.SessionService;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/admin")
public class AdminController {

    public record StatusBody(String status) {}

    public record PasswordBody(String currentPassword, String newPassword) {}

    private final SessionService sessions;
    private final ReportService reports;
    private final ConfigAdminService config;
    private final InsightsService insights;

    public AdminController(SessionService sessions, ReportService reports, ConfigAdminService config, InsightsService insights) {
        this.insights = insights;
        this.sessions = sessions;
        this.reports = reports;
        this.config = config;
    }

    private SessionService.Session admin(String auth) {
        return sessions.require(auth, Role.ADMIN);
    }

    @GetMapping("/overview")
    public Map<String, Object> overview(@RequestHeader(value = "Authorization", required = false) String auth,
                                        @RequestParam(required = false) String from, @RequestParam(required = false) String to) {
        admin(auth);
        return reports.overview(from, to);
    }

    @GetMapping("/insights")
    public Map<String, Object> insights(@RequestHeader(value = "Authorization", required = false) String auth,
                                        @RequestParam(required = false) String from, @RequestParam(required = false) String to) {
        admin(auth);
        return insights.insights(from, to);
    }

    @GetMapping("/customers")
    public List<Map<String, Object>> customers(@RequestHeader(value = "Authorization", required = false) String auth,
                                               @RequestParam(required = false) String search) {
        admin(auth);
        return reports.customers(search);
    }

    @GetMapping("/customers/{id}")
    public Map<String, Object> customer(@RequestHeader(value = "Authorization", required = false) String auth, @PathVariable long id) {
        admin(auth);
        return reports.customer(id);
    }

    // Suspends or reactivates the whole account, in both apps.
    @PostMapping("/users/{id}/status")
    public void userStatus(@RequestHeader(value = "Authorization", required = false) String auth, @PathVariable long id,
                           @RequestBody StatusBody body) {
        reports.setUserStatus(admin(auth).userId(), id, body.status());
    }

    @GetMapping("/requests")
    public List<Map<String, Object>> requests(@RequestHeader(value = "Authorization", required = false) String auth) {
        admin(auth);
        return reports.openRequests();
    }

    @GetMapping("/requests/scheduled")
    public List<Map<String, Object>> scheduledRequests(@RequestHeader(value = "Authorization", required = false) String auth) {
        admin(auth);
        return reports.scheduledRequests();
    }

    @GetMapping("/trips")
    public List<Map<String, Object>> trips(@RequestHeader(value = "Authorization", required = false) String auth,
                                           @RequestParam(required = false) String status,
                                           @RequestParam(required = false) String from, @RequestParam(required = false) String to) {
        admin(auth);
        return reports.trips(status, from, to);
    }

    @GetMapping("/finance")
    public Map<String, Object> finance(@RequestHeader(value = "Authorization", required = false) String auth,
                                       @RequestParam(required = false) String from, @RequestParam(required = false) String to) {
        admin(auth);
        return reports.finance(from, to);
    }

    @GetMapping("/audit")
    public List<Map<String, Object>> audit(@RequestHeader(value = "Authorization", required = false) String auth) {
        admin(auth);
        return reports.audit();
    }

    @GetMapping("/config")
    public Map<String, Object> config(@RequestHeader(value = "Authorization", required = false) String auth) {
        admin(auth);
        return config.all();
    }

    @PutMapping("/config/settings")
    public Map<String, Object> settings(@RequestHeader(value = "Authorization", required = false) String auth,
                                        @RequestBody Map<String, String> values) {
        config.saveSettings(admin(auth).userId(), values);
        return config.all();
    }

    @PutMapping("/config/fare-rules/{country}")
    public Map<String, Object> fares(@RequestHeader(value = "Authorization", required = false) String auth,
                                     @PathVariable String country, @RequestBody ConfigAdminService.FareRule rule) {
        config.saveFareRule(admin(auth).userId(), country, rule);
        return config.all();
    }

    @PutMapping("/config/payment-methods/{key}")
    public Map<String, Object> payments(@RequestHeader(value = "Authorization", required = false) String auth,
                                        @PathVariable String key, @RequestBody ConfigAdminService.PaymentMethod body) {
        config.savePaymentMethod(admin(auth).userId(), key, body);
        return config.all();
    }

    @PutMapping("/config/{list}/{key}")
    public Map<String, Object> item(@RequestHeader(value = "Authorization", required = false) String auth,
                                    @PathVariable String list, @PathVariable String key,
                                    @RequestBody ConfigAdminService.Item body) {
        config.saveItem(admin(auth).userId(), list, key, body);
        return config.all();
    }

    @PutMapping("/password")
    public void password(@RequestHeader(value = "Authorization", required = false) String auth, @RequestBody PasswordBody body) {
        config.changePassword(admin(auth), body.currentPassword(), body.newPassword());
    }
}
