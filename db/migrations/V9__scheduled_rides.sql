-- A request booked for later waits as SCHEDULED, invisible to drivers, until dispatch opens before pickup time.
ALTER TABLE ride_requests
    MODIFY COLUMN status ENUM('SCHEDULED','OPEN','ASSIGNED','CANCELLED','EXPIRED') NOT NULL DEFAULT 'OPEN',
    ADD COLUMN scheduled_at TIMESTAMP(3) NULL AFTER expires_at,
    ADD INDEX idx_request_scheduled (status, scheduled_at);

INSERT INTO settings (`key`, value, description) VALUES
    ('scheduled_min_lead_minutes', '30', 'A booking must be at least this many minutes ahead'),
    ('scheduled_max_days', '7', 'A booking can be at most this many days ahead'),
    ('scheduled_open_minutes', '15', 'Dispatch opens this many minutes before the booked time'),
    ('scheduled_max_pending', '3', 'Most bookings a customer can have waiting');
