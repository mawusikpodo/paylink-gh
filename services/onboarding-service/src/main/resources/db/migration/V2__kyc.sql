-- #28: KYC details, the admin's review and the wallet opened on approval (docs/design/onboarding.md).
ALTER TABLE signup
    ADD COLUMN ghana_card_number varchar(15) CHECK (ghana_card_number ~ '^GHA-[0-9]{9}-[0-9]$'),
    ADD COLUMN date_of_birth     date,
    -- Where the selfie is in the document store; never the image itself.
    ADD COLUMN selfie_key        varchar(200),
    ADD COLUMN kyc_submitted_at  timestamptz,
    -- The ADMIN who approved or rejected (the sub of their token).
    ADD COLUMN reviewed_by       varchar(100),
    ADD COLUMN reviewed_at       timestamptz,
    ADD COLUMN rejection_reason  varchar(500),
    ADD COLUMN wallet_id         uuid UNIQUE,
    ADD CHECK (status NOT IN ('KYC_SUBMITTED', 'APPROVED', 'REJECTED')
        OR (ghana_card_number IS NOT NULL AND date_of_birth IS NOT NULL AND selfie_key IS NOT NULL
            AND kyc_submitted_at IS NOT NULL)),
    ADD CHECK ((status = 'APPROVED') = (wallet_id IS NOT NULL)),
    ADD CHECK ((status = 'REJECTED') = (rejection_reason IS NOT NULL));

-- One Ghana Card, one customer: among sign-ups waiting for review or approved.
CREATE UNIQUE INDEX ux_signup_active_card ON signup (ghana_card_number)
    WHERE status IN ('KYC_SUBMITTED', 'APPROVED');

-- The admin review queue.
CREATE INDEX ix_signup_status_submitted ON signup (status, kyc_submitted_at);
