package gh.paylink.transfer.rail.ghipss;

import gh.paylink.transfer.domain.TransferRepository;
import gh.paylink.transfer.service.TransferService;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * GhIPSS sends no callbacks: this job asks it about every SENT bank transfer and applies the answer.
 * Several instances may check the same transfer; that is safe, as a finished transfer never changes
 * and the ledger posts a reversal once per transfer.
 */
@Component
public class BankStatusJob {

    private static final Logger log = LoggerFactory.getLogger(BankStatusJob.class);
    private static final int BATCH = 50;

    private final TransferRepository transfers;
    private final TransferService service;

    public BankStatusJob(TransferRepository transfers, TransferService service) {
        this.transfers = transfers;
        this.service = service;
    }

    @Scheduled(fixedDelayString = "${paylink.rails.ghipss.poll-interval}",
            initialDelayString = "${paylink.rails.ghipss.poll-interval}")
    public void checkSentTransfers() {
        for (UUID id : transfers.findSentBankTransfers(BATCH)) {
            try {
                service.checkBankTransfer(id);
            } catch (RuntimeException e) {
                // One transfer's trouble must not stop the others; it is checked again next time.
                log.warn("Could not check bank transfer {}: {}", id, e.getMessage());
            }
        }
    }
}
