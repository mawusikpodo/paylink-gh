package gh.paylink.transfer.rail;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.core.exception.AcquirePermissionCancelledException;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.timelimiter.TimeLimiter;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import org.slf4j.MDC;

/**
 * One rail's protections, applied to every call to it: retry (outermost, so each attempt counts in
 * the breaker), circuit breaker, bulkhead, then the time limit. A retried call is the same request
 * with the same reference, which the rail acts on once.
 */
public class RailGuard {

    private final String name;
    private final Retry retry;
    private final CircuitBreaker breaker;
    private final Bulkhead bulkhead;
    private final TimeLimiter timeLimiter;
    private final ExecutorService executor;

    public RailGuard(String name, Retry retry, CircuitBreaker breaker, Bulkhead bulkhead, TimeLimiter timeLimiter,
                     ExecutorService executor) {
        this.name = name;
        this.retry = retry;
        this.breaker = breaker;
        this.bulkhead = bulkhead;
        this.timeLimiter = timeLimiter;
        this.executor = executor;
    }

    /**
     * Runs {@code call}, which must report a rail problem as {@link RailUnavailableException} and a
     * refusal as {@link RailRejectedException}.
     *
     * @throws RailUnavailableException not retryable when the breaker is open or the bulkhead full
     */
    public <T> T call(Supplier<T> call) {
        Supplier<T> guarded = Bulkhead.decorateSupplier(bulkhead, () -> timeLimited(call));
        guarded = CircuitBreaker.decorateSupplier(breaker, guarded);
        guarded = Retry.decorateSupplier(retry, guarded);
        try {
            return guarded.get();
        } catch (CallNotPermittedException e) {
            throw new RailUnavailableException(name + ": circuit breaker is open", e, false);
        } catch (BulkheadFullException e) {
            throw new RailUnavailableException(name + ": too many calls at once", e, false);
        } catch (AcquirePermissionCancelledException e) {
            // Interrupted while waiting for the bulkhead (shutdown): not a rail answer, and not worth a retry.
            Thread.currentThread().interrupt();
            throw new RailUnavailableException(name + ": interrupted", e, false);
        }
    }

    /** Whether the breaker lets calls through now (closed or half-open). */
    public boolean permitsCalls() {
        return breaker.getState() != CircuitBreaker.State.OPEN && breaker.getState() != CircuitBreaker.State.FORCED_OPEN;
    }

    /** Tries per call, the first included: 1 with protections off. */
    public int maxAttempts() {
        return retry.getRetryConfig().getMaxAttempts();
    }

    public CircuitBreaker breaker() {
        return breaker;
    }

    private <T> T timeLimited(Supplier<T> call) {
        // The call runs on another thread: it takes the correlation ID with it.
        Map<String, String> mdc = MDC.getCopyOfContextMap();
        try {
            return timeLimiter.executeFutureSupplier(() -> executor.submit(() -> {
                if (mdc != null) {
                    MDC.setContextMap(mdc);
                }
                try {
                    return call.get();
                } finally {
                    MDC.clear();
                }
            }));
        } catch (TimeoutException e) {
            throw new RailUnavailableException(name + ": no answer within " + timeLimiter.getTimeLimiterConfig()
                    .getTimeoutDuration().toMillis() + " ms", e, true);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new RailUnavailableException(name + ": " + e.getCause(), e.getCause(), true);
        } catch (RuntimeException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RailUnavailableException(name + ": interrupted", e, false);
        } catch (Exception e) {
            throw new RailUnavailableException(name + ": " + e.getMessage(), e, true);
        }
    }
}
