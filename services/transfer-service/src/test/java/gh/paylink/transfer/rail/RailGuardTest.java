package gh.paylink.transfer.rail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.awaitility.Awaitility.await;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** #55: the protections around one rail, with calls that fail exactly as told. */
class RailGuardTest {

    private static final ResilienceProperties.Rail RAIL = new ResilienceProperties.Rail(
            Duration.ofMillis(200), 3, Duration.ofMillis(10), 50, 4, Duration.ofMillis(300), 1, 1, Duration.ZERO);

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final RailGuards guards = guards(true);
    private final RailGuard guard = guards.get("test");
    private final AtomicInteger attempts = new AtomicInteger();

    @AfterEach
    void close() {
        guards.destroy();
    }

    private RailGuards guards(boolean protections) {
        return new RailGuards(new ResilienceProperties(Duration.ofSeconds(5), Duration.ofSeconds(10), 100, 2000, Map.of("test", RAIL)),
                new ProtectionsProperties(protections), meters);
    }

    @Test
    void aTimeoutOr5xxIsTriedAgainUpToThreeTimes() {
        String result = guard.call(() -> {
            if (attempts.incrementAndGet() < 3) {
                throw new RailUnavailableException("503", null, true);
            }
            return "paid";
        });

        assertThat(result).isEqualTo("paid");
        assertThat(attempts).hasValue(3);
    }

    @Test
    void itGivesUpAfterThreeAttempts() {
        assertThatExceptionOfType(RailUnavailableException.class).isThrownBy(() -> guard.call(() -> {
            attempts.incrementAndGet();
            throw new RailUnavailableException("503", null, true);
        })).satisfies(e -> assertThat(e.retryable()).isTrue());

        assertThat(attempts).hasValue(3);
        assertThat(meters.get("resilience4j.retry.calls").tags("name", "test", "kind", "failed_with_retry")
                .functionCounter().count()).isEqualTo(1);
    }

    @Test
    void refusalsAndCredentialProblemsAreNotTriedAgain() {
        assertThatExceptionOfType(RailRejectedException.class).isThrownBy(() -> guard.call(() -> {
            attempts.incrementAndGet();
            throw new RailRejectedException("ACCOUNT_NOT_FOUND", null);
        }));
        assertThatExceptionOfType(RailUnavailableException.class).isThrownBy(() -> guard.call(() -> {
            attempts.incrementAndGet();
            throw new RailUnavailableException("401", null, false);
        }));

        assertThat(attempts).hasValue(2);
    }

    @Test
    void aCallerInterruptedWhileWaitingStopsAtOnceAndKeepsItsInterrupt() {
        // A shutting-down dispatch job is interrupted: it must not retry, and must still see the interrupt.
        Thread.currentThread().interrupt();
        try {
            assertThatExceptionOfType(RailUnavailableException.class).isThrownBy(() -> guard.call(() -> {
                attempts.incrementAndGet();
                sleep(Duration.ofMillis(100));
                return "paid";
            })).satisfies(e -> {
                assertThat(e.retryable()).isFalse();
                assertThat(e).hasMessageContaining("interrupted");
            });
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            assertThat(attempts.get()).isLessThanOrEqualTo(1);
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void aSlowCallIsAbandonedAtTheTimeLimit() {
        long start = System.nanoTime();

        assertThatExceptionOfType(RailUnavailableException.class).isThrownBy(() -> guard.call(() -> {
            attempts.incrementAndGet();
            sleep(Duration.ofSeconds(5));
            return "late";
        })).withMessageContaining("no answer within 200 ms");

        assertThat(attempts).hasValue(3);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
    }

    @Test
    void theBreakerOpensOnFailuresThenLetsATrialCallThrough() {
        // Four failed attempts (window 4, 50%) open it in the second call's retries.
        for (int i = 0; i < 2; i++) {
            assertThatExceptionOfType(RailUnavailableException.class).isThrownBy(() -> guard.call(() -> {
                attempts.incrementAndGet();
                throw new RailUnavailableException("503", null, true);
            }));
        }
        assertThat(attempts).hasValue(4);
        assertThat(guard.permitsCalls()).isFalse();

        assertThatExceptionOfType(RailUnavailableException.class)
                .isThrownBy(() -> guard.call(() -> attempts.incrementAndGet()))
                .withMessageContaining("circuit breaker is open")
                .satisfies(e -> assertThat(e.retryable()).isFalse());
        assertThat(attempts).as("no call reached the rail").hasValue(4);

        await().atMost(Duration.ofSeconds(2)).until(guard::permitsCalls);
        assertThat(guard.call(() -> "paid")).isEqualTo("paid");
        assertThat(guard.breaker().getState().name()).isEqualTo("CLOSED");
        assertThat(meters.get("resilience4j.circuitbreaker.state").tags("name", "test", "state", "closed")
                .gauge().value()).isEqualTo(1);
    }

    @Test
    void theBulkheadRefusesCallsBeyondItsLimit() throws Exception {
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (ExecutorService other = Executors.newSingleThreadExecutor()) {
            other.submit(() -> guard.call(() -> {
                inside.countDown();
                waitFor(release);
                return "first";
            }));
            assertThat(inside.await(2, TimeUnit.SECONDS)).isTrue();

            assertThatExceptionOfType(RailUnavailableException.class).isThrownBy(() -> guard.call(() -> "second"))
                    .withMessageContaining("too many calls at once");
            release.countDown();
        }
    }

    @Test
    void withProtectionsOffACallIsTriedOnce() {
        RailGuards off = guards(false);
        try {
            assertThatExceptionOfType(RailUnavailableException.class).isThrownBy(() -> off.get("test").call(() -> {
                attempts.incrementAndGet();
                throw new RailUnavailableException("503", null, true);
            }));
            assertThat(attempts).hasValue(1);
        } finally {
            off.destroy();
        }
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void waitFor(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
