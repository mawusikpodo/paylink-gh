package gh.paylink.onboarding.web;

import gh.paylink.onboarding.domain.Signup;
import gh.paylink.onboarding.domain.SignupStatus;
import java.time.Instant;
import java.util.UUID;

/** Where the customer's onboarding is. {@code walletId} is set once an ADMIN approves. */
public record MyOnboarding(UUID signupId, SignupStatus status, Instant kycSubmittedAt, String rejectionReason,
                           UUID walletId) {

    static MyOnboarding from(Signup signup) {
        return new MyOnboarding(signup.getId(), signup.getStatus(), signup.getKycSubmittedAt(),
                signup.getRejectionReason(), signup.getWalletId());
    }
}
