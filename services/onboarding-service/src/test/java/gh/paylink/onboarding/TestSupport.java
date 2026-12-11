package gh.paylink.onboarding;

import gh.paylink.onboarding.otp.OtpSender;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** A clock tests can move on, and a sender that keeps the codes so tests can enter them. */
@TestConfiguration(proxyBeanMethods = false)
public class TestSupport {

    @Bean
    @Primary
    MovableClock movableClock() {
        return new MovableClock();
    }

    @Bean
    @Primary
    SentCodes sentCodes() {
        return new SentCodes();
    }

    public static final class MovableClock extends Clock {

        /** Whole milliseconds: Postgres keeps microseconds and rounds, which would blur exact expiry checks. */
        private volatile Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);

        public void advance(Duration by) {
            now = now.plus(by);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    public static final class SentCodes implements OtpSender {

        private final Map<UUID, String> codes = new ConcurrentHashMap<>();

        @Override
        public void send(UUID signupId, String phoneNumber, String code) {
            codes.put(signupId, code);
        }

        public String codeFor(UUID signupId) {
            return codes.get(signupId);
        }

        /** A 6-digit code that is not the one sent. */
        public String wrongCodeFor(UUID signupId) {
            return String.format("%06d", (Integer.parseInt(codes.get(signupId)) + 1) % 1_000_000);
        }
    }
}
