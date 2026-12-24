package com.barq.payment;

import java.math.BigDecimal;

// A gateway with its own hosted payment page. Barq never sees card details. "UNKNOWN" means the provider could not be
// asked: never to be read as paid or as failed.
public interface PaymentProvider {

    record Checkout(String providerRef, String url) {}

    enum Status { PAID, PENDING, FAILED, UNKNOWN }

    // brand: how the customer paid as the provider names it (for example "MADA" or "VISA"), when it says.
    record Check(Status status, String paymentRef, String brand) {
        public Check(Status status, String paymentRef) {
            this(status, paymentRef, null);
        }

        public static Check of(Status status) {
            return new Check(status, null, null);
        }
    }

    enum Refunded { SUCCEEDED, FAILED, UNKNOWN }

    // The payment method key in the configuration.
    String key();

    boolean configured();

    Checkout create(BigDecimal amount, String currency, int decimals, String reference, String returnUrl);

    // PAID only when the provider's record carries our reference and the same amount.
    Check check(String providerRef, String reference, BigDecimal amount, String currency, int decimals);

    // Stops an unpaid checkout, where the provider can.
    default void expire(String providerRef) {}

    Refunded refund(String providerRef, String paymentRef, BigDecimal amount, BigDecimal paidAmount, int decimals,
                    String reason, String idempotencyKey);
}
