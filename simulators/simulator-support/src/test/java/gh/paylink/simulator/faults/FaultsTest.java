package gh.paylink.simulator.faults;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class FaultsTest {

    @Test
    void ratesAreSharesFromZeroToOne() {
        assertThat(new Faults(0.15, 0.05, 0.1, Duration.ofSeconds(2), 0.02, 0.05).failureRate()).isEqualTo(0.15);
        assertThatIllegalArgumentException().isThrownBy(() -> new Faults(1.5, 0, 0, Duration.ZERO, 0, 0))
                .withMessageContaining("failureRate");
        assertThatIllegalArgumentException().isThrownBy(() -> new Faults(0, -0.1, 0, Duration.ZERO, 0, 0))
                .withMessageContaining("timeoutRate");
        assertThatIllegalArgumentException().isThrownBy(() -> new Faults(0, 0, Double.NaN, Duration.ZERO, 0, 0))
                .withMessageContaining("latencyRate");
        assertThatIllegalArgumentException().isThrownBy(() -> new Faults(0, 0, 0, Duration.ZERO, 2, 0))
                .withMessageContaining("rejectionRate");
        assertThatIllegalArgumentException().isThrownBy(() -> new Faults(0, 0, 0, Duration.ZERO, 0, 1.01))
                .withMessageContaining("duplicateCallbackRate");
        assertThatIllegalArgumentException().isThrownBy(() -> new Faults(0, 0, 0, Duration.ZERO, 0, 0, -1))
                .withMessageContaining("lostCallbackRate");
    }

    @Test
    void failuresAndTimeoutsShareOneDraw() {
        assertThatIllegalArgumentException().isThrownBy(() -> new Faults(0.7, 0.4, 0, Duration.ZERO, 0, 0))
                .withMessageContaining("together");
    }

    @Test
    void latencyIsBounded() {
        assertThatIllegalArgumentException().isThrownBy(() -> new Faults(0, 0, 1, Duration.ofSeconds(-1), 0, 0));
        assertThatIllegalArgumentException().isThrownBy(() -> new Faults(0, 0, 1, Duration.ofMinutes(2), 0, 0));
    }
}
