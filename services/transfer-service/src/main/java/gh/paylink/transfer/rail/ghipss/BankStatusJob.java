package gh.paylink.transfer.rail.ghipss;

import gh.paylink.transfer.service.TransferService;
import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * GhIPSS sends no callbacks: this job asks it about every SENT bank transfer and applies the answer.
 * Several instances may check the same transfer; that is safe, as a finished transfer never changes
 * and the ledger posts a reversal once per transfer.
 * <p>
 * Each round reads every SENT bank transfer, oldest first, a page at a time, up to
 * {@code status-max-per-round} (#59: a fixed 50 a round fell behind the load). It pages by
 * (updated_at, id), so transfers GhIPSS is still processing do not hold back the ones behind them.
 * Transfers flagged for an admin (#58) are left alone.
 */
@Component
public class BankStatusJob {

    private static final Logger log = LoggerFactory.getLogger(BankStatusJob.class);

    record Due(UUID id, Timestamp updatedAt) {
    }

    private final JdbcClient jdbc;
    private final TransferService service;
    private final GhipssProperties properties;

    public BankStatusJob(JdbcClient jdbc, TransferService service, GhipssProperties properties) {
        this.jdbc = jdbc;
        this.service = service;
        this.properties = properties;
    }

    /** @return how many transfers were checked */
    @Scheduled(fixedDelayString = "${paylink.rails.ghipss.poll-interval}",
            initialDelayString = "${paylink.rails.ghipss.poll-interval}")
    public int checkSentTransfers() {
        int batch = properties.statusBatchSize();
        Timestamp afterTime = new Timestamp(0);
        UUID afterId = new UUID(0, 0);
        int checked = 0;
        while (checked < properties.statusMaxPerRound()) {
            List<Due> page = jdbc.sql("""
                            SELECT id, updated_at FROM transfer
                            WHERE type = 'BANK' AND status = 'SENT' AND flagged_at IS NULL
                              AND (updated_at, id) > (:afterTime, :afterId)
                            ORDER BY updated_at, id
                            LIMIT :limit""")
                    .param("afterTime", afterTime)
                    .param("afterId", afterId)
                    .param("limit", Math.min(batch, properties.statusMaxPerRound() - checked))
                    .query(Due.class)
                    .list();
            for (Due due : page) {
                check(due.id());
            }
            checked += page.size();
            if (page.size() < batch) {
                break;
            }
            afterTime = page.getLast().updatedAt();
            afterId = page.getLast().id();
        }
        return checked;
    }

    private void check(UUID id) {
        try {
            service.checkBankTransfer(id);
        } catch (RuntimeException e) {
            // One transfer's trouble must not stop the others; it is checked again next round.
            log.warn("Could not check bank transfer {}: {}", id, e.getMessage());
        }
    }
}
