package gh.paylink.onboarding.domain;

/** Where a sign-up is; see the state diagram in docs/design/onboarding.md. */
public enum SignupStatus {
    PENDING_OTP, LOCKED, PHONE_VERIFIED, KYC_SUBMITTED, APPROVED, REJECTED
}
