package com.barq.auth.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

// Asks Telegram for the bot's messages (long polling, so the server needs no public address). It has its own thread:
// each call waits many seconds, which would hold up the scheduled jobs.
// Only one running server may poll a bot token; give each server its own bot.
@Component
public class TelegramPoller {

    private static final Logger log = LoggerFactory.getLogger(TelegramPoller.class);

    private final TelegramClient telegram;
    private final TelegramSignInService signIn;
    private final boolean polling;
    private volatile boolean running;
    private Thread thread;
    private long offset;

    public TelegramPoller(TelegramClient telegram, TelegramSignInService signIn,
                          @Value("${barq.telegram.polling-enabled:true}") boolean polling) {
        this.telegram = telegram;
        this.signIn = signIn;
        this.polling = polling;
    }

    @EventListener(ApplicationReadyEvent.class)
    public synchronized void start() {
        if (!polling || !telegram.enabled() || thread != null) return;
        running = true;
        thread = new Thread(this::run, "telegram-bot");
        thread.setDaemon(true);
        thread.start();
        log.info("Telegram sign-in is on");
    }

    @PreDestroy
    public synchronized void stop() {
        running = false;
        if (thread != null) thread.interrupt();
    }

    private void run() {
        int failures = 0;
        while (running) {
            try {
                pollOnce(true);
                failures = 0;
            } catch (TelegramClient.TelegramException e) {
                // Say so once and then now and then; 409 means another server is polling this bot.
                if (failures++ % 20 == 0) log.warn("{}. Trying again", e.getMessage());
                pause(Math.min(60, 2L * failures));
            } catch (RuntimeException e) {
                log.warn("Telegram poll failed: {}", e.getClass().getSimpleName());
                pause(5);
            }
        }
    }

    // One round. A message that cannot be handled is skipped, so it never blocks the ones after it.
    void pollOnce(boolean wait) {
        JsonNode updates = telegram.updates(offset, wait);
        for (JsonNode update : updates) {
            offset = Math.max(offset, update.path("update_id").asLong() + 1);
            try {
                signIn.handle(update);
            } catch (TelegramClient.TelegramException e) {
                log.warn(e.getMessage());
            } catch (RuntimeException e) {
                log.warn("A Telegram message could not be handled: {}", e.getClass().getSimpleName());
            }
        }
    }

    private void pause(long seconds) {
        try {
            Thread.sleep(seconds * 1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            running = false;
        }
    }
}
