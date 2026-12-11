package gh.paylink.onboarding.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("paylink.onboarding")
public record OnboardingProperties(@Valid @NotNull Otp otp, @Valid @NotNull AuthService authService,
                                   @Valid @NotNull AccountService accountService, @Valid @NotNull Documents documents) {

    /**
     * @param key            HMAC key for stored codes: at least 32 bytes, as hex. From the environment only.
     * @param ttl            how long a code is valid
     * @param maxAttempts    wrong codes before the sign-up locks
     * @param resendInterval at most one code per number in this time
     * @param maxPerDay      at most this many codes per number in 24 hours
     */
    public record Otp(
            @NotNull @Pattern(regexp = "([0-9a-fA-F]{2}){32,}", message = "must be at least 32 bytes as hex") String key,
            @NotNull Duration ttl,
            @Min(1) @Max(5) int maxAttempts,
            @NotNull Duration resendInterval,
            @Min(1) int maxPerDay) {

        @Override
        public String toString() {
            return "Otp[key=***, ttl=" + ttl + ", maxAttempts=" + maxAttempts + "]";
        }
    }

    public record AuthService(@NotNull URI url) {
    }

    public record AccountService(@NotNull URI url) {
    }

    /** @param dir where {@code LocalDocumentStore} keeps KYC files (selfies) */
    public record Documents(@NotNull Path dir) {
    }
}
