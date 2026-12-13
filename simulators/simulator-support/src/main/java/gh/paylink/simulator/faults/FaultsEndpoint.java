package gh.paylink.simulator.faults;

import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.actuate.endpoint.InvalidEndpointRequestException;
import org.springframework.boot.actuate.endpoint.annotation.DeleteOperation;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation;

/**
 * {@code /admin/faults} on the management port: GET shows the settings, POST changes the ones given
 * (JSON, for example {@code {"failureRate": 0.15, "latency": "2s"}}), DELETE turns every fault off.
 */
@Endpoint(id = "faults")
public class FaultsEndpoint {

    private final FaultInjector injector;

    public FaultsEndpoint(FaultInjector injector) {
        this.injector = injector;
    }

    @ReadOperation
    public Faults faults() {
        return injector.current();
    }

    @WriteOperation
    public Faults change(@Nullable Double failureRate, @Nullable Double timeoutRate, @Nullable Double latencyRate,
                         @Nullable Duration latency, @Nullable Double rejectionRate,
                         @Nullable Double duplicateCallbackRate, @Nullable Double lostCallbackRate) {
        Faults now = injector.current();
        Faults next;
        try {
            next = new Faults(
                    failureRate != null ? failureRate : now.failureRate(),
                    timeoutRate != null ? timeoutRate : now.timeoutRate(),
                    latencyRate != null ? latencyRate : now.latencyRate(),
                    latency != null ? latency : now.latency(),
                    rejectionRate != null ? rejectionRate : now.rejectionRate(),
                    duplicateCallbackRate != null ? duplicateCallbackRate : now.duplicateCallbackRate(),
                    lostCallbackRate != null ? lostCallbackRate : now.lostCallbackRate());
        } catch (IllegalArgumentException e) {
            throw new InvalidEndpointRequestException(e.getMessage(), e.getMessage()); // 400
        }
        injector.set(next);
        return next;
    }

    @DeleteOperation
    public Faults reset() {
        injector.set(Faults.NONE);
        return Faults.NONE;
    }
}
