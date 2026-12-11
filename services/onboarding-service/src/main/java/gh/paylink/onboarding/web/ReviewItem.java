package gh.paylink.onboarding.web;

import gh.paylink.onboarding.domain.Signup;
import gh.paylink.onboarding.domain.SignupStatus;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/** A sign-up as an ADMIN reviews it: the KYC details included. The selfie is at {@code /onboarding/signups/{id}/selfie}. */
public record ReviewItem(UUID signupId, SignupStatus status, String fullName, String phoneNumber,
                         String ghanaCardNumber, LocalDate dateOfBirth, Instant kycSubmittedAt,
                         String reviewedBy, Instant reviewedAt, String rejectionReason, UUID walletId) {

    static ReviewItem from(Signup s) {
        return new ReviewItem(s.getId(), s.getStatus(), s.getFullName(), s.getPhoneNumber(), s.getGhanaCardNumber(),
                s.getDateOfBirth(), s.getKycSubmittedAt(), s.getReviewedBy(), s.getReviewedAt(),
                s.getRejectionReason(), s.getWalletId());
    }

    @Override
    public String toString() {
        return "ReviewItem[signupId=" + signupId + ", status=" + status + "]";
    }
}
