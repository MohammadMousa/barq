package com.barq.realtime;

import com.barq.auth.SessionService;
import com.barq.common.ApiException;
import tools.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// /ws. The first message must be {"type":"auth","token":"..."}; after {"type":"ready"} events arrive.
// The token travels in a message, not in the address, so it is not written to access logs.
@Component
public class RealtimeSocket extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(RealtimeSocket.class);
    private static final long AUTH_SECONDS = 15;

    private record Client(WebSocketSession socket, String token, SessionService.Session session, long since) {}

    private final Map<String, Client> clients = new ConcurrentHashMap<>();
    private final SessionService sessions;
    private final ObjectMapper json;

    public RealtimeSocket(SessionService sessions, ObjectMapper json) {
        this.sessions = sessions;
        this.json = json;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession socket) {
        // Sends come from several request threads; the decorator queues them and drops a client that cannot keep up.
        var safe = new ConcurrentWebSocketSessionDecorator(socket, 5000, 64 * 1024);
        clients.put(socket.getId(), new Client(safe, null, null, System.currentTimeMillis()));
    }

    @Override
    protected void handleTextMessage(WebSocketSession socket, TextMessage message) throws IOException {
        Client client = clients.get(socket.getId());
        if (client == null || client.session() != null) return;
        try {
            var body = json.readTree(message.getPayload());
            String token = body.path("token").asText("");
            var session = sessions.require("Bearer " + token);
            clients.put(socket.getId(), new Client(client.socket(), token, session, client.since()));
            send(client, Map.of("type", "ready"));
        } catch (ApiException | tools.jackson.core.JacksonException e) {
            socket.close(CloseStatus.POLICY_VIOLATION);
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession socket, CloseStatus status) {
        clients.remove(socket.getId());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void deliver(Events.Event event) {
        var message = new java.util.LinkedHashMap<String, Object>();
        message.put("type", event.type());
        message.putAll(event.data());
        for (Client c : clients.values()) {
            if (c.session() != null && c.session().userId() == event.userId() && c.session().role() == event.role())
                send(c, message);
        }
    }

    // Closes sockets that never signed in, and those whose session has since ended.
    @Scheduled(fixedDelay = 30_000)
    public void sweep() {
        long now = System.currentTimeMillis();
        for (Client c : clients.values()) {
            boolean drop = false;
            if (c.session() == null) drop = now - c.since() > AUTH_SECONDS * 1000;
            else {
                try {
                    sessions.require("Bearer " + c.token());
                } catch (ApiException e) {
                    drop = true;
                }
            }
            if (drop) {
                try {
                    c.socket().close(CloseStatus.POLICY_VIOLATION);
                } catch (IOException ignored) {
                    clients.remove(c.socket().getId());
                }
            }
        }
    }

    private void send(Client client, Object body) {
        try {
            client.socket().sendMessage(new TextMessage(json.writeValueAsString(body)));
        } catch (IOException | RuntimeException e) {
            log.debug("Could not send to a client: {}", e.getClass().getSimpleName());
        }
    }

    @Configuration
    @EnableWebSocket
    static class Config implements WebSocketConfigurer {
        private final RealtimeSocket socket;

        Config(RealtimeSocket socket) {
            this.socket = socket;
        }

        @Override
        public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
            registry.addHandler(socket, "/ws").setAllowedOriginPatterns("*");
        }
    }
}
