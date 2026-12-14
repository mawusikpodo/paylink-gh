package gh.paylink.simulator.faults;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import gh.paylink.common.ErrorCode;
import gh.paylink.common.PayLinkException;

import gh.paylink.simulator.faults.FaultInjector.Outcome;
import java.time.Duration;
import java.util.random.RandomGenerator;
import org.junit.jupiter.api.Test;

class FaultInjectorTest {

    /** Returns the given draws in turn. */
    private static RandomGenerator draws(double... values) {
        return new RandomGenerator() {
            private int next;

            @Override
            public long nextLong() {
                throw new UnsupportedOperationException();
            }

            @Override
            public double nextDouble() {
                return values[next++];
            }
        };
    }

    @Test
    void oneDrawPicksFailureThenTimeoutThenNormal() {
        FaultInjector injector = new FaultInjector(draws(0.10, 0.17, 0.30));
        injector.set(new Faults(0.15, 0.05, 0, Duration.ZERO, 0, 0));

        assertThat(injector.nextCall()).isEqualTo(Outcome.FAIL);     // below 0.15
        assertThat(injector.nextCall()).isEqualTo(Outcome.TIME_OUT); // 0.15 to 0.20
        assertThat(injector.nextCall()).isEqualTo(Outcome.NORMAL);
    }

    @Test
    void noFaultsByDefault() {
        FaultInjector injector = new FaultInjector(draws(0.0, 0.0, 0.0, 0.0, 0.0));

        assertThat(injector.current()).isEqualTo(Faults.NONE);
        assertThat(injector.nextCall()).isEqualTo(Outcome.NORMAL);
        assertThat(injector.nextLatency()).isZero();
        assertThat(injector.nextRejection()).isFalse();
        assertThat(injector.nextDuplicateCallback()).isFalse();
        assertThat(injector.nextLostCallback()).isFalse();
    }

    @Test
    void latencyRejectionAndDuplicatesFollowTheirRates() {
        FaultInjector injector = new FaultInjector(draws(0.05, 0.5, 0.01, 0.99, 0.2, 0.3));
        injector.set(new Faults(0, 0, 0.1, Duration.ofSeconds(2), 0.02, 0.25));

        assertThat(injector.nextLatency()).isEqualTo(Duration.ofSeconds(2));
        assertThat(injector.nextLatency()).isZero();
        assertThat(injector.nextRejection()).isTrue();
        assertThat(injector.nextRejection()).isFalse();
        assertThat(injector.nextDuplicateCallback()).isTrue();
        assertThat(injector.nextDuplicateCallback()).isFalse();
    }

    @Test
    void beforeCallWaitsOutLatencyThenFailsOrPassesOn() {
        FaultInjector injector = new FaultInjector(draws(0.0, 0.10, 0.0, 0.17, 0.0, 0.5));
        injector.set(new Faults(0.15, 0.05, 1, Duration.ofMillis(50), 0, 0));

        long start = System.nanoTime();
        assertThatExceptionOfType(PayLinkException.class).isThrownBy(injector::beforeCall)
                .satisfies(e -> assertThat(e.code()).isEqualTo(ErrorCode.SERVICE_UNAVAILABLE));
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThanOrEqualTo(Duration.ofMillis(50));
        assertThat(injector.beforeCall()).isEqualTo(Outcome.TIME_OUT);
        assertThat(injector.beforeCall()).isEqualTo(Outcome.NORMAL);
    }

    @Test
    void onlyATimedOutCallIsHeld() {
        FaultInjector injector = new FaultInjector(draws());

        long start = System.nanoTime();
        injector.afterRecording(Outcome.NORMAL, Duration.ofSeconds(5));
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(1));
        start = System.nanoTime();
        injector.afterRecording(Outcome.TIME_OUT, Duration.ofMillis(100));
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThanOrEqualTo(Duration.ofMillis(100));
    }

    @Test
    void lostCallbacksFollowTheirRate() {
        FaultInjector injector = new FaultInjector(draws(0.05, 0.5));
        injector.set(new Faults(0, 0, 0, Duration.ZERO, 0, 0, 0.1));

        assertThat(injector.nextLostCallback()).isTrue();
        assertThat(injector.nextLostCallback()).isFalse();
    }

    @Test
    void aHeldCallInterruptedOnShutdownAnswersAtOnceAndKeepsTheInterrupt() {
        FaultInjector injector = new FaultInjector(draws());
        Thread.currentThread().interrupt();
        try {
            long start = System.nanoTime();
            injector.afterRecording(Outcome.TIME_OUT, Duration.ofSeconds(5));

            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(1));
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void aTimeOutWithNoDelayIsNotHeld() {
        FaultInjector injector = new FaultInjector(draws());

        long start = System.nanoTime();
        injector.afterRecording(Outcome.TIME_OUT, Duration.ZERO);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(500));
    }
}
