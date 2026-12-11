package gh.paylink.simulator.ghipss.config;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * @param settlementDelay how long a transfer stays PROCESSING
 * @param pollInterval    how often the settlement job runs
 * @param timeoutDelay    how long the timeout fault holds a response
 */
@Validated
@ConfigurationProperties("paylink.ghipss")
public record GhipssProperties(@NotNull Duration settlementDelay, @NotNull Duration pollInterval,
                               @NotNull Duration timeoutDelay) {
}
