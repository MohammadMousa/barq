package com.barq.payment;

import com.barq.audit.AuditService;
import com.barq.common.ApiException;
import com.barq.config.SettingsRepository;
import com.barq.ledger.LedgerService;
import com.barq.notify.NotificationService;
import com.barq.notify.NotificationType;
import com.barq.realtime.Events;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

// Online payment of completed trips. A trip counts as paid only after the provider itself says so; what an app or a
// webhook reports only makes the server ask. Calls to providers are made outside database transactions.
@Service
public class PaymentService {

    private final JdbcTemplate jdbc;
    private final SettingsRepository settings;
    private final PaymentMethods methods;
    private final LedgerService ledger;
    private final NotificationService notifications;
    private final Events events;
    private final AuditService audit;
    private final TransactionTemplate tx;
    private final String publicUrl;
    private final SecureRandom random = new SecureRandom();

    private final com.barq.integration.email.EmailService email;

    public PaymentService(JdbcTemplate jdbc, SettingsRepository settings, PaymentMethods methods, LedgerService ledger,
                          NotificationService notifications, Events events, AuditService audit,
                          PlatformTransactionManager manager, @Value("${barq.public-url:http://localhost:8083}") String publicUrl,
                          com.barq.integration.email.EmailService email) {
        this.email = email;
        this.jdbc = jdbc;
        this.settings = settings;
        this.methods = methods;
        this.ledger = ledger;
        this.notifications = notifications;
        this.events = events;
        this.audit = audit;
        this.tx = new TransactionTemplate(manager);
        this.tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.publicUrl = publicUrl.replaceAll("/+$", "");
    }

    private record Payment(long id, long tripId, String provider, String reference, String providerRef, String paymentRef,
                           String url, BigDecimal amount, String currency, String status, int ageSeconds) {}

    private List<Payment> find(String where, Object... args) {
        return jdbc.query("SELECT *, TIMESTAMPDIFF(SECOND, created_at, CURRENT_TIMESTAMP(3)) AS age FROM payments WHERE " + where,
            (rs, i) -> new Payment(rs.getLong("id"), rs.getLong("trip_id"), rs.getString("provider"), rs.getString("reference"),
                rs.getString("provider_ref"), rs.getString("provider_payment_ref"), rs.getString("checkout_url"),
                rs.getBigDecimal("amount"), rs.getString("currency"), rs.getString("status"), rs.getInt("age")), args);
    }

    private int decimals() {
        return settings.activeCountry().currencyDecimals();
    }

    private Map<String, Object> payable(long customerId, long tripId) {
        var rows = jdbc.queryForList("SELECT driver_id, fare, currency, status, payment_method, paid_at FROM trips " +
            "WHERE id = ? AND customer_id = ?", tripId, customerId);
        if (rows.isEmpty()) throw new ApiException(404, "NOT_FOUND", "No such trip");
        var trip = rows.get(0);
        if (!"COMPLETED".equals(trip.get("status"))) throw new ApiException(409, "WRONG_STATE", "The trip is not completed");
        if ("cash".equals(trip.get("payment_method"))) throw new ApiException(409, "PAY_CASH", "This trip is paid in cash");
        if (trip.get("paid_at") != null) throw alreadyPaid();
        return trip;
    }

    private static ApiException alreadyPaid() {
        return new ApiException(409, "ALREADY_PAID", "This trip is already paid");
    }

