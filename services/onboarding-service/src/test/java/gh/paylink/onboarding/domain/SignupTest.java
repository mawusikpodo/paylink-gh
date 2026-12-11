package gh.paylink.onboarding.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SignupTest {

    private final Instant now = Instant.parse("2026-12-11T10:00:00Z");

    private Signup signup() {
        return new Signup(UUID.randomUUID(), "Ama Mensah", "+233241234567", "a".repeat(64), now,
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
    void toStringNamesNoPersonalData() {
        assertThat(signup().toString()).doesNotContain("Ama", "Mensah", "+233", "aaaa");
    }
}
