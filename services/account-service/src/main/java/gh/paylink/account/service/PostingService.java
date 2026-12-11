package gh.paylink.account.service;

import gh.paylink.account.domain.Account;
import gh.paylink.account.domain.AccountRepository;
import gh.paylink.account.domain.Direction;
import gh.paylink.account.domain.LedgerEntry;
import gh.paylink.account.domain.LedgerEntryRepository;
import gh.paylink.account.domain.Money;
import gh.paylink.account.domain.PostingType;
import gh.paylink.common.ErrorCode;
import gh.paylink.common.PayLinkException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Writes balanced postings to the ledger. See docs/adr/002-double-entry-ledger.md.
 *
 * <p>Both accounts are locked with {@code SELECT … FOR UPDATE} in a fixed order, so concurrent
 * postings on the same wallet run one at a time and opposite transfers cannot deadlock. The
 * duplicate check runs after locking, so two identical requests in flight are serialised and the
 * second one sees the first.
 */
@Service
public class PostingService {

    private final AccountRepository accounts;
    private final LedgerEntryRepository entries;

    public PostingService(AccountRepository accounts, LedgerEntryRepository entries) {
        this.accounts = accounts;
        this.entries = entries;
    }

    @Transactional
    public PostingResult post(PostingCommand command) {
        UUID transferId = Objects.requireNonNull(command.transferId(), "transferId");
        PostingType type = Objects.requireNonNullElse(command.postingType(), PostingType.TRANSFER);
        UUID debitId = Objects.requireNonNull(command.debitAccountId(), "debitAccountId");
        UUID creditId = Objects.requireNonNull(command.creditAccountId(), "creditAccountId");
        BigDecimal amount = Money.requirePositive(command.amount());
        if (debitId.equals(creditId)) {
            throw new PayLinkException(ErrorCode.VALIDATION_FAILED, "Debit and credit accounts must differ");
        }

        Map<UUID, Account> locked = lockInOrder(debitId, creditId);

        List<LedgerEntry> existing = entries.findByTransferIdAndPostingType(transferId, type);
        if (!existing.isEmpty()) {
            return replay(existing, transferId, type, debitId, creditId, amount);
        }

        Instant now = Instant.now();
        BigDecimal debitBalance = locked.get(debitId).debit(amount);
        BigDecimal creditBalance = locked.get(creditId).credit(amount);
        entries.save(new LedgerEntry(debitId, transferId, type, Direction.DEBIT, amount, debitBalance, now));
        entries.save(new LedgerEntry(creditId, transferId, type, Direction.CREDIT, amount, creditBalance, now));
        return new PostingResult(transferId, type, debitId, creditId, amount, now, false);
    }

    private Map<UUID, Account> lockInOrder(UUID first, UUID second) {
        Map<UUID, Account> locked = new HashMap<>();
        Stream.of(first, second).sorted().forEach(id -> locked.put(id, accounts.findByIdForUpdate(id)
                .orElseThrow(() -> new PayLinkException(ErrorCode.ACCOUNT_NOT_FOUND, "Account " + id + " does not exist"))));
        return locked;
    }

    private static PostingResult replay(List<LedgerEntry> existing, UUID transferId, PostingType type,
                                        UUID debitId, UUID creditId, BigDecimal amount) {
        LedgerEntry debit = find(existing, Direction.DEBIT);
        LedgerEntry credit = find(existing, Direction.CREDIT);
        boolean same = debit.getAccountId().equals(debitId)
                && credit.getAccountId().equals(creditId)
                && debit.getAmount().compareTo(amount) == 0;
        if (!same) {
            throw new PayLinkException(ErrorCode.IDEMPOTENCY_KEY_REUSED,
                    "A " + type + " posting for transfer " + transferId + " already exists with different details");
        }
        return new PostingResult(transferId, type, debitId, creditId, debit.getAmount(), debit.getCreatedAt(), true);
    }

    private static LedgerEntry find(List<LedgerEntry> entries, Direction direction) {
        return entries.stream()
                .filter(entry -> entry.getDirection() == direction)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Posting is missing its " + direction + " entry"));
    }
}
