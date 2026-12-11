-- Collections and disbursements, and the webhook that reports each result. See docs/design/phase3-rails.md.
CREATE TABLE momo_transaction (
    -- The operator's own id for the transaction ("financial transaction id").
    id                UUID          PRIMARY KEY,
    -- The client (the token's sub) and its reference: a client's reference is acted on once.
    client_id         VARCHAR(64)   NOT NULL,
    kind              VARCHAR(12)   NOT NULL,
    reference         VARCHAR(64)   NOT NULL,
    msisdn            VARCHAR(13)   NOT NULL,
    amount            NUMERIC(19,2) NOT NULL,
    currency          CHAR(3)       NOT NULL,
    note              VARCHAR(100),
    status            VARCHAR(10)   NOT NULL,
    reason            VARCHAR(40),
    created_at        TIMESTAMPTZ   NOT NULL,
    settle_at         TIMESTAMPTZ   NOT NULL,
    settled_at        TIMESTAMPTZ,
    -- NOT_DUE until settled; DUE until the client acknowledges a callback; then DELIVERED or ABANDONED.
    callback_status   VARCHAR(10)   NOT NULL,
    callback_attempts INTEGER       NOT NULL DEFAULT 0,
    next_callback_at  TIMESTAMPTZ,
    duplicate_callback BOOLEAN      NOT NULL DEFAULT FALSE,
    callbacks_sent    INTEGER       NOT NULL DEFAULT 0,
    CONSTRAINT momo_transaction_reference_uk UNIQUE (client_id, kind, reference),
    CONSTRAINT momo_transaction_kind_ck      CHECK (kind IN ('COLLECTION', 'DISBURSEMENT')),
    CONSTRAINT momo_transaction_status_ck    CHECK (status IN ('PENDING', 'SUCCESSFUL', 'FAILED')),
    CONSTRAINT momo_transaction_amount_ck    CHECK (amount > 0),
    CONSTRAINT momo_transaction_currency_ck  CHECK (currency = 'GHS'),
    CONSTRAINT momo_transaction_reason_ck    CHECK ((status = 'FAILED') = (reason IS NOT NULL)),
    CONSTRAINT momo_transaction_callback_ck  CHECK (callback_status IN ('NOT_DUE', 'DUE', 'DELIVERED', 'ABANDONED'))
);

-- The two jobs' queues.
CREATE INDEX momo_transaction_to_settle_ix ON momo_transaction (settle_at) WHERE status = 'PENDING';
CREATE INDEX momo_transaction_callbacks_ix ON momo_transaction (next_callback_at) WHERE callback_status = 'DUE';
