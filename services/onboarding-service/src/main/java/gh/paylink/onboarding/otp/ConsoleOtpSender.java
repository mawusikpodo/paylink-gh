package gh.paylink.onboarding.otp;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Development only (#27: "logged to the console for now"): writes the code to the log under the
 * sign-up id, never with the phone number. SMS through notification-service replaces it later.
 */
@Component
public class ConsoleOtpSender implements OtpSender {

    private static final Logger log = LoggerFactory.getLogger(ConsoleOtpSender.class);

    @Override
    public void send(UUID signupId, String phoneNumber, String code) {
        log.info("One-time code for sign-up {}: {} (console delivery, development only)", signupId, code);
    }
}
