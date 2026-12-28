package com.barq.integration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.net.SocketTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

// How Barq calls any outside service: one place for timeouts, retries of safe calls, error categories and the log line.
// An adapter wraps each remote call in call(...); business code only sees CallFailed or the adapter's own result.
// A log line names the provider, the operation, the outcome and the time, never an address, key, body or amount.
public final class Integrations {

    public enum Category {
        TIMEOUT(true), UNREACHABLE(true), RATE_LIMITED(true), PROVIDER_ERROR(true), REJECTED(false), BAD_RESPONSE(false);

        private final boolean transientFailure;

        Category(boolean transientFailure) {
            this.transientFailure = transientFailure;
        }

        // Worth trying again (when the call is safe to repeat).
        public boolean transientFailure() {
            return transientFailure;
        }
    }

    public static class CallFailed extends RuntimeException {
        private final Category category;
        private final Integer httpStatus;

        public CallFailed(String provider, String operation, Category category, Integer httpStatus, Throwable cause) {
            super(provider + " " + operation + ": " + category + (httpStatus == null ? "" : " " + httpStatus), cause);
            this.category = category;
            this.httpStatus = httpStatus;
        }

        public Category category() { return category; }

        // The provider's HTTP status, when it answered.
        public Integer httpStatus() { return httpStatus; }
    }

    private record Seen(Instant at, Category category) {}

    private static final Logger log = LoggerFactory.getLogger("integration");
    private static final Map<String, Seen> lastSuccess = new ConcurrentHashMap<>();
    private static final Map<String, Seen> lastFailure = new ConcurrentHashMap<>();

    // Pause before the second try; each next one waits twice as long. Tests set it to 0.
    static volatile long backoffMillis = 200;

    private Integrations() {}

    public static RestTemplate template(int connectMillis, int readMillis) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofMillis(connectMillis));
        factory.setReadTimeout(Duration.ofMillis(readMillis));
        return new RestTemplate(factory);
    }

    // Runs one remote call, trying up to `attempts` times when the failure is transient. Use attempts = 1 for a call that
    // is not safe to repeat (it would do the thing twice). A CallFailed already thrown by the action is kept as it is.
    public static <T> T call(String provider, String operation, int attempts, Supplier<T> action) {
        CallFailed failure = null;
        for (int attempt = 1; attempt <= Math.max(1, attempts); attempt++) {
            long started = System.nanoTime();
            try {
                T result = action.get();
                lastSuccess.put(provider, new Seen(Instant.now(), null));
                log.info("provider={} op={} outcome=OK attempt={} ms={}", provider, operation, attempt, millis(started));
                return result;
            } catch (CallFailed e) {
                failure = e;
            } catch (RuntimeException e) {
                failure = classify(provider, operation, e);
            }
            lastFailure.put(provider, new Seen(Instant.now(), failure.category()));
            log.warn("provider={} op={} outcome=FAILED category={} status={} attempt={} ms={}", provider, operation,
                failure.category(), failure.httpStatus(), attempt, millis(started));
            if (!failure.category().transientFailure() || attempt >= attempts) break;
            pause(backoffMillis << (attempt - 1));
        }
        throw failure;
    }

    static CallFailed classify(String provider, String operation, RuntimeException e) {
        if (e instanceof HttpStatusCodeException h) {
            int status = h.getStatusCode().value();
            Category c = status == 429 ? Category.RATE_LIMITED : status >= 500 ? Category.PROVIDER_ERROR : Category.REJECTED;
            return new CallFailed(provider, operation, c, status, e);
        }
        if (e instanceof ResourceAccessException) {
            boolean timeout = e.getCause() instanceof SocketTimeoutException || String.valueOf(e.getMessage()).contains("timed out");
            return new CallFailed(provider, operation, timeout ? Category.TIMEOUT : Category.UNREACHABLE, null, e);
        }
        return new CallFailed(provider, operation, Category.BAD_RESPONSE, null, e);
    }

    // Like classify, but keeps no cause: for a service whose address carries a secret (a bot token), where the HTTP
    // library's own message would repeat it.
    public static CallFailed failureWithoutCause(String provider, String operation, RuntimeException e) {
        CallFailed c = classify(provider, operation, e);
        return new CallFailed(provider, operation, c.category(), c.httpStatus(), null);
    }

    // What the health page shows for a provider: when it last answered and when and how it last failed.
    public static Map<String, Object> lastCalls(String provider) {
        var ok = lastSuccess.get(provider);
        var bad = lastFailure.get(provider);
        var out = new java.util.LinkedHashMap<String, Object>();
        out.put("lastSuccessAt", ok == null ? null : ok.at().toString());
        out.put("lastFailureAt", bad == null ? null : bad.at().toString());
        out.put("lastFailureCategory", bad == null ? null : bad.category().name());
        return out;
    }

    public static List<String> knownProviders() {
        return List.copyOf(new java.util.TreeSet<>(java.util.stream.Stream.concat(lastSuccess.keySet().stream(), lastFailure.keySet().stream()).toList()));
    }

    private static long millis(long startedNanos) {
        return (System.nanoTime() - startedNanos) / 1_000_000;
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