    // The address of the provider's page for this trip. Pressing again returns the same checkout while it is open.
    public Map<String, Object> checkout(long customerId, long tripId) {
        var trip = payable(customerId, tripId);
        for (Payment open : find("trip_id = ? AND status IN ('INITIATED','PROCESSING')", tripId)) {
            if (open.status().equals("INITIATED")) {
                // Another press is still talking to the provider, or it died doing so.
                if (open.ageSeconds() < 60) throw new ApiException(409, "BUSY", "The payment is being prepared");
                fail(open.id());
                continue;
            }
            var status = verify(open.id());
            if (status == PaymentProvider.Status.PAID) throw alreadyPaid();
            if (status != PaymentProvider.Status.FAILED) return Map.of("url", open.url(), "reference", open.reference());
        }
        String method = (String) trip.get("payment_method");
        var provider = methods.provider(method);
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        String reference = HexFormat.of().formatHex(bytes);
        try {
            jdbc.update("INSERT INTO payments (trip_id, provider, reference, amount, currency) VALUES (?,?,?,?,?)",
                tripId, method, reference, trip.get("fare"), trip.get("currency"));
        } catch (DuplicateKeyException e) {
            throw new ApiException(409, "BUSY", "The payment is being prepared");
        }
        long id = find("reference = ?", reference).get(0).id();
        PaymentProvider.Checkout checkout;
        try {
            checkout = provider.create((BigDecimal) trip.get("fare"), (String) trip.get("currency"), decimals(), reference,
                publicUrl + "/api/payments/return/" + reference);
        } catch (ApiException e) {
            fail(id);
            throw e;
        }
        jdbc.update("UPDATE payments SET status = 'PROCESSING', provider_ref = ?, checkout_url = ? WHERE id = ?",
            checkout.providerRef(), checkout.url(), id);
        return Map.of("url", checkout.url(), "reference", reference);
    }

    private void fail(long paymentId) {
        jdbc.update("UPDATE payments SET status = 'FAILED' WHERE id = ? AND status IN ('INITIATED','PROCESSING')", paymentId);
    }

    // Asks the provider and records the answer.
    private PaymentProvider.Status verify(long paymentId) {
        Payment p = find("id = ?", paymentId).get(0);
        if (!List.of("INITIATED", "PROCESSING", "FAILED").contains(p.status())) return PaymentProvider.Status.PAID;
        if (p.providerRef() == null) return PaymentProvider.Status.FAILED;
        var check = methods.provider(p.provider()).check(p.providerRef(), p.reference(), p.amount(), p.currency(), decimals());
        if (check.status() == PaymentProvider.Status.PAID) settle(p, check.paymentRef(), check.brand());
        else if (check.status() == PaymentProvider.Status.FAILED) fail(p.id());
        return check.status();
    }

    // Records the money once. A payment for a trip already settled another way is kept and flagged for refund.
    private void settle(Payment p, String paymentRef, String brand) {
        tx.executeWithoutResult(status -> {
            var trip = jdbc.queryForMap("SELECT customer_id, driver_id, fare, commission_amount, currency, payment_method, paid_at " +
                "FROM trips WHERE id = ? FOR UPDATE", p.tripId());
            if (jdbc.update("UPDATE payments SET status = 'PAID', paid_at = CURRENT_TIMESTAMP(3), provider_payment_ref = ?, brand = ? " +
                    "WHERE id = ? AND status IN ('INITIATED','PROCESSING','FAILED')", paymentRef, brand, p.id()) == 0) return;
            long driverId = ((Number) trip.get("driver_id")).longValue(), customerId = ((Number) trip.get("customer_id")).longValue();
            if (!p.provider().equals(trip.get("payment_method")) || trip.get("paid_at") != null) {
                jdbc.update("UPDATE payments SET needs_refund = TRUE WHERE id = ?", p.id());
                audit.record(null, "PAYMENT_NEEDS_REFUND", AuditService.Subject.PAYMENT, p.id());
                return;
            }
            jdbc.update("UPDATE trips SET paid_at = CURRENT_TIMESTAMP(3) WHERE id = ?", p.tripId());
            ledger.recordOnlineTrip(driverId, p.tripId(), p.id(), (BigDecimal) trip.get("fare"),
                (BigDecimal) trip.get("commission_amount"), (String) trip.get("currency"));
            notifications.customer(customerId, NotificationType.PAYMENT_CONFIRMED,
                "tripId", p.tripId(), "amount", trip.get("fare"), "currency", trip.get("currency"));
            notifications.driver(driverId, NotificationType.PAYMENT_CONFIRMED,
                "tripId", p.tripId(), "amount", trip.get("fare"), "currency", trip.get("currency"));
            events.customer(customerId, "trip.updated", "tripId", p.tripId());
            events.driver(driverId, "trip.updated", "tripId", p.tripId());
        });
    }

