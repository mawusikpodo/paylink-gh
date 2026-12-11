package gh.paylink.simulator.momo.faults;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import java.util.random.RandomGenerator;
import org.springframework.stereotype.Component;

/** The current {@link Faults}, changed at runtime through {@code /admin/faults}, and the draws against them. */
@Component
public class FaultInjector {

    /** What happens to one API call. */
    public enum Outcome { NORMAL, FAIL, TIME_OUT }

    private final AtomicReference<Faults> current = new AtomicReference<>(Faults.NONE);
    private final RandomGenerator random;

    public FaultInjector(RandomGenerator faultRandom) {
        this.random = faultRandom;
    }

    public Faults current() {
        return current.get();
    }

    public void set(Faults faults) {
        current.set(faults);
    }

    /** One draw decides between failing, timing out and a normal answer, so the rates add up. */
    public Outcome nextCall() {
        Faults faults = current.get();
        double draw = random.nextDouble();
        if (draw < faults.failureRate()) {
            return Outcome.FAIL;
        }
        if (draw < faults.failureRate() + faults.timeoutRate()) {
            return Outcome.TIME_OUT;
        }
        return Outcome.NORMAL;
    }

    public Duration nextLatency() {
        Faults faults = current.get();
        return random.nextDouble() < faults.latencyRate() ? faults.latency() : Duration.ZERO;
    }

    public boolean nextRejection() {
        return random.nextDouble() < current.get().rejectionRate();
    }

    public boolean nextDuplicateCallback() {
        return random.nextDouble() < current.get().duplicateCallbackRate();
    }
}
