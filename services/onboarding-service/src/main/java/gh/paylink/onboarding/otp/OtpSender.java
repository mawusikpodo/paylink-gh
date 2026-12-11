package gh.paylink.onboarding.otp;

import java.util.UUID;

/** Delivers a one-time code to the phone that signed up. */
public interface OtpSender {

    void send(UUID signupId, String phoneNumber, String code);
}
