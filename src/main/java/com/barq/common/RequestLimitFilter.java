package com.barq.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

// A ceiling on what one address can ask without signing in, so a link or a public page cannot be guessed at or hammered.
// Signed-in calls are not counted here (a mobile network puts many people behind one address). Webhooks are exempt: the
// providers call from a few addresses and retry on a refusal. Sign-in has its own, stricter limits.
// Behind a reverse proxy, set server.forward-headers-strategy=framework so the address is the visitor's, not the proxy's.
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RequestLimitFilter extends OncePerRequestFilter {

    private final RateLimiter trips;
    private final RateLimiter anonymous;
    private final boolean enabled;

    public RequestLimitFilter(@Value("${barq.rate-limit.enabled:true}") boolean enabled,
                              @Value("${barq.rate-limit.shared-trip-per-minute:60}") int tripsPerMinute,
                              @Value("${barq.rate-limit.anonymous-per-minute:240}") int anonymousPerMinute) {
        this.enabled = enabled;
        this.trips = new RateLimiter(tripsPerMinute, Duration.ofMinutes(1));
        this.anonymous = new RateLimiter(anonymousPerMinute, Duration.ofMinutes(1));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
        String path = request.getRequestURI();
        long wait = 0;
        if (enabled && path.startsWith("/api/")) {
            String ip = request.getRemoteAddr();
            if (path.startsWith("/api/public/trips/") || path.startsWith("/api/public/track/")) wait = trips.acquire(ip);
            else if (request.getHeader("Authorization") == null && !path.startsWith("/api/payments/webhooks/")) wait = anonymous.acquire(ip);
        }
        if (wait > 0) {
            response.setStatus(429);
            response.setHeader("Retry-After", Long.toString(wait));
            response.setContentType("application/json;charset=UTF-8");
            response.getOutputStream().write(("{\"error\":\"TOO_MANY_REQUESTS\",\"message\":\"Too many requests; try again later\","
                + "\"retryAfterSeconds\":" + wait + "}").getBytes(StandardCharsets.UTF_8));
            return;
        }
        chain.doFilter(request, response);
    }

    @Scheduled(fixedDelay = 600_000)
    void purge() {
        trips.purge();
        anonymous.purge();
    }
}
