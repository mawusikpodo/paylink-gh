package gh.paylink.transfer.rail;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * How each rail client is protected (#55), and how parked transfers are sent again.
 *
 * @param dispatchInterval how often DEBITED rail transfers are sent again
 * @param dispatchAfter    how long a transfer stays DEBITED before the job takes it (its own request
 *                         is still sending it before that)
 * @param dispatchBatchSize   DEBITED transfers read per page (#73)
 * @param dispatchMaxPerRound the most transfers one round sends per rail; the rest wait for the next round
 * @param rails            settings per rail name ({@code momo}, {@code ghipss})
 */
@Validated
@ConfigurationProperties("paylink.resilience")
public record ResilienceProperties(@NotNull Duration dispatchInterval, @NotNull Duration dispatchAfter,
                                   @Min(1) int dispatchBatchSize, @Min(1) int dispatchMaxPerRound,
                                   @NotNull Map<String, @Valid Rail> rails) {

    /**
     * @param timeLimit            a call taking longer is abandoned and counts as a failure
     * @param maxAttempts          tries per call, the first included (timeouts and 5xx only)
     * @param initialBackoff       the wait before the second try; doubled each time, ±50% jitter
     * @param failureRateThreshold the breaker opens at this failure percentage...
     * @param slidingWindow        ...over this many recent calls
     * @param openDuration         how long it stays open before trial calls
     * @param halfOpenCalls        trial calls that decide whether it closes again
     * @param maxConcurrentCalls   the bulkhead: calls at once to this rail
     * @param bulkheadWait         how long a call waits for a free slot before it is refused
     */
    public record Rail(@NotNull Duration timeLimit, @Min(1) int maxAttempts, @NotNull Duration initialBackoff,
                       @Min(1) @Max(100) int failureRateThreshold, @Min(1) int slidingWindow,
                       @NotNull Duration openDuration, @Min(1) int halfOpenCalls, @Min(1) int maxConcurrentCalls,
                       @NotNull Duration bulkheadWait) {
    }
}
