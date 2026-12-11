package gh.paylink.simulator.momo.faults;

import static org.assertj.core.api.Assertions.assertThat;

import gh.paylink.simulator.momo.faults.FaultInjector.Outcome;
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
        FaultInjector injector = new FaultInjector(draws(0.0, 0.0, 0.0, 0.0));

        assertThat(injector.current()).isEqualTo(Faults.NONE);
        assertThat(injector.nextCall()).isEqualTo(Outcome.NORMAL);
        assertThat(injector.nextLatency()).isZero();
        assertThat(injector.nextRejection()).isFalse();
        assertThat(injector.nextDuplicateCallback()).isFalse();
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
}
