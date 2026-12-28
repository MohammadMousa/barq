package com.barq.auth.otp;

import com.barq.common.ApiException;
import com.barq.common.RateLimiter;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// One-time codes, owned by Barq and independent of how a code reaches the person (see OtpChannel): generation, a short
// life, a limit of wrong tries and a limit of codes per phone number. Only a hash of the code is kept, tied to the
// sign-in request, and it is never logged. In memory: a code lasts minutes and a restart just means asking again.
@Component
public class OtpCodes {

    public static final Duration LIFE = Duration.ofMinutes(5);
    public static final int ATTEMPTS = 5;

    private record Pending(String phone, byte[] hash, Instant expires, int wrong) {}

    private final SecureRandom random = new SecureRandom();
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    private final RateLimiter perPhone = new RateLimiter(5, Duration.ofHours(1));

    // A new code for a request; an earlier one for the same request stops working. Refused (429) when the number has
    // had too many codes lately.
    public String issue(String requestId, String phone) {
        long wait = perPhone.acquire(phone);
        if (wait > 0) throw ApiException.tooMany(wait);
        String code = String.format("%06d", random.nextInt(1_000_000));
        pending.put(requestId, new Pending(phone, hash(requestId, code), Instant.now().plus(LIFE), 0));
        return code;
    }

    // A code that is the same every time, for a staging system with no delivery channel.
    public void issueFixed(String requestId, String phone, String code, Instant expires) {
        pending.put(requestId, new Pending(phone, hash(requestId, code), expires, 0));
    }

    public boolean has(String requestId) {
        return pending.containsKey(requestId);
    }

    public void discard(String requestId) {
        pending.remove(requestId);
    }

    // The phone number the code was issued for, when the code is right. A right code works once; the fifth wrong one
    // and an old one end the request.
    public String verify(String requestId, String code) {
        Pending p = pending.get(requestId);
        if (p == null) throw new ApiException(409, "CODE_NOT_SENT", "Share your phone number with the bot first");
        synchronized (p) {
            if (pending.get(requestId) != p) throw new ApiException(409, "CODE_NOT_SENT", "Share your phone number with the bot first");
            if (p.expires().isBefore(Instant.now())) {
                pending.remove(requestId);
                throw new ApiException(410, "CODE_EXPIRED", "The code has expired; start again");
            }
            if (!MessageDigest.isEqual(p.hash(), hash(requestId, code == null ? "" : code.trim()))) {
                int wrong = p.wrong() + 1;
                if (wrong >= ATTEMPTS) {
                    pending.remove(requestId);
                    throw new ApiException(429, "TOO_MANY_ATTEMPTS", "Too many wrong codes; start again", Map.of("attemptsLeft", 0));
                }
                pending.put(requestId, new Pending(p.phone(), p.hash(), p.expires(), wrong));
                throw new ApiException(401, "CODE_WRONG", "That code is not right", Map.of("attemptsLeft", ATTEMPTS - wrong));
            }
            pending.remove(requestId);
            return p.phone();
        }
    }

    public void purge() {
        Instant now = Instant.now();
        pending.values().removeIf(p -> p.expires().isBefore(now));
        perPhone.purge();
    }

    // For tests: as after a restart.
    public void clear() {
        pending.clear();
        perPhone.clear();
    }

    private static byte[] hash(String requestId, String code) {
        try {
            return MessageDigest.getInstance("SHA-256").digest((requestId + ":" + code).getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
