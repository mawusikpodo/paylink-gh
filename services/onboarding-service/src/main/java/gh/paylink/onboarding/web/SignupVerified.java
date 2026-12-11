package gh.paylink.onboarding.web;

import gh.paylink.onboarding.domain.Signup;
import gh.paylink.onboarding.domain.SignupStatus;
import java.util.UUID;

/** The phone is proven and the login exists: the customer can log in with the phone number and password. */
public record SignupVerified(UUID signupId, UUID userId, SignupStatus status) {

    static SignupVerified from(Signup signup) {
        return new SignupVerified(signup.getId(), signup.getAuthUserId(), signup.getStatus());
    }
}
