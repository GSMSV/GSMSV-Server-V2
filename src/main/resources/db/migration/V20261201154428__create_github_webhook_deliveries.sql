CREATE TABLE github_webhook_deliveries
(
    delivery_id VARCHAR(36) PRIMARY KEY,
    result      VARCHAR(24) NOT NULL,
    decision    VARCHAR(24) NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
