-- Cash ride: drivers, requests, offers, trips and the driver ledger.

-- Per country because amounts depend on the currency. The seeded values are placeholders to tune.
CREATE TABLE fare_rules (
    country_code CHAR(2)       NOT NULL PRIMARY KEY,
    base_fare    DECIMAL(12,2) NOT NULL,
    per_km       DECIMAL(12,2) NOT NULL,
    minimum_fare DECIMAL(12,2) NOT NULL,
    min_ratio    DECIMAL(4,2)  NOT NULL, -- lowest accepted price, as a share of the suggested fare
    max_ratio    DECIMAL(4,2)  NOT NULL,
    debt_limit   DECIMAL(12,2) NOT NULL, -- commission debt above this stops new offers
    CONSTRAINT fk_fare_country FOREIGN KEY (country_code) REFERENCES countries (code)
);

INSERT INTO fare_rules VALUES
    ('SA',   7.00,  2.00,  10.00, 0.60, 3.00,  100.00),
    ('EG',  15.00,  7.00,  25.00, 0.60, 3.00,  300.00),
    ('DZ', 100.00, 40.00, 150.00, 0.60, 3.00, 2000.00);

INSERT INTO settings (`key`, value, description) VALUES
    ('commission_rate', '0.05', 'Platform commission, as a fraction of the fare'),
    ('request_ttl_seconds', '300', 'How long a request waits for the customer to choose an offer'),
    ('offer_ttl_seconds', '60', 'How long a driver offer stays open'),
    ('search_radius_m', '5000', 'How far from the pickup drivers are searched'),
    ('location_stale_seconds', '60', 'A driver with an older location is not available'),
    ('max_trip_km', '150', 'Longest route that can be requested');

CREATE TABLE driver_profiles (
    user_id       BIGINT      NOT NULL PRIMARY KEY,
    status        ENUM('PENDING','APPROVED','REJECTED','SUSPENDED') NOT NULL DEFAULT 'PENDING',
    vehicle_make  VARCHAR(60) NOT NULL,
    vehicle_model VARCHAR(60) NOT NULL,
    vehicle_color VARCHAR(40) NOT NULL,
    plate         VARCHAR(20) NOT NULL,
    seats         TINYINT     NOT NULL,
    CONSTRAINT fk_driver_user FOREIGN KEY (user_id) REFERENCES users (id)
);

-- Where an online driver is now. One row per driver, overwritten.
CREATE TABLE driver_presence (
    driver_id  BIGINT        NOT NULL PRIMARY KEY,
    online     BOOLEAN       NOT NULL,
    lat        DECIMAL(9,6)  NOT NULL,
    lng        DECIMAL(9,6)  NOT NULL,
    accuracy_m DECIMAL(8,1)  NULL,
    heading    DECIMAL(5,1)  NULL,
    updated_at TIMESTAMP(3)  NOT NULL,
    INDEX idx_presence_area (online, lat, lng),
    CONSTRAINT fk_presence_driver FOREIGN KEY (driver_id) REFERENCES driver_profiles (user_id)
);

