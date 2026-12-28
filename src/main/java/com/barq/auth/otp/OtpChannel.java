package com.barq.auth.otp;

// How a one-time code reaches a person: Telegram today; an SMS or WhatsApp provider is one more implementation.
// A channel only delivers. It does not generate, store, check or limit codes (that is OtpCodes) and it never logs one.
public interface OtpChannel {

    class DeliveryFailed extends RuntimeException {
        private final boolean recipientGone;

        public DeliveryFailed(String message, boolean recipientGone) {
            super(message);
            this.recipientGone = recipientGone;
        }

        // The person can no longer be reached this way (for example they blocked the bot): forget the address.
        public boolean recipientGone() {
            return recipientGone;
        }
    }

    // The channel's key in configuration (`barq.sign-in.channel`).
    String key();

    boolean available();

    // `recipient` is the channel's own address (a chat id, a phone number). `language`: en or ar.
    void send(String recipient, String code, String language);
}
