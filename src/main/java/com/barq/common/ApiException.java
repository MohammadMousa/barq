package com.barq.common;

import java.util.Map;

// A refused request: HTTP status, a stable code the apps act on, a message, and optional numbers.
public class ApiException extends RuntimeException {

    private final int status;
    private final String code;
    private final Map<String, Object> details;

    public ApiException(int status, String code, String message) {
        this(status, code, message, Map.of());
    }

    public ApiException(int status, String code, String message, Map<String, Object> details) {
        super(message);
        this.status = status;
        this.code = code;
        this.details = details;
    }

    public static ApiException invalid(String message) {
        return new ApiException(400, "INVALID_REQUEST", message);
    }

    public static ApiException tooMany(long retryAfterSeconds) {
        return new ApiException(429, "TOO_MANY_REQUESTS", "Too many attempts; try again later",
            Map.of("retryAfterSeconds", retryAfterSeconds));
    }

    public int status() { return status; }
    public String code() { return code; }
    public Map<String, Object> details() { return details; }
}