CREATE TABLE ride_requests (
    id              BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
    customer_id     BIGINT        NOT NULL,
    service         ENUM('RIDE','PARCEL') NOT NULL DEFAULT 'RIDE',
    status          ENUM('OPEN','ASSIGNED','CANCELLED','EXPIRED') NOT NULL DEFAULT 'OPEN',
    country_code    CHAR(2)       NOT NULL,
    currency        CHAR(3)       NOT NULL,
    pickup_lat      DECIMAL(9,6)  NOT NULL,
    pickup_lng      DECIMAL(9,6)  NOT NULL,
    pickup_address  VARCHAR(255)  NULL,
    dropoff_lat     DECIMAL(9,6)  NOT NULL,
    dropoff_lng     DECIMAL(9,6)  NOT NULL,
    dropoff_address VARCHAR(255)  NULL,
    passengers      TINYINT       NOT NULL,
    notes           VARCHAR(500)  NULL,
    distance_m      INT           NOT NULL,
    duration_s      INT           NOT NULL,
    suggested_fare  DECIMAL(12,2) NOT NULL,
    min_price       DECIMAL(12,2) NOT NULL,
    max_price       DECIMAL(12,2) NOT NULL,
    proposed_price  DECIMAL(12,2) NOT NULL,
    idempotency_key VARCHAR(64)   NULL,
    expires_at      TIMESTAMP(3)  NOT NULL,
    created_at      TIMESTAMP(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    -- One open request per customer, enforced by the database.
    open_customer   BIGINT AS (IF(status = 'OPEN', customer_id, NULL)) STORED,
    UNIQUE KEY uq_request_open (open_customer),
    UNIQUE KEY uq_request_key (customer_id, idempotency_key),
    INDEX idx_request_area (status, pickup_lat, pickup_lng),
    CONSTRAINT fk_request_customer FOREIGN KEY (customer_id) REFERENCES users (id)
);

CREATE TABLE offers (
    id           BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
    request_id   BIGINT        NOT NULL,
    driver_id    BIGINT        NOT NULL,
    price        DECIMAL(12,2) NOT NULL,
    status       ENUM('PENDING','ACCEPTED','REJECTED','EXPIRED','WITHDRAWN') NOT NULL DEFAULT 'PENDING',
    expires_at   TIMESTAMP(3)  NOT NULL,
    created_at   TIMESTAMP(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    -- One pending offer per driver and request.
    pending_key  VARCHAR(41) AS (IF(status = 'PENDING', CONCAT(request_id, ':', driver_id), NULL)) STORED,
    UNIQUE KEY uq_offer_pending (pending_key),
    INDEX idx_offer_request (request_id, status),
    INDEX idx_offer_driver (driver_id, status),
    CONSTRAINT fk_offer_request FOREIGN KEY (request_id) REFERENCES ride_requests (id),
    CONSTRAINT fk_offer_driver FOREIGN KEY (driver_id) REFERENCES driver_profiles (user_id)
);

CREATE TABLE trips (
    id                BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
    request_id        BIGINT        NOT NULL UNIQUE,
    offer_id          BIGINT        NOT NULL UNIQUE,
    customer_id       BIGINT        NOT NULL,
    driver_id         BIGINT        NOT NULL,
    status            ENUM('DRIVER_ASSIGNED','DRIVER_EN_ROUTE','DRIVER_ARRIVED','IN_PROGRESS','COMPLETED','CANCELLED')
                      NOT NULL DEFAULT 'DRIVER_ASSIGNED',
    fare              DECIMAL(12,2) NOT NULL,
    currency          CHAR(3)       NOT NULL,
    commission_rate   DECIMAL(6,4)  NOT NULL, -- locked when the offer is accepted
    commission_amount DECIMAL(12,2) NOT NULL,
    payment_method    VARCHAR(30)   NOT NULL DEFAULT 'cash',
    start_code        CHAR(4)       NOT NULL,
    start_attempts    TINYINT       NOT NULL DEFAULT 0,
    cancelled_by      BIGINT        NULL,
    created_at        TIMESTAMP(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    completed_at      TIMESTAMP(3)  NULL,
    cash_confirmed_at TIMESTAMP(3)  NULL,
    -- A driver and a customer each have at most one running trip, enforced by the database.
    active_driver     BIGINT AS (IF(status IN ('COMPLETED','CANCELLED'), NULL, driver_id)) STORED,
    active_customer   BIGINT AS (IF(status IN ('COMPLETED','CANCELLED'), NULL, customer_id)) STORED,
    UNIQUE KEY uq_trip_driver (active_driver),
    UNIQUE KEY uq_trip_customer (active_customer),
    INDEX idx_trip_driver (driver_id, status),
    INDEX idx_trip_customer (customer_id, status),
    CONSTRAINT fk_trip_request FOREIGN KEY (request_id) REFERENCES ride_requests (id),
    CONSTRAINT fk_trip_offer FOREIGN KEY (offer_id) REFERENCES offers (id)
);

CREATE TABLE trip_events (
    id            BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    trip_id       BIGINT       NOT NULL,
    status        VARCHAR(20)  NOT NULL,
    actor_user_id BIGINT       NOT NULL,
    created_at    TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    INDEX idx_trip_events (trip_id),
    CONSTRAINT fk_event_trip FOREIGN KEY (trip_id) REFERENCES trips (id)
);

CREATE TABLE trip_locations (
    id         BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    trip_id    BIGINT       NOT NULL,
    lat        DECIMAL(9,6) NOT NULL,
    lng        DECIMAL(9,6) NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    INDEX idx_trip_locations (trip_id, created_at),
    CONSTRAINT fk_location_trip FOREIGN KEY (trip_id) REFERENCES trips (id)
);

-- Append-only. The driver's balance is the sum of every entry except CASH_COLLECTED (which is a record of money the
-- driver already holds). Negative balance = commission debt.
CREATE TABLE ledger_entries (
    id              BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
    driver_id       BIGINT        NOT NULL,
    type            ENUM('CASH_COLLECTED','COMMISSION','SETTLEMENT','ADJUSTMENT') NOT NULL,
    amount          DECIMAL(12,2) NOT NULL,
    currency        CHAR(3)       NOT NULL,
    trip_id         BIGINT        NULL,
    created_by      BIGINT        NOT NULL,
    note            VARCHAR(255)  NULL,
    idempotency_key VARCHAR(64)   NULL UNIQUE,
    created_at      TIMESTAMP(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    UNIQUE KEY uq_ledger_trip (trip_id, type),
    INDEX idx_ledger_driver (driver_id, currency),
    CONSTRAINT fk_ledger_driver FOREIGN KEY (driver_id) REFERENCES driver_profiles (user_id),
    CONSTRAINT fk_ledger_trip FOREIGN KEY (trip_id) REFERENCES trips (id)
);

CREATE TRIGGER trg_ledger_no_update BEFORE UPDATE ON ledger_entries FOR EACH ROW
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'ledger entries cannot be changed';
CREATE TRIGGER trg_ledger_no_delete BEFORE DELETE ON ledger_entries FOR EACH ROW
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'ledger entries cannot be deleted';
