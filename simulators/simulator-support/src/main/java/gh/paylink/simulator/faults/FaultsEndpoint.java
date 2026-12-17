package gh.paylink.simulator.faults;

import gh.paylink.common.audit.AuditTrail;
import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.actuate.endpoint.InvalidEndpointRequestException;
import org.springframework.boot.actuate.endpoint.annotation.DeleteOperation;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * {@code /admin/faults} on the management port: GET shows the settings, POST changes the ones given
 * (JSON, for example {@code {"failureRate": 0.15, "latency": "2s"}}), DELETE turns every fault off.
 * <p>
 * Every change is audited (#131) when the simulator has an {@link AuditTrail}. The management port has
 * no login: the actor is the port and the address the request came from (docs/design/audit-log.md).
 */
@Endpoint(id = "faults")
public class FaultsEndpoint {

    static final String ACTOR_PREFIX = "management-port@";
    static final String TARGET = "faults";

    private final FaultInjector injector;
    private final @Nullable AuditTrail audit;

    public FaultsEndpoint(FaultInjector injector, @Nullable AuditTrail audit) {
        this.injector = injector;
        this.audit = audit;
    }

    public FaultsEndpoint(FaultInjector injector) {
        this(injector, null);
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
        String actor = actor();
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
            if (audit != null) {
                audit.failed(actor, "FAULTS_CHANGE", TARGET, e);
            }
            throw new InvalidEndpointRequestException(e.getMessage(), e.getMessage()); // 400
        }
        injector.set(next);
        if (audit != null) {
            audit.succeeded(actor, "FAULTS_CHANGE", TARGET, "now " + next + "; was " + now);
        }
        return next;
    }

    @DeleteOperation
    public Faults reset() {
        Faults was = injector.current();
        injector.set(Faults.NONE);
        if (audit != null) {
            audit.succeeded(actor(), "FAULTS_RESET", TARGET, "now " + Faults.NONE + "; was " + was);
        }
        return Faults.NONE;
    }

    /** The management port and the caller's address: the port has no login to name a person. */
    private static String actor() {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes request
                ? ACTOR_PREFIX + request.getRequest().getRemoteAddr()
                : ACTOR_PREFIX + "unknown";
    }
}