    // The driver was handed cash for a trip that was to be paid online. Only the driver can say so.
    public void cashInstead(long driverId, long tripId) {
        var rows = jdbc.queryForList("SELECT status, payment_method, paid_at FROM trips WHERE id = ? AND driver_id = ?", tripId, driverId);
        if (rows.isEmpty()) throw new ApiException(404, "NOT_FOUND", "No such trip");
        if (!"COMPLETED".equals(rows.get(0).get("status"))) throw new ApiException(409, "WRONG_STATE", "The trip is not completed");
        if ("cash".equals(rows.get(0).get("payment_method"))) return;
        if (rows.get(0).get("paid_at") != null) throw alreadyPaid();
        for (Payment open : find("trip_id = ? AND status = 'PROCESSING'", tripId)) {
            var status = verify(open.id());
            if (status == PaymentProvider.Status.PAID) throw alreadyPaid();
            methods.provider(open.provider()).expire(open.providerRef());
        }
        tx.executeWithoutResult(s -> {
            var trip = jdbc.queryForMap("SELECT customer_id, fare, commission_amount, currency, payment_method, paid_at " +
                "FROM trips WHERE id = ? FOR UPDATE", tripId);
            if (trip.get("paid_at") != null) throw alreadyPaid();
            if ("cash".equals(trip.get("payment_method"))) return;
            long customerId = ((Number) trip.get("customer_id")).longValue();
            jdbc.update("UPDATE trips SET payment_method = 'cash', cash_confirmed_at = CURRENT_TIMESTAMP(3) WHERE id = ?", tripId);
            ledger.recordCashTrip(driverId, tripId, (BigDecimal) trip.get("fare"), (BigDecimal) trip.get("commission_amount"),
                (String) trip.get("currency"));
            audit.record(driverId, "PAID_CASH_INSTEAD", AuditService.Subject.TRIP, tripId);
            notifications.customer(customerId, NotificationType.PAYMENT_CONFIRMED,
                "tripId", tripId, "amount", trip.get("fare"), "currency", trip.get("currency"));
            events.customer(customerId, "trip.updated", "tripId", tripId);
            events.driver(driverId, "trip.updated", "tripId", tripId);
        });
    }

    // The completed trip the customer still has to pay, which blocks a new request.
    public Map<String, Object> unpaidByCustomer(long customerId) {
        return jdbc.queryForList("SELECT t.id AS tripId, t.fare, t.currency, t.payment_method AS paymentMethod, " +
            "u.full_name AS driverName FROM trips t JOIN users u ON u.id = t.driver_id WHERE t.customer_id = ? " +
            "AND t.status = 'COMPLETED' AND t.payment_method <> 'cash' AND t.paid_at IS NULL ORDER BY t.id LIMIT 1", customerId)
            .stream().findFirst().orElse(null);
    }

    // Online trips of the last day still waiting for the customer's payment. They do not stop the driver working.
    public List<Map<String, Object>> awaitedByDriver(long driverId) {
        return jdbc.queryForList("SELECT t.id AS tripId, t.fare, t.currency, u.full_name AS customerName FROM trips t " +
            "JOIN users u ON u.id = t.customer_id WHERE t.driver_id = ? AND t.status = 'COMPLETED' AND t.payment_method <> 'cash' " +
            "AND t.paid_at IS NULL AND t.completed_at > CURRENT_TIMESTAMP(3) - INTERVAL 1 DAY ORDER BY t.id DESC LIMIT 3", driverId);
    }

    // Someone returned from the provider's page, or the provider called: look now rather than at the next poll.
    public String returned(String reference) {
        for (Payment p : find("reference = ?", reference)) return verify(p.id()).name();
        throw new ApiException(404, "NOT_FOUND", "No such payment");
    }

    // The language the customer who owes this payment uses.
    public String customerLanguage(String reference) {
        return jdbc.queryForList("SELECT u.language FROM payments p JOIN trips t ON t.id = p.trip_id JOIN users u ON u.id = t.customer_id " +
            "WHERE p.reference = ?", String.class, reference).stream().findFirst().orElse("en");
    }

    public void notified(String provider, String providerRef) {
        for (Payment p : find("provider = ? AND provider_ref = ?", provider, providerRef)) verify(p.id());
    }

