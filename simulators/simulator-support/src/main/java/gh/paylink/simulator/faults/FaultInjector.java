package gh.paylink.simulator.faults;

import gh.paylink.common.ErrorCode;
import gh.paylink.common.PayLinkException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import java.util.random.RandomGenerator;

/**
 * The current {@link Faults}, changed at runtime through {@code /admin/faults}, and the draws against
 * them. A simulator's API calls {@link #beforeCall()} first and {@link #afterRecording} once the request
 * is stored.
 */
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

    /**
     * Waits out any latency, then fails the call (503, before anything is recorded) or returns what
     * happens after recording: {@link Outcome#NORMAL} or {@link Outcome#TIME_OUT}.
     */
    public Outcome beforeCall() {
        pause(nextLatency());
        Outcome outcome = nextCall();
        if (outcome == Outcome.FAIL) {
            throw new PayLinkException(ErrorCode.SERVICE_UNAVAILABLE, "Simulated outage: nothing was recorded; try again");
        }
        return outcome;
    }

    /** For a timed-out call: holds the answer for {@code timeoutDelay}, after the request was stored. */
    public void afterRecording(Outcome outcome, Duration timeoutDelay) {
        if (outcome == Outcome.TIME_OUT) {
            pause(timeoutDelay);
        }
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

    public boolean nextLostCallback() {
        return random.nextDouble() < current.get().lostCallbackRate();
    }

    private static void pause(Duration delay) {
        if (delay.isZero()) {
            return;
        }
        try {
            Thread.sleep(delay);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
