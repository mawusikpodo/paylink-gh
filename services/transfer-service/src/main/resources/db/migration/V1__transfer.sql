-- Transfers and their status. See docs/design/phase1-ledger-and-transfers.md.
CREATE TABLE transfer (
    id                UUID          PRIMARY KEY,
    source_account_id UUID          NOT NULL,
    -- A wallet account id now; a bank account or MoMo number from Phase 3.
    destination       VARCHAR(64)   NOT NULL,
    type              VARCHAR(10)   NOT NULL,
    amount            NUMERIC(19,2) NOT NULL,
    currency          CHAR(3)       NOT NULL DEFAULT 'GHS',
    status            VARCHAR(10)   NOT NULL,
    failure_reason    VARCHAR(40),
    narration         VARCHAR(100),
    version           BIGINT        NOT NULL DEFAULT 0,
    created_at        TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT transfer_type_ck     CHECK (type IN ('WALLET', 'BANK', 'MOMO')),
    CONSTRAINT transfer_status_ck   CHECK (status IN ('PENDING', 'DEBITED', 'SENT', 'COMPLETED', 'FAILED', 'REVERSED')),
    CONSTRAINT transfer_amount_ck   CHECK (amount > 0),
    CONSTRAINT transfer_currency_ck CHECK (currency = 'GHS'),
    CONSTRAINT transfer_failure_ck  CHECK ((status = 'FAILED') = (failure_reason IS NOT NULL))
);

-- No indexes beyond the primary key yet: Phase 7 measures the history and reconciliation
-- queries first, then adds them.
