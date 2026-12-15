-- Online payment, refunds, configurable cancellation rules and languages, address search.

ALTER TABLE ride_requests ADD COLUMN payment_method VARCHAR(30) NOT NULL DEFAULT 'cash';

-- paid_at: when an online payment was confirmed with the provider. Cash trips use cash_confirmed_at.
ALTER TABLE trips ADD COLUMN paid_at TIMESTAMP(3) NULL;

CREATE TABLE payments (
    id                   BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
    trip_id              BIGINT        NOT NULL,
    provider             VARCHAR(30)   NOT NULL,
    -- Ours, random: sent to the provider and used in the return address.
    reference            CHAR(32)      NOT NULL UNIQUE,
    provider_ref         VARCHAR(255)  NULL,
    provider_payment_ref VARCHAR(255)  NULL,
    checkout_url         VARCHAR(1000) NULL,
    amount               DECIMAL(12,2) NOT NULL,
    currency             CHAR(3)       NOT NULL,
    status               ENUM('INITIATED','PROCESSING','PAID','FAILED','REFUNDED','PARTIALLY_REFUNDED') NOT NULL DEFAULT 'INITIATED',
    -- Money arrived for a trip that was already settled: it has to be given back.
    needs_refund         BOOLEAN       NOT NULL DEFAULT FALSE,
    created_at           TIMESTAMP(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    paid_at              TIMESTAMP(3)  NULL,
    -- One checkout in progress per trip, so pressing "pay" twice cannot start two.
    open_trip            BIGINT AS (IF(status IN ('INITIATED','PROCESSING'), trip_id, NULL)),
    UNIQUE KEY uq_payment_open (open_trip),
    KEY ix_payment_status (status, created_at),
    KEY ix_payment_provider_ref (provider, provider_ref),
    CONSTRAINT fk_payment_trip FOREIGN KEY (trip_id) REFERENCES trips (id)
);

CREATE TABLE refunds (
    id              BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
    payment_id      BIGINT        NOT NULL,
    amount          DECIMAL(12,2) NOT NULL,
    charge_driver   BOOLEAN       NOT NULL,
    reason          VARCHAR(255)  NOT NULL,
    -- PENDING also means "the provider did not answer": it counts as refunded until an administrator resolves it.
    status          ENUM('PENDING','SUCCEEDED','FAILED') NOT NULL DEFAULT 'PENDING',
    idempotency_key VARCHAR(64)   NOT NULL UNIQUE,
    created_by      BIGINT        NOT NULL,
    created_at      TIMESTAMP(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT fk_refund_payment FOREIGN KEY (payment_id) REFERENCES payments (id)
);

ALTER TABLE ledger_entries
    MODIFY type ENUM('CASH_COLLECTED','COMMISSION','SETTLEMENT','ADJUSTMENT','PAYOUT',
                     'ONLINE_PAYMENT','REFUND','COMMISSION_REVERSAL') NOT NULL,
    ADD COLUMN payment_id BIGINT NULL;

INSERT INTO settings (`key`, value, description) VALUES
    ('languages', 'en,ar', 'Languages the apps offer; the first is the default'),
    ('customer_cancel_until', 'DRIVER_ARRIVED', 'Last trip state in which a customer may cancel, or NONE'),
    ('driver_cancel_until', 'DRIVER_ARRIVED', 'Last trip state in which a driver may cancel, or NONE'),
    ('address_search_enabled', 'true', 'Customers can search for an address');
