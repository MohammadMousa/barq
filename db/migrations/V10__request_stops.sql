-- Stops between pickup and destination, in order (position 1 is the first stop after pickup).
CREATE TABLE request_stops (
    request_id BIGINT       NOT NULL,
    position   TINYINT      NOT NULL,
    lat        DECIMAL(9,6) NOT NULL,
    lng        DECIMAL(9,6) NOT NULL,
    address    VARCHAR(255) NULL,
    reached_at TIMESTAMP(3) NULL,
    PRIMARY KEY (request_id, position),
    CONSTRAINT fk_stop_request FOREIGN KEY (request_id) REFERENCES ride_requests (id)
);

INSERT INTO settings (`key`, value, description) VALUES
    ('max_stops', '3', 'Most stops a ride can have between pickup and destination');
