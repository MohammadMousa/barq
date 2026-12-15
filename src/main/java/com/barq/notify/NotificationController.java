package com.barq.notify;

import com.barq.auth.Role;
import com.barq.auth.SessionService;
import com.barq.common.ApiException;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

// The notifications of the app the user is signed in to.
@RestController
@RequestMapping("/api/notifications")
public class NotificationController {

    public record ReadBody(Long upToId) {}

    public record AlertsBody(Boolean enabled) {}

    private final SessionService sessions;
    private final NotificationService notifications;

    public NotificationController(SessionService sessions, NotificationService notifications) {
        this.sessions = sessions;
        this.notifications = notifications;
    }

    @GetMapping
    public Map<String, Object> list(@RequestHeader(value = "Authorization", required = false) String auth) {
        var session = sessions.require(auth, Role.CUSTOMER, Role.DRIVER);
        return notifications.list(session.userId(), session.role());
    }

    @PostMapping("/read")
    public void read(@RequestHeader(value = "Authorization", required = false) String auth, @RequestBody ReadBody body) {
        var session = sessions.require(auth, Role.CUSTOMER, Role.DRIVER);
        if (body.upToId() == null) throw ApiException.invalid("upToId is required");
        notifications.markRead(session.userId(), session.role(), body.upToId());
    }

    @PutMapping("/alerts")
    public void alerts(@RequestHeader(value = "Authorization", required = false) String auth, @RequestBody AlertsBody body) {
        var session = sessions.require(auth, Role.CUSTOMER, Role.DRIVER);
        if (body.enabled() == null) throw ApiException.invalid("enabled is required");
        notifications.setAlerts(session.userId(), body.enabled());
    }
}