    // The safety net where no webhook reaches the server, as on a development machine.
    @Scheduled(fixedDelayString = "${barq.payments.poll-ms:15000}", initialDelayString = "${barq.payments.poll-ms:15000}")
    public void poll() {
        for (Long id : jdbc.queryForList("SELECT id FROM payments WHERE status = 'PROCESSING' " +
                "AND created_at > CURRENT_TIMESTAMP(3) - INTERVAL 1 DAY ORDER BY id LIMIT 50", Long.class))
            verify(id);
    }

    // Once a day: online payments the 15-second poll gave up on (older than a day, still unsettled) are asked about again.
    // A customer may pay late, after the checkout page was left open; the money is real, so it must reach the ledger.
    // The provider's answer decides, as always. Thirty days back, a hundred at a time.
    @Scheduled(cron = "${barq.payments.reconcile-cron:0 30 3 * * *}")
    public int reconcile() {
        int found = 0;
        for (Long id : jdbc.queryForList("SELECT id FROM payments WHERE status IN ('PROCESSING','FAILED') AND provider_ref IS NOT NULL " +
                "AND created_at <= CURRENT_TIMESTAMP(3) - INTERVAL 1 DAY AND created_at > CURRENT_TIMESTAMP(3) - INTERVAL 30 DAY " +
                "ORDER BY id DESC LIMIT 100", Long.class)) {
            try {
                if (verify(id) == PaymentProvider.Status.PAID) {
                    found++;
                    audit.record(null, "PAYMENT_RECONCILED", AuditService.Subject.PAYMENT, id);
                }
            } catch (RuntimeException e) {
                // One provider failure must not stop the rest; the next night asks again.
                org.slf4j.LoggerFactory.getLogger(PaymentService.class).warn("reconcile payment {} failed: {}", id, e.getClass().getSimpleName());
            }
        }
        return found;
    }

    // ── refunds ──────────────────────────────────────────────────────────────

    public List<Map<String, Object>> list() {
        var payments = jdbc.queryForList("SELECT p.id, p.trip_id AS tripId, p.provider, p.provider_ref AS providerRef, p.amount, " +
            "p.currency, p.brand, p.status, p.needs_refund AS needsRefund, p.created_at AS createdAt, p.paid_at AS paidAt, " +
            "c.full_name AS customerName, d.full_name AS driverName, " +
            "(SELECT COALESCE(SUM(f.amount), 0) FROM refunds f WHERE f.payment_id = p.id AND f.status <> 'FAILED') AS refunded " +
            "FROM payments p JOIN trips t ON t.id = p.trip_id JOIN users c ON c.id = t.customer_id " +
            "JOIN users d ON d.id = t.driver_id ORDER BY p.id DESC LIMIT 200");
        for (var p : payments)
            p.put("refunds", jdbc.queryForList("SELECT id, amount, charge_driver AS chargeDriver, reason, status, " +
                "created_at AS createdAt FROM refunds WHERE payment_id = ? ORDER BY id", p.get("id")));
        return payments;
    }

