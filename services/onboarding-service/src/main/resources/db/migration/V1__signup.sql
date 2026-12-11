-- One row per sign-up attempt, from the one-time code to approval (docs/design/onboarding.md).
CREATE TABLE signup (
    id              uuid         PRIMARY KEY,
    full_name       varchar(100) NOT NULL,
    phone_number    varchar(13)  NOT NULL,
    status          varchar(20)  NOT NULL
        CHECK (status IN ('PENDING_OTP', 'LOCKED', 'PHONE_VERIFIED', 'KYC_SUBMITTED', 'APPROVED', 'REJECTED')),
    -- HMAC-SHA256 of the code with the server key, hex. Never the code itself.
    otp_hash        varchar(64)  NOT NULL CHECK (length(otp_hash) = 64),
    otp_expires_at  timestamptz  NOT NULL,
    otp_attempts    integer      NOT NULL DEFAULT 0 CHECK (otp_attempts BETWEEN 0 AND 5),
    -- The login created in auth-service once the phone is verified: the "sub" of the customer's tokens.
    auth_user_id    uuid         UNIQUE,
    created_at      timestamptz  NOT NULL,
    updated_at      timestamptz  NOT NULL,
    CHECK ((status IN ('PENDING_OTP', 'LOCKED')) = (auth_user_id IS NULL))
);

-- Resend limits look up a number's recent sign-ups.
CREATE INDEX ix_signup_phone_created ON signup (phone_number, created_at);
