package com.barq.integration.email;

// Sends an email. SMTP is the first implementation; a mail API service is one more class. The provider only delivers:
// what to say and to whom is decided by EmailService.
public interface EmailProvider {

    record Message(String to, String subject, String text) {}

    class DeliveryFailed extends RuntimeException {
        public DeliveryFailed(String message, Throwable cause) {
            super(message, cause);
        }
    }

    // The key in configuration (`barq.email.provider`).
    String key();

    // Whether it has what it needs (for SMTP, a host).
    boolean available();

    void send(Message message);
}
