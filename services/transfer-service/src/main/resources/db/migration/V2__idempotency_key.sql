-- #52: Idempotency-Key on POST /transfers. See docs/design/phase3-rails.md and ADR 004.
-- A key belongs to one caller, names one request (by hash) and the transfer it created.
CREATE TABLE idempotency_key (
    caller       VARCHAR(64) NOT NULL,   -- the token's sub
    key          UUID        NOT NULL,
    request_hash CHAR(64)    NOT NULL,   -- SHA-256 of the validated request as canonical JSON
    transfer_id  UUID        NOT NULL REFERENCES transfer (id),
    created_at   TIMESTAMPTZ NOT NULL,
    expires_at   TIMESTAMPTZ NOT NULL,   -- created_at + 24 h; IdempotencyKeyCleanup deletes it after
    PRIMARY KEY (caller, key)
);

CREATE INDEX idempotency_key_expires_ix ON idempotency_key (expires_at);
