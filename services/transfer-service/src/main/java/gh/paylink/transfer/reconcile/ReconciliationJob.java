package gh.paylink.transfer.reconcile;

import gh.paylink.transfer.domain.TransferRepository;
import gh.paylink.transfer.domain.TransferStatus;
import gh.paylink.transfer.service.TransferService;
import gh.paylink.transfer.service.TransferService.ReconcileOutcome;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Function;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Finds transfers stuck on their way and settles them (#58, ADR 004 point 9):
 *
 * <ul>
 *   <li>PENDING for more than {@code pendingAfter}: the debit is posted again (the ledger acts on a
 *       transfer id once), then the transfer goes on.</li>
 *   <li>SENT for more than {@code sentAfter}: the rail is asked. Paid completes it, failed reverses it;
 *       unknown to the rail, or no result after {@code flagAfter}, flags it for an admin.</li>
 *   <li>DEBITED is not here: {@code RailDispatchJob} sends those (#55).</li>
 * </ul>
 *
 * <p>One instance at a time: a run holds a Postgres advisory lock on its own connection, so a second
 * instance skips its run. The lock is a session lock, not a transaction's, because each transfer is
 * settled in its own transaction around calls to other services. It goes with the connection if the
 * instance dies.
 *
 * <p>Metrics: {@code paylink.reconciliation} by {@code stuck_in} and {@code outcome}, and
 * {@code paylink.transfers.flagged}. Runbook: docs/runbooks/stuck-transfers.md.
 */
@Component
public class ReconciliationJob {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationJob.class);

    /** Advisory lock key: "reconc" as a number, unique within transfer_db. */
    static final long LOCK_KEY = 0x7265636f6e63L;

    private final TransferRepository transfers;
    private final TransferService service;
    private final DataSource dataSource;
    private final ReconciliationProperties properties;
    private final MeterRegistry meters;
    private final Clock clock;

    public ReconciliationJob(TransferRepository transfers, TransferService service, DataSource dataSource,
                             JdbcClient jdbc, ReconciliationProperties properties, MeterRegistry meters, Clock clock) {
        this.transfers = transfers;
        this.service = service;
        this.dataSource = dataSource;
        this.properties = properties;
        this.meters = meters;
        this.clock = clock;
        Gauge.builder("paylink.transfers.flagged",
                        () -> jdbc.sql("SELECT count(*) FROM transfer WHERE flagged_at IS NOT NULL "
                                + "AND status IN ('PENDING', 'DEBITED', 'SENT')").query(Long.class).single())
                .description("Unfinished transfers flagged for an admin").register(meters);
    }

    @Scheduled(fixedDelayString = "${paylink.reconciliation.interval}",
            initialDelayString = "${paylink.reconciliation.interval}")
    public void run() {
        reconcile();
    }

    /** One run. Returns false when another instance holds the lock, so nothing was done. */
    public boolean reconcile() {
        try (Connection connection = dataSource.getConnection()) {
            if (!advisoryLock(connection, "pg_try_advisory_lock")) {
                log.debug("Reconciliation is running on another instance");
                return false;
            }
            try {
                Instant now = clock.instant();
                settle(TransferStatus.PENDING, now.minus(properties.pendingAfter()), service::reconcilePending);
                settle(TransferStatus.SENT, now.minus(properties.sentAfter()),
                        id -> service.reconcileSent(id, properties.flagAfter(), now));
                return true;
            } finally {
                advisoryLock(connection, "pg_advisory_unlock");
            }
        } catch (SQLException e) {
            throw new DataAccessResourceFailureException("Reconciliation could not take its lock", e);
        }
    }

    private void settle(TransferStatus stuckIn, Instant before, Function<UUID, ReconcileOutcome> step) {
        for (UUID id : transfers.findStuck(stuckIn.name(), before, properties.batchSize())) {
            String outcome;
            try {
                outcome = step.apply(id).name().toLowerCase();
            } catch (RuntimeException e) {
                // One transfer's trouble must not stop the others; it is tried again next run.
                outcome = "error";
                log.warn("Could not reconcile transfer {} ({}): {}", id, stuckIn, e.toString());
            }
            meters.counter("paylink.reconciliation", "stuck_in", stuckIn.name().toLowerCase(), "outcome", outcome)
                    .increment();
        }
    }

    private static boolean advisoryLock(Connection connection, String function) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT " + function + "(" + LOCK_KEY + ")")) {
            return result.next() && result.getBoolean(1);
        }
    }
}
