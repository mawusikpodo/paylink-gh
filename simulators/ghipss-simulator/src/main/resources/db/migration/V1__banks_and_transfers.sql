-- Banks, their accounts, and the transfers sent to them. See docs/design/phase3-rails.md.
CREATE TABLE bank (
    code CHAR(6)     PRIMARY KEY,
    name VARCHAR(60) NOT NULL
);

CREATE TABLE bank_account (
    bank_code   CHAR(6)     NOT NULL REFERENCES bank (code),
    number      VARCHAR(16) NOT NULL,
    holder_name VARCHAR(100) NOT NULL,
    status      VARCHAR(10) NOT NULL,
    PRIMARY KEY (bank_code, number),
    CONSTRAINT bank_account_status_ck CHECK (status IN ('ACTIVE', 'CLOSED'))
);

CREATE TABLE bank_transfer (
    -- The rail's own id for the transfer (a GhIPSS session id).
    id             UUID          PRIMARY KEY,
    -- The client (the token's sub) and its reference: a client's reference is acted on once.
    client_id      VARCHAR(64)   NOT NULL,
    reference      VARCHAR(64)   NOT NULL,
    bank_code      CHAR(6)       NOT NULL,
    account_number VARCHAR(16)   NOT NULL,
    amount         NUMERIC(19,2) NOT NULL,
    currency       CHAR(3)       NOT NULL,
    narration      VARCHAR(100),
    status         VARCHAR(10)   NOT NULL,
    reason         VARCHAR(40),
    created_at     TIMESTAMPTZ   NOT NULL,
    settle_at      TIMESTAMPTZ   NOT NULL,
    settled_at     TIMESTAMPTZ,
    CONSTRAINT bank_transfer_reference_uk UNIQUE (client_id, reference),
    CONSTRAINT bank_transfer_account_fk   FOREIGN KEY (bank_code, account_number) REFERENCES bank_account (bank_code, number),
    CONSTRAINT bank_transfer_status_ck    CHECK (status IN ('PROCESSING', 'SETTLED', 'REJECTED')),
    CONSTRAINT bank_transfer_amount_ck    CHECK (amount > 0),
    CONSTRAINT bank_transfer_currency_ck  CHECK (currency = 'GHS'),
    CONSTRAINT bank_transfer_reason_ck    CHECK ((status = 'REJECTED') = (reason IS NOT NULL))
);

CREATE INDEX bank_transfer_to_settle_ix ON bank_transfer (settle_at) WHERE status = 'PROCESSING';
