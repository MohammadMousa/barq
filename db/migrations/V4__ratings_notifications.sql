-- Ratings, notifications (kept in the database, pushed through Telegram) and driver payouts.

ALTER TABLE users ADD COLUMN telegram_alerts BOOLEAN NOT NULL DEFAULT TRUE;

ALTER TABLE trips ADD COLUMN approaching_at TIMESTAMP(3) NULL;

ALTER TABLE ledger_entries
    MODIFY type ENUM('CASH_COLLECTED','COMMISSION','SETTLEMENT','ADJUSTMENT','PAYOUT') NOT NULL;

CREATE TABLE ratings (
    id         BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    trip_id    BIGINT       NOT NULL,
    rater_id   BIGINT       NOT NULL,
    ratee_id   BIGINT       NOT NULL,
    rater_role ENUM('CUSTOMER','DRIVER') NOT NULL,
    stars      TINYINT      NOT NULL,
    review     VARCHAR(500) NULL,
    hidden     BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    -- One rating per participant per trip.
    UNIQUE KEY uq_rating (trip_id, rater_id),
    KEY ix_rating_ratee (ratee_id, rater_role),
    CONSTRAINT fk_rating_trip FOREIGN KEY (trip_id) REFERENCES trips (id)
);

CREATE TABLE notifications (
    id         BIGINT      NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id    BIGINT      NOT NULL,
    role       ENUM('CUSTOMER','DRIVER') NOT NULL,
    type       VARCHAR(40) NOT NULL,
    data       JSON        NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    read_at    TIMESTAMP(3) NULL,
    push       ENUM('NONE','PENDING','SENT','SKIPPED','FAILED') NOT NULL DEFAULT 'NONE',
    attempts   INT         NOT NULL DEFAULT 0,
    KEY ix_notification_user (user_id, role, id),
    KEY ix_notification_push (push, id),
    CONSTRAINT fk_notification_user FOREIGN KEY (user_id) REFERENCES users (id)
);

INSERT INTO settings (`key`, value, description) VALUES
    ('notify_telegram_enabled', 'true', 'Important notifications are also sent through the Telegram bot'),
    ('approaching_radius_m', '500', 'The customer is told the driver is close within this distance of the pickup');
