package gh.paylink.simulator.momo.payment;

import gh.paylink.simulator.faults.FaultInjector;
import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Settles PENDING transactions once their delay is over: most succeed, the rejection fault fails some.
 * The lost-callback fault settles one without ever sending its callback; only a status query finds it.
 */
@Component
public class Settlement {

    private static final Logger log = LoggerFactory.getLogger(Settlement.class);
    private static final int BATCH = 50;

    private final TransactionStore store;
    private final FaultInjector faults;
    private final Clock clock;

    public Settlement(TransactionStore store, FaultInjector faults, Clock clock) {
        this.store = store;
        this.faults = faults;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${paylink.momo.poll-interval}")
    @Transactional
    public void settleDue() {
        Instant now = clock.instant();
        for (Transaction due : store.lockDueForSettlement(now, BATCH)) {
            boolean rejected = faults.nextRejection();
            Status status = rejected ? Status.FAILED : Status.SUCCESSFUL;
            String reason = rejected ? rejectionReason(due.kind()) : null;
            boolean lostCallback = faults.nextLostCallback();
            store.settle(due.id(), status, reason, now, faults.nextDuplicateCallback(), lostCallback);
            log.info("Settled {} {}: {}{}{}", due.kind(), due.reference(), status, reason == null ? "" : " (" + reason + ")",
                    lostCallback ? "; callback lost (fault)" : "");
        }
    }

    private static String rejectionReason(Kind kind) {
        return kind == Kind.DISBURSEMENT ? "PAYEE_NOT_FOUND" : "PAYER_DECLINED";
    }
}
