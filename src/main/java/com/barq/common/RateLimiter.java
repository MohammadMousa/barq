package com.barq.common;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// At most `max` uses of a key in any stretch of `window`. In memory: one server, and a restart clears it.
public class RateLimiter {

    private final int max;
    private final Duration window;
    private final Map<String, Deque<Instant>> used = new ConcurrentHashMap<>();

    public RateLimiter(int max, Duration window) {
        this.max = max;
        this.window = window;
    }

    // Counts one use and returns 0, or returns the seconds to wait.
    public long acquire(String key) {
        long[] wait = {0};
        used.compute(key, (k, times) -> {
            if (times == null) times = new ArrayDeque<>();
            Instant now = Instant.now();
            while (!times.isEmpty() && times.peekFirst().isBefore(now.minus(window))) times.pollFirst();
            if (times.size() >= max) wait[0] = Math.max(1, Duration.between(now, times.peekFirst().plus(window)).toSeconds());
            else times.addLast(now);
            return times;
        });
        return wait[0];
    }

    public void reset(String key) {
        used.remove(key);
    }

    public void purge() {
        Instant old = Instant.now().minus(window);
        used.entrySet().removeIf(e -> e.getValue().isEmpty() || e.getValue().peekLast().isBefore(old));
    }

    public void clear() {
        used.clear();
    }
}
