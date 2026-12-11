package gh.paylink.simulator.ghipss.transfer;

import gh.paylink.simulator.faults.FaultInjector;
import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Settles PROCESSING transfers once their delay is over: most settle, the rejection fault rejects some. */
@Component
public class Settlement {

    private static final Logger log = LoggerFactory.getLogger(Settlement.class);
    private static final int BATCH = 50;

    private final TransferStore store;
    private final FaultInjector faults;
    private final Clock clock;

    public Settlement(TransferStore store, FaultInjector faults, Clock clock) {
        this.store = store;
        this.faults = faults;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${paylink.ghipss.poll-interval}")
    @Transactional
    public void settleDue() {
        Instant now = clock.instant();
        for (BankTransfer due : store.lockDueForSettlement(now, BATCH)) {
            boolean rejected = faults.nextRejection();
            TransferStatus status = rejected ? TransferStatus.REJECTED : TransferStatus.SETTLED;
            String reason = rejected ? "BENEFICIARY_BANK_DECLINED" : null;
            store.settle(due.id(), status, reason, now);
            log.info("Settled transfer {}: {}{}", due.reference(), status, reason == null ? "" : " (" + reason + ")");
        }
    }
}
