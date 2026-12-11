package gh.paylink.transfer.service;

import gh.paylink.common.ErrorCode;
import gh.paylink.common.PayLinkException;
import gh.paylink.transfer.client.AccountClient;
import gh.paylink.transfer.client.AccountServiceUnavailableException;
import gh.paylink.transfer.client.PostingNotSentException;
import gh.paylink.transfer.client.PostingRejectedException;
import gh.paylink.transfer.client.PostingRequest;
import gh.paylink.transfer.domain.Transfer;
import gh.paylink.transfer.domain.TransferRepository;
import gh.paylink.transfer.domain.TransferStatus;
import gh.paylink.transfer.idempotency.IdempotencyKeys;
import gh.paylink.transfer.idempotency.IdempotentRequest;
import gh.paylink.transfer.idempotency.KeyInProgressException;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import java.sql.SQLException;
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs a transfer through its state machine. The remote call to account-service happens outside
 * any database transaction: the PENDING row is committed first, so a crash or timeout always
 * leaves a record to settle later. See docs/design/phase1-ledger-and-transfers.md.
 */
@Service
public class TransferService {

    private static final Logger log = LoggerFactory.getLogger(TransferService.class);

    /** A transfer, and whether it was created earlier under the same idempotency key. */
    public record Result(Transfer transfer, boolean replayed) {
    }

    private final TransferRepository transfers;
    private final AccountClient accounts;
    private final IdempotencyKeys keys;
    private final TransactionTemplate transaction;

    public TransferService(TransferRepository transfers, AccountClient accounts, IdempotencyKeys keys,
                           TransactionTemplate transaction) {
        this.transfers = transfers;
        this.accounts = accounts;
        this.keys = keys;
        this.transaction = transaction;
    }

    /**
     * The transfer an earlier request with the same key created, as it stands now; empty when the key
     * is new. Nothing is sent again.
     *
     * @throws PayLinkException       IDEMPOTENCY_KEY_REUSED for the same key with a different request
     * @throws KeyInProgressException when that transfer is still PENDING
     */
    @Transactional(readOnly = true)
    public Optional<Transfer> replay(IdempotentRequest request) {
        return keys.transferFor(request).map(this::finishedOrInProgress);
    }

    /** Moves money between two wallets, without an idempotency key. */
    public Transfer walletToWallet(UUID source, UUID destination, BigDecimal amount, String narration) {
        return walletToWallet(null, source, destination, amount, narration).transfer();
    }

    /**
     * Moves money between two wallets. Returns the transfer as COMPLETED or FAILED. With a key, the
     * PENDING transfer and the key are stored in one transaction, so of any number of requests with
     * one key exactly one creates a transfer; the others get it as a replay.
     *
     * @throws TransferOutcomeUnknownException when account-service gave no clear answer
     * @throws KeyInProgressException         when a request with the same key has not finished
     */
    public Result walletToWallet(@Nullable IdempotentRequest key, UUID source, UUID destination, BigDecimal amount,
                                 String narration) {
        Transfer candidate = Transfer.walletToWallet(source, destination, amount, narration);
        Transfer transfer;
        if (key == null) {
            transfer = transfers.save(candidate);
        } else {
            Optional<Transfer> created = createWithKey(key, candidate);
            if (created.isEmpty()) {
                Transfer earlier = replay(key).orElseThrow(() -> new KeyInProgressException(null));
                return new Result(earlier, true);
            }
            transfer = created.get();
        }
        return new Result(send(transfer, source, destination), false);
    }

    private Optional<Transfer> createWithKey(IdempotentRequest key, Transfer candidate) {
        try {
            return transaction.execute(status -> {
                Transfer saved = transfers.saveAndFlush(candidate);
                if (keys.claim(key, saved.getId())) {
                    return Optional.of(saved);
                }
                status.setRollbackOnly();
                return Optional.empty();
            });
        } catch (DataAccessException e) {
            if (!isLockTimeout(e)) {
                throw e;
            }
            log.info("Idempotency key {} is held by another request", key.key());
            throw new KeyInProgressException(null);
        }
    }

    /** Postgres 55P03, lock_not_available: Spring leaves it uncategorised. */
    private static boolean isLockTimeout(Throwable e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && "55P03".equals(sql.getSQLState())) {
                return true;
            }
        }
        return false;
    }

    private Transfer finishedOrInProgress(UUID transferId) {
        Transfer transfer = get(transferId);
        if (transfer.getStatus() == TransferStatus.PENDING) {
            throw new KeyInProgressException(transferId);
        }
        return transfer;
    }

    private Transfer send(Transfer transfer, UUID source, UUID destination) {
        try {
            accounts.post(PostingRequest.transfer(transfer.getId(), source, destination, transfer.getAmount()));
        } catch (PostingRejectedException e) {
            log.info("Transfer {} failed: {}", transfer.getId(), e.code());
            transfer.fail(e.code());
            return transfers.save(transfer);
        } catch (PostingNotSentException e) {
            // Certain that nothing moved: no token, so no posting left transfer-service.
            log.warn("Transfer {} failed before sending: {}", transfer.getId(), e.getMessage());
            transfer.fail(ErrorCode.SERVICE_UNAVAILABLE);
            return transfers.save(transfer);
        } catch (AccountServiceUnavailableException e) {
            log.warn("Transfer {} left PENDING: {}", transfer.getId(), e.getMessage());
            throw new TransferOutcomeUnknownException(transfer.getId(), e);
        }
        // A wallet posting debits and credits at once, so the transfer completes in one step.
        transfer.moveTo(TransferStatus.DEBITED);
        transfer.moveTo(TransferStatus.SENT);
        transfer.moveTo(TransferStatus.COMPLETED);
        log.info("Transfer {} completed", transfer.getId());
        return transfers.save(transfer);
    }

    @Transactional(readOnly = true)
    public Transfer get(UUID id) {
        return transfers.findById(id)
                .orElseThrow(() -> new PayLinkException(ErrorCode.TRANSFER_NOT_FOUND, "Transfer " + id + " does not exist"));
    }

    @Transactional(readOnly = true)
    public Page<Transfer> forAccount(UUID accountId, int page, int size) {
        Sort newestFirst = Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"));
        return transfers.findBySourceAccountIdOrDestination(accountId, accountId.toString(),
                PageRequest.of(page, size, newestFirst));
    }
}
