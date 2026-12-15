package com.barq.realtime;

import com.barq.auth.Role;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

// Tells a user's open apps that something changed. Sent only after the change is committed. Events are hints: the apps
// read the current state from the API, so a missed one is harmless.
@Component
public class Events {

    public record Event(long userId, Role role, String type, Map<String, Object> data) {}

    private final ApplicationEventPublisher publisher;

    public Events(ApplicationEventPublisher publisher) {
        this.publisher = publisher;
    }

    public void customer(long userId, String type, Object... keysAndValues) {
        send(userId, Role.CUSTOMER, type, keysAndValues);
    }

    public void driver(long userId, String type, Object... keysAndValues) {
        send(userId, Role.DRIVER, type, keysAndValues);
    }

    private void send(long userId, Role role, String type, Object[] keysAndValues) {
        Map<String, Object> data = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) data.put((String) keysAndValues[i], keysAndValues[i + 1]);
        publisher.publishEvent(new Event(userId, role, type, data));
    }
}
