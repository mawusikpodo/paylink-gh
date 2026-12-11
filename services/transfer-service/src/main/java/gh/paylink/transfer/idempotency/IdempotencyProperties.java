package gh.paylink.transfer.idempotency;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * @param ttl             how long a key is kept and honoured
 * @param lockTimeout     how long a request waits for another one holding the same key, before 409
 * @param cleanupInterval how often expired keys are deleted
 */
@Validated
@ConfigurationProperties("paylink.idempotency")
public record IdempotencyProperties(@NotNull Duration ttl, @NotNull Duration lockTimeout,
                                    @NotNull Duration cleanupInterval) {
}
