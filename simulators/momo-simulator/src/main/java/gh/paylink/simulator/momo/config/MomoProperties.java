package gh.paylink.simulator.momo.config;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * @param callbackUrl         where each settled result is sent
 * @param webhookSecret       HMAC key for the callback signature; at least 32 characters
 * @param settlementDelay     how long a request stays PENDING
 * @param pollInterval        how often the settlement and callback jobs run
 * @param callbackMaxAttempts callbacks given up after this many failed tries
 * @param callbackRetryDelay  the first wait after a failed callback; it doubles each time
 * @param timeoutDelay        how long the timeout fault holds a response
 */
@Validated
@ConfigurationProperties("paylink.momo")
public record MomoProperties(
        @NotNull URI callbackUrl,
        @NotNull @Size(min = 32, message = "must be at least 32 characters") String webhookSecret,
        @NotNull Duration settlementDelay,
        @NotNull Duration pollInterval,
        @Min(1) int callbackMaxAttempts,
        @NotNull Duration callbackRetryDelay,
        @NotNull Duration timeoutDelay) {
}
