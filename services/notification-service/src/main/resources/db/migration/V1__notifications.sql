-- #57: one row per transfer event that sent something. Its id is the key that makes a repeated event send nothing.
CREATE TABLE processed_event (
    event_id     UUID        PRIMARY KEY,
    transfer_id  UUID        NOT NULL,
    processed_at TIMESTAMPTZ NOT NULL
);

-- The messages sent, written in the same transaction as processed_event. The number is masked: enough to
-- answer "did you text me?", not a second copy of the customer's phone number.
CREATE TABLE sms_message (
    id           BIGINT       GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_id     UUID         NOT NULL REFERENCES processed_event (event_id),
    transfer_id  UUID         NOT NULL,
    kind         VARCHAR(10)  NOT NULL CHECK (kind IN ('SENT', 'RECEIVED', 'RETURNED')),
    account_id   UUID         NOT NULL,
    masked_phone VARCHAR(20)  NOT NULL,
    text         VARCHAR(160) NOT NULL,
    sent_at      TIMESTAMPTZ  NOT NULL,
    CONSTRAINT sms_message_event_kind_uk UNIQUE (event_id, kind)
);

CREATE INDEX sms_message_transfer_ix ON sms_message (transfer_id);
CREATE INDEX sms_message_account_ix ON sms_message (account_id, sent_at);
