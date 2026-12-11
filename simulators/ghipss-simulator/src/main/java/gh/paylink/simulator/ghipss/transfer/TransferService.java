package gh.paylink.simulator.ghipss.transfer;

import gh.paylink.common.ErrorCode;
import gh.paylink.common.PayLinkException;
import gh.paylink.simulator.ghipss.bank.BankAccount;
import gh.paylink.simulator.ghipss.bank.BankDirectory;
import gh.paylink.simulator.ghipss.config.GhipssProperties;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** Name enquiry, and transfers accepted once per reference. */
@Service
public class TransferService {

    private static final Logger log = LoggerFactory.getLogger(TransferService.class);

    /** What a request produced: the stored transfer, and whether this request created it. */
    public record Accepted(BankTransfer transfer, boolean created) {
    }

    private final BankDirectory banks;
    private final TransferStore store;
    private final GhipssProperties properties;
    private final Clock clock;

    public TransferService(BankDirectory banks, TransferStore store, GhipssProperties properties, Clock clock) {
        this.banks = banks;
        this.store = store;
        this.properties = properties;
        this.clock = clock;
    }

    public BankAccount nameEnquiry(String bankCode, String number) {
        return banks.find(bankCode, number).orElseThrow(() -> new PayLinkException(ErrorCode.ACCOUNT_NOT_FOUND,
                "No account " + number + " at bank " + bankCode));
    }

    /**
     * Refuses at once a transfer to an unknown (404) or closed (409) account; otherwise stores it, or
     * returns the transfer stored earlier under the same reference.
     */
    public Accepted accept(String clientId, String reference, String bankCode, String accountNumber,
                           BigDecimal amount, String currency, String narration) {
        BankAccount account = nameEnquiry(bankCode, accountNumber);
        if (!account.active()) {
            throw new PayLinkException(ErrorCode.ACCOUNT_NOT_ACTIVE,
                    "Account " + accountNumber + " at bank " + bankCode + " is closed");
        }
        Instant now = clock.instant();
        BankTransfer candidate = new BankTransfer(UUID.randomUUID(), clientId, reference, bankCode, accountNumber,
                amount, currency, narration, TransferStatus.PROCESSING, null, now,
                now.plus(properties.settlementDelay()), null);
        BankTransfer stored = store.insertOrGet(candidate);
        if (stored.id().equals(candidate.id())) {
            log.info("Accepted transfer {} to bank {}: {} {}", reference, bankCode, amount, currency);
            return new Accepted(stored, true);
        }
        if (!stored.sameRequestAs(candidate)) {
            throw new PayLinkException(ErrorCode.IDEMPOTENCY_KEY_REUSED,
                    "Reference " + reference + " was already used for a different transfer");
        }
        log.info("Repeated transfer {}: returning the first one, {}", reference, stored.status());
        return new Accepted(stored, false);
    }

    public BankTransfer get(String clientId, String reference) {
        return store.find(clientId, reference).orElseThrow(() -> new PayLinkException(
                ErrorCode.TRANSFER_NOT_FOUND, "No transfer with reference " + reference));
    }
}
