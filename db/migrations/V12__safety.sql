-- Safety: document expiry dates, trip sharing links and SOS alerts.

ALTER TABLE document_types ADD COLUMN has_expiry BOOLEAN NOT NULL DEFAULT FALSE;
UPDATE document_types SET has_expiry = TRUE WHERE `key` IN ('IDENTITY', 'LICENSE', 'REGISTRATION', 'INSURANCE');

-- The administrator reads the date off the document when approving it.
ALTER TABLE driver_documents
    ADD COLUMN expires_on DATE NULL,
    ADD COLUMN expiry_warned BOOLEAN NOT NULL DEFAULT FALSE;

INSERT INTO settings (`key`, `value`, description) VALUES
    ('document_expiry_warn_days', '14', 'Days before a document expires that the driver is told');

-- A link a customer gives to someone they trust. One per trip; it stops working a little after the trip ends.
CREATE TABLE trip_shares (
    token      CHAR(32)     NOT NULL PRIMARY KEY,
    trip_id    BIGINT       NOT NULL UNIQUE,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT fk_share_trip FOREIGN KEY (trip_id) REFERENCES trips (id)
);

CREATE TABLE sos_alerts (
    id          BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
    trip_id     BIGINT        NOT NULL,
    raised_by   BIGINT        NOT NULL,
    role        ENUM('CUSTOMER','DRIVER') NOT NULL,
    lat         DECIMAL(9,6)  NULL,
    lng         DECIMAL(9,6)  NULL,
    status      ENUM('OPEN','RESOLVED') NOT NULL DEFAULT 'OPEN',
    note        VARCHAR(255)  NULL,
    created_at  TIMESTAMP(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    resolved_by BIGINT        NULL,
    resolved_at TIMESTAMP(3)  NULL,
    -- One open alert per person per trip: pressing the button again does not raise another.
    open_key    VARCHAR(40) AS (IF(status = 'OPEN', CONCAT(trip_id, '-', raised_by), NULL)) STORED,
    UNIQUE KEY uq_sos_open (open_key),
    INDEX idx_sos_status (status, id),
    CONSTRAINT fk_sos_trip FOREIGN KEY (trip_id) REFERENCES trips (id)
);
