package com.barq.payment;

import com.barq.common.ApiException;
import com.barq.integration.Integrations;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.Map;

// MyFatoorah's hosted payment page (v2 API). Amounts are given in the trip's currency with DisplayCurrencyIso; without
// that exact field MyFatoorah reads them in the account's own currency, which for a Kuwaiti account is many times more.
@Component
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name = "barq.payments.simulated", havingValue = "false", matchIfMissing = true)
public class MyFatoorahProvider implements PaymentProvider {

    private static final Logger log = LoggerFactory.getLogger(MyFatoorahProvider.class);
    private static final int CARD = 2;   // VISA/MASTER on the account this was checked against

    private final String key;
    private final String api;
    private final RestTemplate http;

    public MyFatoorahProvider(@Value("${barq.myfatoorah.api-key:}") String key,
                              @Value("${barq.myfatoorah.base-url:https://apitest.myfatoorah.com}") String api,
                              @Value("${barq.integration.myfatoorah.connect-timeout-ms:10000}") int connectMillis,
                              @Value("${barq.integration.myfatoorah.read-timeout-ms:25000}") int readMillis) {
        this.key = key.trim();
        this.api = api.replaceAll("/+$", "");
        this.http = Integrations.template(connectMillis, readMillis);
    }

    @Override
    public String key() {
        return "myfatoorah";
    }

    @Override
    public boolean configured() {
        return !key.isEmpty() && !api.isEmpty();
    }

    private JsonNode call(String path, Map<String, Object> body) {
        var headers = new HttpHeaders();
        headers.setBearerAuth(key);
        headers.setContentType(MediaType.APPLICATION_JSON);
        // Reading a status is safe to repeat; creating an invoice or refunding is not (it would be done twice).
        int attempts = path.startsWith("/v2/Get") ? 3 : 1;
        return Integrations.call("myfatoorah", path.substring(path.lastIndexOf('/') + 1), attempts, () -> {
            JsonNode answer = http.postForObject(api + path, new HttpEntity<>(body, headers), JsonNode.class);
            if (answer == null || !answer.path("IsSuccess").asBoolean())
                throw new Integrations.CallFailed("myfatoorah", path, Integrations.Category.REJECTED, null, null);
            return answer.path("Data");
        });
    }

    @Override
    public Checkout create(BigDecimal amount, String currency, int decimals, String reference, String returnUrl) {
        try {
            JsonNode data = call("/v2/ExecutePayment", Map.of("PaymentMethodId", CARD, "CustomerName", "Barq customer",
                "CustomerReference", reference, "InvoiceValue", amount, "DisplayCurrencyIso", currency,
                "CallBackUrl", returnUrl, "ErrorUrl", returnUrl));
            return new Checkout(data.path("InvoiceId").asText(), data.path("PaymentURL").asText());
        } catch (RuntimeException e) {
            log.warn("MyFatoorah checkout could not be created: {}", e.getClass().getSimpleName());
            throw new ApiException(502, "PAYMENT_UNAVAILABLE", "The payment service is not answering; try again or pay cash");
        }
    }

    private JsonNode status(String invoiceId) {
        return call("/v2/GetPaymentStatus", Map.of("Key", invoiceId, "KeyType", "InvoiceId"));
    }

    @Override
    public Check check(String providerRef, String reference, BigDecimal amount, String currency, int decimals) {
        try {
            JsonNode data = status(providerRef);
            String status = data.path("InvoiceStatus").asText();
            if ("Paid".equalsIgnoreCase(status)) {
                // Such as "1,250.000 SR": the amount as it was asked, in the currency it was asked in.
                var shown = new BigDecimal(data.path("InvoiceDisplayValue").asText().replaceAll("^[^0-9]*([0-9,.]+).*$", "$1").replace(",", ""));
                if (!reference.equals(data.path("CustomerReference").asText()) || shown.compareTo(amount) != 0) {
                    log.error("MyFatoorah invoice {} is paid but does not match the payment", providerRef);
                    return Check.of(Status.UNKNOWN);
                }
                String gateway = data.path("InvoiceTransactions").path(0).path("PaymentGateway").asText(null);
                return new Check(Status.PAID, providerRef, gateway == null || gateway.isBlank() ? null : gateway);
            }
            // A declined card leaves the invoice pending, so the customer can try again on the same page.
            return Check.of("Pending".equalsIgnoreCase(status) ? Status.PENDING : Status.FAILED);
        } catch (RuntimeException e) {
            log.warn("MyFatoorah invoice could not be read: {}", e.getClass().getSimpleName());
            return Check.of(Status.UNKNOWN);
        }
    }

    @Override
    public Refunded refund(String providerRef, String paymentRef, BigDecimal amount, BigDecimal paidAmount, int decimals,
                           String reason, String idempotencyKey) {
        try {
            // Refunds are given in the account's currency, so the same share of the invoice's value there.
            BigDecimal base = new BigDecimal(status(providerRef).path("InvoiceValue").asText())
                .multiply(amount).divide(paidAmount, 3, RoundingMode.HALF_UP);
            call("/v2/MakeRefund", Map.of("Key", providerRef, "KeyType", "InvoiceId", "Amount", base, "Comment", reason,
                "RefundChargeOnCustomer", false, "ServiceChargeOnCustomer", false));
            return Refunded.SUCCEEDED;
        } catch (Integrations.CallFailed e) {
            if (e.category() == Integrations.Category.REJECTED) {
                log.warn("MyFatoorah refused a refund");
                return Refunded.FAILED;
            }
            log.warn("MyFatoorah refund outcome unknown: {}", e.category());
            return Refunded.UNKNOWN;
        } catch (RuntimeException e) {
            log.warn("MyFatoorah refund outcome unknown: {}", e.getClass().getSimpleName());
            return Refunded.UNKNOWN;
        }
    }
}
