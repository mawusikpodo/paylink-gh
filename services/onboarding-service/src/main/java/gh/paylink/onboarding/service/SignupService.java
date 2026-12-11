package gh.paylink.onboarding.service;

import gh.paylink.common.ErrorCode;
import gh.paylink.common.PayLinkException;
import gh.paylink.onboarding.client.AuthClient;
import gh.paylink.onboarding.config.OnboardingProperties;
import gh.paylink.onboarding.domain.Signup;
import gh.paylink.onboarding.domain.SignupRepository;
import gh.paylink.onboarding.otp.OtpCodes;
import gh.paylink.onboarding.otp.OtpSender;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** #27: sign up with a phone number, prove it with a one-time code, get a login. */
@Service
public class SignupService {

    private static final Logger log = LoggerFactory.getLogger(SignupService.class);

    private final SignupRepository signups;
    private final OtpCodes codes;
    private final OtpSender sender;
    private final AuthClient auth;
    private final OnboardingProperties.Otp rules;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final JdbcClient jdbc;

    public SignupService(SignupRepository signups, OtpCodes codes, OtpSender sender, AuthClient auth,
                         OnboardingProperties properties, Clock clock, TransactionTemplate tx, JdbcClient jdbc) {
        this.signups = signups;
        this.codes = codes;
        this.sender = sender;
        this.auth = auth;
        this.rules = properties.otp();
        this.clock = clock;
        this.tx = tx;
        this.jdbc = jdbc;
    }

    /**
     * Starts a sign-up and sends its code. A number gets at most one code per resend interval and
     * {@code maxPerDay} a day; beyond that, 429 with {@code Retry-After}. The answer is the same
     * whether or not the number already has a login.
     */
    public Signup start(String fullName, String phoneNumber) {
        return tx.execute(status -> {
            // One sign-up per number at a time, so two parallel requests cannot both pass the limits.
            jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:phone, 0))").param("phone", phoneNumber)
                    .query().listOfRows();
            Instant now = clock.instant();
            enforceSendLimits(phoneNumber, now);
            UUID id = UUID.randomUUID();
            String code = codes.generate();
            Signup saved = signups.save(new Signup(id, fullName.strip(), phoneNumber, codes.hash(id, code),
                    now, now.plus(rules.ttl())));
            // Inside the transaction: if the code cannot be sent, no sign-up is left waiting for it.
            sender.send(id, phoneNumber, code);
            log.info("Sign-up {} started; code valid until {}", saved.getId(), saved.getOtpExpiresAt());
            return saved;
        });
    }

    private void enforceSendLimits(String phoneNumber, Instant now) {
        List<Instant> sentToday = signups.codesSentSince(phoneNumber, now.minus(Duration.ofDays(1)));
        if (sentToday.size() >= rules.maxPerDay()) {
            throw new PayLinkException(ErrorCode.RATE_LIMITED, "Too many codes for this number today.")
                    .retryAfter(Duration.between(now, sentToday.getFirst().plus(Duration.ofDays(1))));
        }
        if (!sentToday.isEmpty()) {
            Instant nextAllowed = sentToday.getLast().plus(rules.resendInterval());
            if (now.isBefore(nextAllowed)) {
                throw new PayLinkException(ErrorCode.RATE_LIMITED, "A code was just sent. Wait before asking again.")
                        .retryAfter(Duration.between(now, nextAllowed));
            }
        }
    }

    /**
     * Checks the code and, if right, creates the login in auth-service. A wrong code is counted and
     * committed before the error goes back; the {@code maxAttempts}th locks the sign-up. If auth-service
     * fails, nothing changes here, so the same code can be tried again.
     *
     * @return the verified sign-up, with the login's id
     */
    public Signup verify(UUID signupId, String code, String password) {
        Outcome outcome = tx.execute(status -> {
            Signup signup = signups.findByIdForUpdate(signupId)
                    .orElseThrow(() -> new PayLinkException(ErrorCode.SIGNUP_NOT_FOUND));
            Instant now = clock.instant();
            switch (signup.getStatus()) {
                case PENDING_OTP -> { }
                case LOCKED -> throw new PayLinkException(ErrorCode.OTP_LOCKED);
                default -> throw new PayLinkException(ErrorCode.SIGNUP_ALREADY_COMPLETED);
            }
            if (signup.codeExpired(now)) {
                throw new PayLinkException(ErrorCode.OTP_EXPIRED);
            }
            if (!codes.matches(signup.getId(), code, signup.getOtpHash())) {
                int left = signup.recordWrongCode(rules.maxAttempts(), now);
                log.info("Wrong code for sign-up {}; {} attempts left", signup.getId(), left);
                return new Outcome(null, left);
            }
            // Held under the row lock: one login per sign-up even if the right code arrives twice at once.
            UUID login = auth.createCustomer(signup.getPhoneNumber(), password);
            signup.phoneVerified(login, now);
            log.info("Sign-up {} verified; login {} created", signup.getId(), login);
            return new Outcome(signup, 0);
        });
        if (outcome.verified() != null) {
            return outcome.verified();
        }
        if (outcome.attemptsLeft() == 0) {
            throw new PayLinkException(ErrorCode.OTP_LOCKED);
        }
        throw new PayLinkException(ErrorCode.OTP_INVALID,
                "The code is not correct. " + outcome.attemptsLeft() + " attempts left.")
                .withProperty("attemptsLeft", outcome.attemptsLeft());
    }

    private record Outcome(Signup verified, int attemptsLeft) {
    }
}
