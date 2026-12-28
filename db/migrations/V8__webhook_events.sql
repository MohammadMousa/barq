-- Every webhook the server accepted, once. A repeated event finds its row and is ignored.
CREATE TABLE webhook_events (
    id          BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    provider    VARCHAR(30)  NOT NULL,
    event_key   VARCHAR(100) NOT NULL,
    received_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT uq_webhook_event UNIQUE (provider, event_key)
);