    public void refund(long adminId, long paymentId, BigDecimal amount, boolean chargeDriver, String reason, String key) {
        if (key == null || key.isBlank() || key.length() > 64) throw ApiException.invalid("idempotencyKey is required");
        String why = reason == null ? "" : reason.trim();
        if (why.isEmpty() || why.length() > 255) throw ApiException.invalid("reason must say why (1-255 characters)");
        int decimals = decimals();
        Long refundId = tx.execute(status -> {
            var rows = jdbc.queryForList("SELECT amount, status, needs_refund FROM payments WHERE id = ? FOR UPDATE", paymentId);
            if (rows.isEmpty()) throw new ApiException(404, "NOT_FOUND", "No such payment");
            if (!jdbc.queryForList("SELECT 1 FROM refunds WHERE idempotency_key = ?", key).isEmpty()) return null;
            if (!List.of("PAID", "PARTIALLY_REFUNDED").contains(rows.get(0).get("status")))
                throw new ApiException(409, "WRONG_STATE", "Only a paid payment can be refunded");
            BigDecimal taken = jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM refunds WHERE payment_id = ? " +
                "AND status <> 'FAILED'", BigDecimal.class, paymentId);
            BigDecimal left = ((BigDecimal) rows.get(0).get("amount")).subtract(taken);
            if (amount == null || amount.signum() <= 0 || amount.stripTrailingZeros().scale() > decimals || amount.compareTo(left) > 0)
                throw ApiException.invalid("amount must be positive and no more than what is left (" + left + ")");
            // The driver never received a payment that was flagged for refund.
            boolean driverPays = chargeDriver && !Boolean.TRUE.equals(rows.get(0).get("needs_refund"));
            jdbc.update("INSERT INTO refunds (payment_id, amount, charge_driver, reason, idempotency_key, created_by) VALUES (?,?,?,?,?,?)",
                paymentId, amount, driverPays, why, key, adminId);
            audit.record(adminId, "REFUND_REQUESTED", AuditService.Subject.PAYMENT, paymentId, amount, settings.activeCountry().currency(), why);
            return jdbc.queryForObject("SELECT id FROM refunds WHERE idempotency_key = ?", Long.class, key);
        });
        if (refundId == null) return;   // the same submission again
        Payment p = find("id = ?", paymentId).get(0);
        var outcome = methods.provider(p.provider()).refund(p.providerRef(), p.paymentRef(), amount, p.amount(), decimals, why, key);
        if (outcome == PaymentProvider.Refunded.UNKNOWN) {
            email.toAdmins(com.barq.integration.email.EmailTemplate.REFUND_NEEDS_ATTENTION,
                Map.of("refundId", refundId, "paymentId", paymentId, "amount", amount, "currency", p.currency()));
            throw new ApiException(502, "REFUND_UNKNOWN",
                "The provider did not answer. Check its dashboard, then mark this refund as made or not made");
        }
        finish(refundId, outcome == PaymentProvider.Refunded.SUCCEEDED);
        if (outcome == PaymentProvider.Refunded.FAILED)
            throw new ApiException(502, "REFUND_REFUSED", "The provider refused the refund");
    }

    // An administrator settles a refund whose outcome the provider never told.
    public void resolve(long adminId, long refundId, boolean succeeded) {
        if (jdbc.queryForList("SELECT 1 FROM refunds WHERE id = ? AND status = 'PENDING'", refundId).isEmpty())
            throw new ApiException(409, "WRONG_STATE", "This refund is not waiting");
        audit.record(adminId, "REFUND_RESOLVED", AuditService.Subject.REFUND, refundId, null, null, succeeded ? "SUCCEEDED" : "FAILED");
        finish(refundId, succeeded);
    }

    private void finish(long refundId, boolean succeeded) {
        tx.executeWithoutResult(status -> {
            var f = jdbc.queryForMap("SELECT f.payment_id, f.amount, f.charge_driver, p.amount AS paid, p.currency, t.id AS tripId, " +
                "t.customer_id, t.driver_id, t.commission_amount FROM refunds f JOIN payments p ON p.id = f.payment_id " +
                "JOIN trips t ON t.id = p.trip_id WHERE f.id = ? FOR UPDATE", refundId);
            if (jdbc.update("UPDATE refunds SET status = ? WHERE id = ? AND status = 'PENDING'",
                    succeeded ? "SUCCEEDED" : "FAILED", refundId) == 0 || !succeeded) return;
            long paymentId = ((Number) f.get("payment_id")).longValue();
            BigDecimal amount = (BigDecimal) f.get("amount"), paid = (BigDecimal) f.get("paid");
            BigDecimal total = jdbc.queryForObject("SELECT SUM(amount) FROM refunds WHERE payment_id = ? AND status = 'SUCCEEDED'",
                BigDecimal.class, paymentId);
            jdbc.update("UPDATE payments SET status = ? WHERE id = ?",
                total.compareTo(paid) >= 0 ? "REFUNDED" : "PARTIALLY_REFUNDED", paymentId);
            long customerId = ((Number) f.get("customer_id")).longValue();
            notifications.customer(customerId, NotificationType.REFUNDED, "amount", amount, "currency", f.get("currency"));
            if (Boolean.TRUE.equals(f.get("charge_driver")))
                ledger.recordRefund(((Number) f.get("driver_id")).longValue(), paymentId, amount, paid,
                    (BigDecimal) f.get("commission_amount"), (String) f.get("currency"), decimals());
        });
    }
}
