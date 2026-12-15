package gh.paylink.transfer.rail;

import gh.paylink.transfer.domain.TransferStatus;
import gh.paylink.transfer.domain.TransferType;
import gh.paylink.transfer.service.TransferService;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Sends rail transfers left DEBITED (the rail gave no clear answer, or its breaker was open) once
 * their rail lets calls through again (#55). Running on several instances at once is safe: the
 * reference is the transfer id, which the rail pays once, and only a DEBITED transfer becomes SENT.
 * Counted as {@code paylink.rails.dispatch} by rail and outcome.
 * <p>
 * Each round reads every due DEBITED transfer of a rail, oldest first, a page at a time, up to
 * {@code dispatch-max-per-round}, and sends them in parallel (#73: one at a time, 50 a round, it
 * managed about 100 a minute against a slow rail). At most half the rail's bulkhead is used at once,
 * so customers' own sends still find a free slot. The round stops sending to a rail when its breaker
 * opens; what is left stays DEBITED for a later round.
 */
@Component
public class RailDispatchJob {

    private static final Logger log = LoggerFactory.getLogger(RailDispatchJob.class);
    private static final Map<TransferType, String> RAILS = Map.of(TransferType.MOMO, "momo", TransferType.BANK, "ghipss");

    record Due(UUID id, Timestamp updatedAt) {
    }

    private final JdbcClient jdbc;
    private final TransferService service;
    private final RailGuards guards;
    private final ResilienceProperties properties;
    private final MeterRegistry meters;
    private final Clock clock;

    public RailDispatchJob(JdbcClient jdbc, TransferService service, RailGuards guards,
                           ResilienceProperties properties, MeterRegistry meters, Clock clock) {
        this.jdbc = jdbc;
        this.service = service;
        this.guards = guards;
        this.properties = properties;
        this.meters = meters;
        this.clock = clock;
    }

    /** @return how many transfers were sent (whatever the rail answered), all rails together */
    @Scheduled(fixedDelayString = "${paylink.resilience.dispatch-interval}",
            initialDelayString = "${paylink.resilience.dispatch-interval}")
    public int dispatchDebited() {
        int sent = 0;
        for (Map.Entry<TransferType, String> rail : RAILS.entrySet()) {
            sent += dispatch(rail.getKey(), rail.getValue());
        }
        return sent;
    }

    private int dispatch(TransferType type, String rail) {
        RailGuard guard = guards.get(rail);
        if (!guard.permitsCalls()) {
            return 0;
        }
        Semaphore slots = new Semaphore(Math.max(1, properties.rails().get(rail).maxConcurrentCalls() / 2));
        Timestamp before = Timestamp.from(clock.instant().minus(properties.dispatchAfter()));
        Timestamp afterTime = new Timestamp(0);
        UUID afterId = new UUID(0, 0);
        int batch = properties.dispatchBatchSize();
        int sent = 0;
        // Closing the executor waits for the sends still running: the round ends when they have.
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            while (sent < properties.dispatchMaxPerRound()) {
                List<Due> page = jdbc.sql("""
                                SELECT id, updated_at FROM transfer
                                WHERE type = :type AND status = 'DEBITED' AND updated_at < :before
                                  AND (updated_at, id) > (:afterTime, :afterId)
                                ORDER BY updated_at, id
                                LIMIT :limit""")
                        .param("type", type.name())
                        .param("before", before)
                        .param("afterTime", afterTime)
                        .param("afterId", afterId)
                        .param("limit", Math.min(batch, properties.dispatchMaxPerRound() - sent))
                        .query(Due.class)
                        .list();
                for (Due due : page) {
                    slots.acquireUninterruptibly();
                    if (!guard.permitsCalls()) {
                        slots.release();
                        log.info("Dispatch to {} stopped after {} transfers: circuit breaker is open", rail, sent);
                        return sent;
                    }
                    executor.submit(() -> {
                        try {
                            send(due.id(), rail);
                        } finally {
                            slots.release();
                        }
                    });
                    sent++;
                }
                if (page.size() < batch) {
                    break;
                }
                afterTime = page.getLast().updatedAt();
                afterId = page.getLast().id();
            }
        }
        return sent;
    }

    private void send(UUID id, String rail) {
        String outcome;
        try {
            TransferStatus status = service.dispatch(id);
            outcome = status == TransferStatus.DEBITED ? "waiting" : status.name().toLowerCase();
            log.info("Dispatched transfer {} to {}: {}", id, rail, status);
        } catch (RuntimeException e) {
            // One transfer's trouble must not stop the others; it is sent again next round.
            outcome = "error";
            log.warn("Could not dispatch transfer {} to {}: {}", id, rail, e.getMessage());
        }
        meters.counter("paylink.rails.dispatch", "rail", rail, "outcome", outcome).increment();
    }
}
