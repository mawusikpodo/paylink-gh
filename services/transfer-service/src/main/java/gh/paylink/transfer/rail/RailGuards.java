package gh.paylink.transfer.rail;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.micrometer.tagged.TaggedBulkheadMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedRetryMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedTimeLimiterMetrics;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import io.github.resilience4j.timelimiter.TimeLimiterConfig;
import io.github.resilience4j.timelimiter.TimeLimiterRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

/**
 * A {@link RailGuard} per rail, built from {@link ResilienceProperties}. Breaker state, calls,
 * retries, bulkhead and time-limiter outcomes are Micrometer metrics tagged with the rail's name
 * ({@code resilience4j.circuitbreaker.state}, {@code resilience4j.retry.calls}, ...).
 */
@Component
public class RailGuards implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(RailGuards.class);

    private final Map<String, RailGuard> guards = new HashMap<>();
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public RailGuards(ResilienceProperties properties, ProtectionsProperties protections, MeterRegistry meters) {
        CircuitBreakerRegistry breakers = CircuitBreakerRegistry.ofDefaults();
        RetryRegistry retries = RetryRegistry.ofDefaults();
        BulkheadRegistry bulkheads = BulkheadRegistry.ofDefaults();
        TimeLimiterRegistry timeLimiters = TimeLimiterRegistry.ofDefaults();
        properties.rails().forEach((name, rail) -> {
            var breaker = breakers.circuitBreaker(name, CircuitBreakerConfig.custom()
                    .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                    .slidingWindowSize(rail.slidingWindow())
                    .minimumNumberOfCalls(rail.slidingWindow())
                    .failureRateThreshold(rail.failureRateThreshold())
                    .waitDurationInOpenState(rail.openDuration())
                    .automaticTransitionFromOpenToHalfOpenEnabled(true)
                    .permittedNumberOfCallsInHalfOpenState(rail.halfOpenCalls())
                    // A refusal is the rail working; only no answer counts against it.
                    .recordException(e -> e instanceof RailUnavailableException)
                    .ignoreExceptions(RailRejectedException.class)
                    .build());
            breaker.getEventPublisher().onStateTransition(event ->
                    log.warn("Circuit breaker {}: {}", name, event.getStateTransition()));
            var retry = retries.retry(name, RetryConfig.custom()
                    .maxAttempts(protections.enabled() ? rail.maxAttempts() : 1)
                    .intervalFunction(IntervalFunction.ofExponentialRandomBackoff(rail.initialBackoff(), 2.0, 0.5))
                    .retryOnException(e -> e instanceof RailUnavailableException unavailable && unavailable.retryable())
                    .build());
            var bulkhead = bulkheads.bulkhead(name, BulkheadConfig.custom()
                    .maxConcurrentCalls(rail.maxConcurrentCalls())
                    .maxWaitDuration(rail.bulkheadWait())
                    .build());
            var timeLimiter = timeLimiters.timeLimiter(name, TimeLimiterConfig.custom()
                    .timeoutDuration(rail.timeLimit())
                    .cancelRunningFuture(true)
                    .build());
            guards.put(name, new RailGuard(name, retry, breaker, bulkhead, timeLimiter, executor));
        });
        TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(breakers).bindTo(meters);
        TaggedRetryMetrics.ofRetryRegistry(retries).bindTo(meters);
        TaggedBulkheadMetrics.ofBulkheadRegistry(bulkheads).bindTo(meters);
        TaggedTimeLimiterMetrics.ofTimeLimiterRegistry(timeLimiters).bindTo(meters);
        if (!protections.enabled()) {
            log.warn("Transfer protections are OFF: no rail retries, idempotency keys ignored. For measurement only.");
        }
    }

    public RailGuard get(String rail) {
        RailGuard guard = guards.get(rail);
        if (guard == null) {
            throw new IllegalStateException("No resilience settings for rail " + rail);
        }
        return guard;
    }

    @Override
    public void destroy() {
        executor.shutdownNow();
    }
}
