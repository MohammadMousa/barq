package com.barq.common;

import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.util.LinkedHashMap;
import java.util.Map;

// Every error answers {error, message, ...}.
@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<Map<String, Object>> refused(ApiException e) {
        var response = ResponseEntity.status(e.status());
        Object retry = e.details().get("retryAfterSeconds");
        if (retry != null) response.header("Retry-After", retry.toString());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", e.code());
        body.put("message", e.getMessage());
        body.putAll(e.details());
        return response.body(body);
    }

    // Two changes collided and retrying did not help.
    @ExceptionHandler(ConcurrencyFailureException.class)
    public ResponseEntity<Map<String, Object>> busy(ConcurrencyFailureException e) {
        return refused(new ApiException(409, "BUSY", "Please try again"));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Map<String, Object>> tooLarge(MaxUploadSizeExceededException e) {
        return refused(new ApiException(413, "TOO_LARGE", "The file must be at most 5 MB"));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, Object>> unreadable(HttpMessageNotReadableException e) {
        return refused(ApiException.invalid("The request body is not valid"));
    }
}
