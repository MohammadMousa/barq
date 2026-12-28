package com.barq.payment;

import com.barq.auth.Role;
import com.barq.auth.SessionService;
import com.barq.common.ApiException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class PaymentController {

    public record RefundBody(BigDecimal amount, Boolean chargeDriver, String reason, String idempotencyKey) {}

    public record ResolveBody(Boolean succeeded) {}

    private final SessionService sessions;
    private final PaymentService payments;
    private final ObjectMapper json;
    private final com.barq.integration.WebhookEvents events;
    private final String stripeWebhookSecret;
    private final String myfatoorahWebhookSecret;

    public PaymentController(SessionService sessions, PaymentService payments, ObjectMapper json,
                             com.barq.integration.WebhookEvents events,
                             @Value("${barq.stripe.webhook-secret:}") String stripeWebhookSecret,
                             @Value("${barq.myfatoorah.webhook-secret:}") String myfatoorahWebhookSecret) {
        this.sessions = sessions;
        this.payments = payments;
        this.json = json;
        this.events = events;
        this.stripeWebhookSecret = stripeWebhookSecret.trim();
        this.myfatoorahWebhookSecret = myfatoorahWebhookSecret.trim();
    }

    @PostMapping("/customer/trips/{id}/pay")
    public Map<String, Object> pay(@RequestHeader(value = "Authorization", required = false) String auth, @PathVariable long id) {
        return payments.checkout(sessions.require(auth, Role.CUSTOMER).userId(), id);
    }

    @PostMapping("/driver/trips/{id}/cash-instead")
    public void cashInstead(@RequestHeader(value = "Authorization", required = false) String auth, @PathVariable long id) {
        payments.cashInstead(sessions.require(auth, Role.DRIVER).userId(), id);
    }

    // Where the provider sends the customer's browser afterwards. Says only what the provider says.
    @GetMapping(value = "/payments/return/{reference}", produces = MediaType.TEXT_HTML_VALUE + ";charset=UTF-8")
    public String returned(@PathVariable String reference) {
        boolean paid = payments.returned(reference).equals("PAID");
        return PaymentPage.result(payments.customerLanguage(reference), paid);
    }

    // Webhooks only prompt the server to ask the provider; nothing in them is believed.
    @PostMapping("/payments/webhooks/stripe")
    public ResponseEntity<Void> stripe(@RequestBody String payload,
                                       @RequestHeader(value = "Stripe-Signature", required = false) String signature) throws IOException {
        if (!signedByStripe(payload, signature)) return ResponseEntity.status(400).build();
        var event = json.readTree(payload);
        String id = event.path("id").asText(), object = event.path("data").path("object").path("id").asText();
        events.once("stripe", id.isEmpty() ? com.barq.integration.WebhookEvents.hash(payload) : id, () -> payments.notified("stripe", object));
        return ResponseEntity.ok().build();
    }

    @PostMapping("/payments/webhooks/myfatoorah")
    public ResponseEntity<Void> myfatoorah(@RequestBody String payload,
                                           @RequestHeader(value = "MyFatoorah-Signature", required = false) String signature) throws IOException {
        var root = json.readTree(payload);
        // With a secret set, an unsigned or wrongly signed call is refused. Without one (a development machine) the call is
        // still only a prompt to ask the provider, so nothing in it is believed either way.
        if (!myfatoorahWebhookSecret.isEmpty() && !signedByMyFatoorah(root, signature)) return ResponseEntity.status(400).build();
        var data = root.path("Data");
        String invoice = data.path("Invoice").path("Id").asText(data.path("InvoiceId").asText(""));
        // MyFatoorah sends no event id: the same body twice is the same event.
        if (!invoice.isEmpty())
            events.once("myfatoorah", com.barq.integration.WebhookEvents.hash(payload), () -> payments.notified("myfatoorah", invoice));
        return ResponseEntity.ok().build();
    }

    // Version 2 of the payment status event: five fields in a fixed order, HMAC-SHA256, base64.
    private boolean signedByMyFatoorah(com.fasterxml.jackson.databind.JsonNode root, String header) {
        if (header == null || header.isBlank()) return false;
        var d = root.path("Data");
        String signed = "Invoice.Id=" + text(d.path("Invoice").path("Id")) +
            ",Invoice.Status=" + text(d.path("Invoice").path("Status")) +
            ",Transaction.Status=" + text(d.path("Transaction").path("Status")) +
            ",Transaction.PaymentId=" + text(d.path("Transaction").path("PaymentId")) +
            ",Invoice.ExternalIdentifier=" + text(d.path("Invoice").path("ExternalIdentifier"));
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(myfatoorahWebhookSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] expected = java.util.Base64.getEncoder().encode(mac.doFinal(signed.getBytes(StandardCharsets.UTF_8)));
            return MessageDigest.isEqual(expected, header.trim().getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            return false;
        }
    }

    private static String text(com.fasterxml.jackson.databind.JsonNode n) {
        return n.isMissingNode() || n.isNull() ? "" : n.asText();
    }

    private boolean signedByStripe(String payload, String header) {
        if (stripeWebhookSecret.isEmpty() || header == null) return false;
        String time = null;
        for (String part : header.split(",")) if (part.startsWith("t=")) time = part.substring(2);
        try {
            if (time == null || Math.abs(Instant.now().getEpochSecond() - Long.parseLong(time)) > 300) return false;
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(stripeWebhookSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] expected = HexFormat.of().formatHex(mac.doFinal((time + "." + payload).getBytes(StandardCharsets.UTF_8)))
                .getBytes(StandardCharsets.UTF_8);
            for (String part : header.split(","))
                if (part.startsWith("v1=") && MessageDigest.isEqual(expected, part.substring(3).getBytes(StandardCharsets.UTF_8))) return true;
            return false;
        } catch (GeneralSecurityException | NumberFormatException e) {
            return false;
        }
    }

    private long admin(String auth) {
        return sessions.require(auth, Role.ADMIN).userId();
    }

    @GetMapping("/admin/payments")
    public List<Map<String, Object>> list(@RequestHeader(value = "Authorization", required = false) String auth) {
        admin(auth);
        return payments.list();
    }

    @PostMapping("/admin/payments/{id}/refunds")
    public void refund(@RequestHeader(value = "Authorization", required = false) String auth, @PathVariable long id,
                       @RequestBody RefundBody body) {
        payments.refund(admin(auth), id, body.amount(), Boolean.TRUE.equals(body.chargeDriver()), body.reason(), body.idempotencyKey());
    }

    @PostMapping("/admin/refunds/{id}/resolve")
    public void resolve(@RequestHeader(value = "Authorization", required = false) String auth, @PathVariable long id,
                        @RequestBody ResolveBody body) {
        long adminId = admin(auth);
        if (body.succeeded() == null) throw ApiException.invalid("succeeded is required");
        payments.resolve(adminId, id, body.succeeded());
    }
}
