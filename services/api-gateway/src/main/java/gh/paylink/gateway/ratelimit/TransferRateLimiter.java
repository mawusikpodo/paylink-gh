package gh.paylink.gateway.ratelimit;

import io.github.bucket4j.BucketConfiguration;
import java.time.Duration;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * One token bucket per customer in Redis, shared by every gateway instance. When Redis cannot be
 * reached the request is let through (fail open): the limit protects the rails from floods, and the
 * services still check every request, so a Redis outage should not stop all transfers.
 */
@Component
public class TransferRateLimiter {

    static final String KEY_PREFIX = "paylink:rate:transfers:";

    /** Allowed or refused, with what the client should be told. */
    public record Decision(boolean allowed, long remaining, Duration retryAfter) {
    }

    private final RedisBuckets buckets;
    private final BucketConfiguration bucket;

    public TransferRateLimiter(RedisBuckets buckets, RateLimitProperties properties) {
        this.buckets = buckets;
        this.bucket = BucketConfiguration.builder()
                .addLimit(limit -> limit.capacity(properties.transfersPerPeriod())
                        .refillGreedy(properties.transfersPerPeriod(), properties.period()))
                .build();
    }

    /** Takes one transfer from the customer's bucket; empty when Redis could not be asked. */
    public Optional<Decision> tryTransfer(String subject) {
        return buckets.tryConsume(KEY_PREFIX + subject, bucket)
                .map(d -> new Decision(d.allowed(), d.remaining(), d.retryAfter()));
    }
}
