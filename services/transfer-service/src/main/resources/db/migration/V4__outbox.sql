-- #56: transactional outbox. Every transfer state change writes one row here in the transaction
-- that changes the transfer; OutboxPublisher sends unsent rows to Kafka in id order and marks them.
-- See docs/adr/004-rails-and-idempotency.md (point 8) and docs/api/transfer-events.md.
CREATE TABLE outbox (
    id             BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_id       UUID        NOT NULL UNIQUE,
    -- The Kafka key: the transfer id, so one transfer's events stay in one partition, in order.
    aggregate_id   UUID        NOT NULL,
    topic          VARCHAR(64) NOT NULL,
    event_type     VARCHAR(64) NOT NULL,
    payload        JSONB       NOT NULL,
    correlation_id VARCHAR(64),
    created_at     TIMESTAMPTZ NOT NULL,
    sent_at        TIMESTAMPTZ
);

-- The publisher reads only unsent rows, oldest first.
CREATE INDEX outbox_unsent ON outbox (id) WHERE sent_at IS NULL;
-- The clean-up deletes sent rows by age.
CREATE INDEX outbox_sent_at ON outbox (sent_at) WHERE sent_at IS NOT NULL;
