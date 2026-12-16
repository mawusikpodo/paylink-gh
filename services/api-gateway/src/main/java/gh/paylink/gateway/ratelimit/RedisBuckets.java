package gh.paylink.gateway.ratelimit;

import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.distributed.ExpirationAfterWriteStrategy;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import io.github.bucket4j.redis.lettuce.Bucket4jLettuce;
import io.lettuce.core.ClientOptions;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.SocketOptions;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.codec.ByteArrayCodec;
import io.lettuce.core.codec.RedisCodec;
import io.lettuce.core.codec.StringCodec;
import java.time.Duration;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Token buckets in Redis (Bucket4j), shared by the gateway's limits: transfers per customer (#26)
 * and quotas per partner (#31). Connects lazily and fails open: if Redis cannot be asked within
 * {@code redis-timeout}, the caller gets no decision and lets the request through.
 */
@Component
public class RedisBuckets implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(RedisBuckets.class);

    /** Allowed or refused, with what the client should be told. */
    public record Decision(boolean allowed, long remaining, Duration retryAfter) {
    }

    private final RedisClient client;
    private final Duration timeout;
    private volatile ProxyManager<String> buckets;
    private StatefulRedisConnection<String, byte[]> connection;

    public RedisBuckets(RateLimitProperties properties) {
        RedisURI uri = RedisURI.create(properties.redisUrl());
        uri.setTimeout(properties.redisTimeout());
        if (StringUtils.hasText(properties.redisUsername())) {
            uri.setAuthentication(properties.redisUsername(), properties.redisPassword());
        }
        this.client = RedisClient.create(uri);
        // Never make a transfer wait long on Redis: connects time out as fast as commands, and while
        // disconnected commands fail at once instead of queueing until Lettuce reconnects.
        this.client.setOptions(ClientOptions.builder()
                .socketOptions(SocketOptions.builder().connectTimeout(properties.redisTimeout()).build())
                .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
                .build());
        this.timeout = properties.redisTimeout();
    }

    /**
     * Takes one token from the bucket at {@code key}, created with {@code bucket} on first use; empty
     * when Redis could not be asked, so callers fail open.
     */
    public Optional<Decision> tryConsume(String key, BucketConfiguration bucket) {
        try {
            ConsumptionProbe probe = buckets().builder()
                    .build(key, () -> bucket)
                    .tryConsumeAndReturnRemaining(1);
            return Optional.of(new Decision(probe.isConsumed(), probe.getRemainingTokens(),
                    Duration.ofNanos(probe.getNanosToWaitForRefill())));
        } catch (RuntimeException e) {
            log.warn("Limit not applied to {}, Redis unavailable: {}", key.substring(0, key.lastIndexOf(':') + 1), e.toString());
            return Optional.empty();
        }
    }

    /** Connects on first use, and again after a failed first connection, so the gateway starts without Redis. */
    private ProxyManager<String> buckets() {
        ProxyManager<String> current = buckets;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            if (buckets == null) {
                connection = client.connect(RedisCodec.of(StringCodec.UTF8, ByteArrayCodec.INSTANCE));
                buckets = Bucket4jLettuce.casBasedBuilder(connection)
                        .requestTimeout(timeout)
                        // Keys vanish once a bucket would be full again: no state kept for idle callers.
                        .expirationAfterWrite(ExpirationAfterWriteStrategy.basedOnTimeForRefillingBucketUpToMax(
                                Duration.ofSeconds(10)))
                        .build();
            }
            return buckets;
        }
    }

    @Override
    public void destroy() {
        if (connection != null) {
            connection.close();
        }
        client.shutdown();
    }
}
