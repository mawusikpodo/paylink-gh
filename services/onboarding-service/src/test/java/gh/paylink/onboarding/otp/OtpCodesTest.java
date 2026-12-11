package gh.paylink.onboarding.otp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gh.paylink.onboarding.config.OnboardingProperties;
import java.net.URI;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class OtpCodesTest {

    private static final String KEY = "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff";

    private final OtpCodes codes = codesWithKey(KEY);

    @Test
    void codesAreSixDigitsWithLeadingZerosKept() {
        Set<String> seen = new HashSet<>();
        IntStream.range(0, 2_000).forEach(i -> seen.add(codes.generate()));
        assertThat(seen).allSatisfy(code -> assertThat(code).matches("[0-9]{6}"));
        assertThat(seen).as("2,000 draws from a million should rarely repeat").hasSizeGreaterThan(1_990);
    }

    @Test
    void theStoredValueIsAKeyedHashNotTheCode() {
        UUID signup = UUID.randomUUID();
        String hash = codes.hash(signup, "042917");

        assertThat(hash).hasSize(64).matches("[0-9a-f]{64}").doesNotContain("042917");
        assertThat(codes.matches(signup, "042917", hash)).isTrue();
        assertThat(codes.matches(signup, "042918", hash)).isFalse();
    }

    @Test
    void theHashDependsOnTheKeyAndTheSignup() {
        UUID signup = UUID.randomUUID();
        String hash = codes.hash(signup, "042917");

        assertThat(codesWithKey("ff".repeat(32)).matches(signup, "042917", hash)).isFalse();
        assertThat(codes.matches(UUID.randomUUID(), "042917", hash)).isFalse();
    }

    @Test
    void aMalformedKeyIsRefused() {
        assertThatThrownBy(() -> codesWithKey("not-hex")).isInstanceOf(IllegalArgumentException.class);
    }

    private static OtpCodes codesWithKey(String key) {
        return new OtpCodes(new OnboardingProperties(
                new OnboardingProperties.Otp(key, Duration.ofMinutes(5), 5, Duration.ofMinutes(1), 5),
                new OnboardingProperties.AuthService(URI.create("http://localhost:9000")),
                new OnboardingProperties.AccountService(URI.create("http://localhost:8081")),
                new OnboardingProperties.Documents(java.nio.file.Path.of("unused"))));
    }
}
