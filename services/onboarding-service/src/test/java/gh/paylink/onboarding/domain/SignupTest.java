package gh.paylink.onboarding.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SignupTest {

    private static final String CODE_HASH = "a".repeat(64);

    private final Instant now = Instant.parse("2026-12-11T10:00:00Z");

    private Signup signup() {
        return new Signup(UUID.randomUUID(), "Ama Mensah", "+233241234567", CODE_HASH, now,
                now.plus(Duration.ofMinutes(5)));
    }

    @Test
    void aCodeExpiresExactlyAtItsExpiryTime() {
        Signup signup = signup();
        assertThat(signup.codeExpired(now.plus(Duration.ofMinutes(5)).minusMillis(1))).isFalse();
        assertThat(signup.codeExpired(now.plus(Duration.ofMinutes(5)))).isTrue();
    }

    @Test
    void theFifthWrongCodeLocksTheSignup() {
        Signup signup = signup();
        for (int left = 4; left >= 1; left--) {
            assertThat(signup.recordWrongCode(5, now)).isEqualTo(left);
            assertThat(signup.getStatus()).isEqualTo(SignupStatus.PENDING_OTP);
        }
        assertThat(signup.recordWrongCode(5, now)).isZero();
        assertThat(signup.getStatus()).isEqualTo(SignupStatus.LOCKED);
        assertThat(signup.getOtpAttempts()).isEqualTo(5);
    }

    @Test
    void aLockedSignupCannotBeVerifiedOrCountedAgain() {
        Signup signup = signup();
        for (int i = 0; i < 5; i++) {
            signup.recordWrongCode(5, now);
        }
        assertThatThrownBy(() -> signup.phoneVerified(UUID.randomUUID(), now)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> signup.recordWrongCode(5, now)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void verifyingRecordsTheLogin() {
        Signup signup = signup();
        UUID login = UUID.randomUUID();
        signup.phoneVerified(login, now);
        assertThat(signup.getStatus()).isEqualTo(SignupStatus.PHONE_VERIFIED);
        assertThat(signup.getAuthUserId()).isEqualTo(login);
    }

    @Test
    void kycThenApprovalRecordsTheWalletAndTheAdmin() {
        Signup signup = verified();
        signup.submitKyc("GHA-123456789-0", LocalDate.of(1994, 3, 21), "s/selfie.jpg", now);
        assertThat(signup.getStatus()).isEqualTo(SignupStatus.KYC_SUBMITTED);

        UUID wallet = UUID.randomUUID();
        signup.approve(wallet, "admin-1", now);
        assertThat(signup.getStatus()).isEqualTo(SignupStatus.APPROVED);
        assertThat(signup.getWalletId()).isEqualTo(wallet);
        assertThat(signup.getReviewedBy()).isEqualTo("admin-1");
        assertThatThrownBy(() -> signup.reject("late", "admin-2", now)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aRejectedSignupCanSubmitAgainAndTheReasonClears() {
        Signup signup = verified();
        signup.submitKyc("GHA-123456789-0", LocalDate.of(1994, 3, 21), "s/1.jpg", now);
        signup.reject("Blurred selfie", "admin-1", now);
        assertThat(signup.getRejectionReason()).isEqualTo("Blurred selfie");

        signup.submitKyc("GHA-123456789-0", LocalDate.of(1994, 3, 21), "s/2.jpg", now);
        assertThat(signup.getStatus()).isEqualTo(SignupStatus.KYC_SUBMITTED);
        assertThat(signup.getRejectionReason()).isNull();
        assertThat(signup.getReviewedBy()).isNull();
    }

    @Test
    void kycNeedsAVerifiedPhoneAndCannotBeSubmittedTwice() {
        assertThatThrownBy(() -> signup().submitKyc("GHA-123456789-0", LocalDate.of(1994, 3, 21), "k", now))
                .isInstanceOf(IllegalStateException.class);
        Signup signup = verified();
        signup.submitKyc("GHA-123456789-0", LocalDate.of(1994, 3, 21), "k", now);
        assertThatThrownBy(() -> signup.submitKyc("GHA-123456789-0", LocalDate.of(1994, 3, 21), "k", now))
                .isInstanceOf(IllegalStateException.class);
    }

    private Signup verified() {
        Signup signup = signup();
        signup.phoneVerified(UUID.randomUUID(), now);
        return signup;
    }

    @Test
    void toStringNamesNoPersonalData() {
        // The whole hash, not a piece of it: a random UUID can contain "aaaa" (#90).
        assertThat(signup().toString()).doesNotContain("Ama", "Mensah", "+233", CODE_HASH);
    }
}
