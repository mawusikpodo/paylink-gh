package gh.paylink.transfer.rail;

import gh.paylink.transfer.domain.TransferRepository;
import gh.paylink.transfer.domain.TransferStatus;
import gh.paylink.transfer.domain.TransferType;
import gh.paylink.transfer.service.TransferService;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Sends rail transfers left DEBITED (the rail gave no clear answer, or its breaker was open) once
 * their rail lets calls through again (#55). Running on several instances at once is safe: the
 * reference is the transfer id, which the rail pays once, and only a DEBITED transfer becomes SENT.
 * Counted as {@code paylink.rails.dispatch} by rail and outcome.
 */
@Component
public class RailDispatchJob {

    private static final Logger log = LoggerFactory.getLogger(RailDispatchJob.class);
    private static final int BATCH = 50;
    private static final Map<TransferType, String> RAILS = Map.of(TransferType.MOMO, "momo", TransferType.BANK, "ghipss");

    private final TransferRepository transfers;
    private final TransferService service;
    private final RailGuards guards;
    private final ResilienceProperties properties;
    private final MeterRegistry meters;
    private final Clock clock;

    public RailDispatchJob(TransferRepository transfers, TransferService service, RailGuards guards,
                           ResilienceProperties properties, MeterRegistry meters, Clock clock) {
        this.transfers = transfers;
        this.service = service;
        this.guards = guards;
        this.properties = properties;
        this.meters = meters;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${paylink.resilience.dispatch-interval}",
            initialDelayString = "${paylink.resilience.dispatch-interval}")
    public void dispatchDebited() {
        RAILS.forEach((type, rail) -> {
            if (!guards.get(rail).permitsCalls()) {
                return;
            }
            for (UUID id : transfers.findDebited(type.name(), clock.instant().minus(properties.dispatchAfter()), BATCH)) {
                String outcome;
                try {
                    TransferStatus status = service.dispatch(id);
                    outcome = status == TransferStatus.DEBITED ? "waiting" : status.name().toLowerCase();
                    log.info("Dispatched transfer {} to {}: {}", id, rail, status);
                } catch (RuntimeException e) {
                    outcome = "error";
                    log.warn("Could not dispatch transfer {} to {}: {}", id, rail, e.getMessage());
                }
                meters.counter("paylink.rails.dispatch", "rail", rail, "outcome", outcome).increment();
                if (!guards.get(rail).permitsCalls()) {
                    return;
                }
            }
        });
    }
}
