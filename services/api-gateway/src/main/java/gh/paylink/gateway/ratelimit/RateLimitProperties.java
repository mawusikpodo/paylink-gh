package gh.paylink.gateway.ratelimit;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Transfer requests per customer ({@code sub}): {@code capacity} per {@code period}, refilled
 * steadily (one every period / capacity), in Redis at {@code redisUrl}. Redis gets at most
 * {@code redisTimeout} to answer before the request goes through unlimited.
 */
@Validated
@ConfigurationProperties("paylink.gateway.rate-limit")
public record RateLimitProperties(
        @NotNull URI redisUrl,
        @NotNull Duration redisTimeout,
        @Min(1) long transfersPerPeriod,
        @NotNull Duration period) {
}
