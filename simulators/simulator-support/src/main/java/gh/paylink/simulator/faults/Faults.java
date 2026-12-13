package gh.paylink.simulator.faults;

import java.time.Duration;
import java.util.Objects;

/**
 * What goes wrong, and how often. Every rate is a share of calls from 0 to 1.
 *
 * @param failureRate           API calls answered 503 before anything is recorded
 * @param timeoutRate           API calls recorded, then held for the timeout delay before answering
 * @param latencyRate           API calls delayed by {@code latency} before they are handled
 * @param latency               the added delay
 * @param rejectionRate         transactions that settle as failed (payee, payer or bank refused)
 * @param duplicateCallbackRate settled results whose callback is sent twice (rails with callbacks only)
 * @param lostCallbackRate      settled results whose callback is never sent, as if lost on the way; the
 *                              status query still answers (rails with callbacks only, #58)
 */
public record Faults(double failureRate, double timeoutRate, double latencyRate, Duration latency,
                     double rejectionRate, double duplicateCallbackRate, double lostCallbackRate) {

    public static final Faults NONE = new Faults(0, 0, 0, Duration.ZERO, 0, 0, 0);

    /** Without lost callbacks. */
    public Faults(double failureRate, double timeoutRate, double latencyRate, Duration latency,
                  double rejectionRate, double duplicateCallbackRate) {
        this(failureRate, timeoutRate, latencyRate, latency, rejectionRate, duplicateCallbackRate, 0);
    }

    public Faults {
        rate("failureRate", failureRate);
        rate("timeoutRate", timeoutRate);
        rate("latencyRate", latencyRate);
        rate("rejectionRate", rejectionRate);
        rate("duplicateCallbackRate", duplicateCallbackRate);
        rate("lostCallbackRate", lostCallbackRate);
        Objects.requireNonNull(latency, "latency");
        if (latency.isNegative() || latency.compareTo(Duration.ofMinutes(1)) > 0) {
            throw new IllegalArgumentException("latency must be between 0 and 1 minute, not " + latency);
        }
        if (failureRate + timeoutRate > 1) {
            throw new IllegalArgumentException("failureRate and timeoutRate together must not exceed 1");
        }
    }

    private static void rate(String name, double value) {
        if (!(value >= 0 && value <= 1)) {
            throw new IllegalArgumentException(name + " must be between 0 and 1, not " + value);
        }
    }
}
