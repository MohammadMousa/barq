package com.barq.payment;

import com.barq.common.ApiException;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import java.math.BigDecimal;
import java.time.Duration;

// Stripe Checkout, through its HTTP API.
@Component
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = "barq.payments.simulated", havingValue = "false", matchIfMissing = true)
public class StripeProvider implements PaymentProvider {

    private static final Logger log = LoggerFactory.getLogger(StripeProvider.class);

    private final String key;
    private final String api;
    private final RestTemplate http;

    public StripeProvider(@Value("${barq.stripe.secret-key:}") String key,
                          @Value("${barq.stripe.api-url:https://api.stripe.com}") String api) {
        this.key = key.trim();
        this.api = api;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(10));
        factory.setReadTimeout(Duration.ofSeconds(25));
        this.http = new RestTemplate(factory);
    }

    @Override
    public String key() {
        return "stripe";
    }

    @Override
    public boolean configured() {
        return !key.isEmpty();
    }

    private JsonNode call(HttpMethod method, String path, MultiValueMap<String, String> form, String idempotencyKey) {
        var headers = new HttpHeaders();
        headers.setBearerAuth(key);
        if (form != null) headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        if (idempotencyKey != null) headers.set("Idempotency-Key", idempotencyKey);
        return http.exchange(api + path, method, new HttpEntity<>(form, headers), JsonNode.class).getBody();
    }

    private static long minor(BigDecimal amount, int decimals) {
        return amount.movePointRight(decimals).longValueExact();
    }

    @Override
    public Checkout create(BigDecimal amount, String currency, int decimals, String reference, String returnUrl) {
        var form = new LinkedMultiValueMap<String, String>();
        form.add("mode", "payment");
        form.add("success_url", returnUrl);
        form.add("cancel_url", returnUrl);
        form.add("client_reference_id", reference);
        form.add("line_items[0][quantity]", "1");
        form.add("line_items[0][price_data][currency]", currency.toLowerCase());
        form.add("line_items[0][price_data][unit_amount]", Long.toString(minor(amount, decimals)));
        form.add("line_items[0][price_data][product_data][name]", "Barq trip");
        try {
            JsonNode session = call(HttpMethod.POST, "/v1/checkout/sessions", form, reference);
            return new Checkout(session.path("id").asText(), session.path("url").asText());
        } catch (RuntimeException e) {
            log.warn("Stripe checkout could not be created: {}", e.getMessage());
            throw new ApiException(502, "PAYMENT_UNAVAILABLE", "The payment service is not answering; try again or pay cash");
        }
    }

    @Override
    public Check check(String providerRef, String reference, BigDecimal amount, String currency, int decimals) {
        try {
            JsonNode s = call(HttpMethod.GET, "/v1/checkout/sessions/" + providerRef, null, null);
            if ("paid".equals(s.path("payment_status").asText())) {
                if (!reference.equals(s.path("client_reference_id").asText()) || s.path("amount_total").asLong() != minor(amount, decimals)
                        || !currency.equalsIgnoreCase(s.path("currency").asText())) {
                    log.error("Stripe session {} is paid but does not match the payment", providerRef);
                    return Check.of(Status.UNKNOWN);
                }
                return new Check(Status.PAID, s.path("payment_intent").asText(null));
            }
            return Check.of("expired".equals(s.path("status").asText()) ? Status.FAILED : Status.PENDING);
        } catch (RuntimeException e) {
            log.warn("Stripe session could not be read: {}", e.getMessage());
            return Check.of(Status.UNKNOWN);
        }
    }

    @Override
    public void expire(String providerRef) {
        try {
            call(HttpMethod.POST, "/v1/checkout/sessions/" + providerRef + "/expire", new LinkedMultiValueMap<>(), null);
        } catch (RuntimeException e) {
            log.warn("Stripe session could not be expired: {}", e.getMessage());
        }
    }

    @Override
    public Refunded refund(String providerRef, String paymentRef, BigDecimal amount, BigDecimal paidAmount, int decimals,
                           String reason, String idempotencyKey) {
        var form = new LinkedMultiValueMap<String, String>();
        form.add("payment_intent", paymentRef);
        form.add("amount", Long.toString(minor(amount, decimals)));
        try {
            String status = call(HttpMethod.POST, "/v1/refunds", form, idempotencyKey).path("status").asText();
            return "failed".equals(status) || "canceled".equals(status) ? Refunded.FAILED : Refunded.SUCCEEDED;
        } catch (HttpClientErrorException e) {
            log.warn("Stripe refused a refund: {}", e.getStatusCode());
            return Refunded.FAILED;
        } catch (RuntimeException e) {
            log.warn("Stripe refund outcome unknown: {}", e.getMessage());
            return Refunded.UNKNOWN;
        }
    }
}
