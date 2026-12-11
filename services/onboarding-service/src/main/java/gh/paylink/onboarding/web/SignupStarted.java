package gh.paylink.onboarding.web;

import gh.paylink.onboarding.domain.Signup;
import java.time.Instant;
import java.util.UUID;

/** Where to send the code, and until when it is valid. */
public record SignupStarted(UUID signupId, Instant codeExpiresAt) {

    static SignupStarted from(Signup signup) {
        return new SignupStarted(signup.getId(), signup.getOtpExpiresAt());
    }
}
