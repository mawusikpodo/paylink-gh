package gh.paylink.simulator.momo.payment;

import gh.paylink.common.ErrorCode;
import gh.paylink.common.PayLinkException;
import gh.paylink.simulator.momo.config.MomoProperties;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** Accepts collections and disbursements once per reference, and reads them back. */
@Service
public class PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    /** What a request produced: the stored transaction, and whether this request created it. */
    public record Accepted(Transaction transaction, boolean created) {
    }

    private final TransactionStore store;
    private final MomoProperties properties;
    private final Clock clock;

    public PaymentService(TransactionStore store, MomoProperties properties, Clock clock) {
        this.store = store;
        this.properties = properties;
        this.clock = clock;
    }

    public Accepted accept(String clientId, Kind kind, String reference, String msisdn, BigDecimal amount,
                           String currency, String note) {
        Instant now = clock.instant();
        Transaction candidate = new Transaction(UUID.randomUUID(), clientId, kind, reference, msisdn, amount,
                currency, note, Status.PENDING, null, now, now.plus(properties.settlementDelay()), null,
                CallbackStatus.NOT_DUE, 0, null, false, 0);
        Transaction stored = store.insertOrGet(candidate);
        if (stored.id().equals(candidate.id())) {
            log.info("Accepted {} {} for {}: {} {}", kind, reference, candidate.maskedMsisdn(), amount, currency);
            return new Accepted(stored, true);
        }
        if (!stored.sameRequestAs(candidate)) {
            throw new PayLinkException(ErrorCode.IDEMPOTENCY_KEY_REUSED,
                    "Reference " + reference + " was already used for a different " + kind.name().toLowerCase());
        }
        log.info("Repeated {} {}: returning the first one, {}", kind, reference, stored.status());
        return new Accepted(stored, false);
    }

    public Transaction get(String clientId, Kind kind, String reference) {
        return store.find(clientId, kind, reference).orElseThrow(() -> new PayLinkException(
                ErrorCode.RESOURCE_NOT_FOUND, "No " + kind.name().toLowerCase() + " with reference " + reference));
    }
}
