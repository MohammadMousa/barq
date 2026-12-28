-- Feature flags (Phase 2). Defaults keep the behaviour of version 1.
INSERT INTO settings (`key`, value, description) VALUES
    ('feature_bidding', 'true', 'Drivers may offer a price other than the customer''s. Off: a driver can only accept the proposed price'),
    ('feature_cash_payment', 'true', 'Cash is offered as a payment method'),
    ('feature_online_payment', 'true', 'Online payment methods are offered'),
    ('feature_scheduled_rides', 'false', 'A request can be booked for a later time'),
    ('feature_multiple_stops', 'false', 'A request can have stops between pickup and destination');
