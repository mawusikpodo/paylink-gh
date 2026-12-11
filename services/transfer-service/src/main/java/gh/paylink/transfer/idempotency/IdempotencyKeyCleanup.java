package gh.paylink.transfer.idempotency;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Deletes keys past their 24 hours. Safe on every instance at once: each delete is one statement. */
@Component
public class IdempotencyKeyCleanup {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyKeyCleanup.class);

    private final IdempotencyKeys keys;

    public IdempotencyKeyCleanup(IdempotencyKeys keys) {
        this.keys = keys;
    }

    @Scheduled(fixedDelayString = "${paylink.idempotency.cleanup-interval}",
            initialDelayString = "${paylink.idempotency.cleanup-interval}")
    public void removeExpired() {
        int removed = keys.removeExpired();
        if (removed > 0) {
            log.info("Removed {} expired idempotency keys", removed);
        }
    }
}
