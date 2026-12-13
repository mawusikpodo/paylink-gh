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
import gh.paylink.transfer.domain.TransferType;
import gh.paylink.transfer.idempotency.IdempotencyKeys;
import gh.paylink.transfer.idempotency.IdempotentRequest;
import gh.paylink.transfer.idempotency.KeyInProgressException;
import gh.paylink.transfer.rail.RailRejectedException;
import gh.paylink.transfer.rail.RailUnavailableException;
import gh.paylink.transfer.rail.ghipss.GhipssClient;
import gh.paylink.transfer.rail.ghipss.GhipssProperties;
import gh.paylink.transfer.rail.momo.MomoCallback;
import gh.paylink.transfer.rail.momo.MomoClient;
import gh.paylink.transfer.rail.momo.MomoProperties;
import gh.paylink.transfer.reconcile.RailAnswer;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs a transfer through its state machine. Remote calls (account-service, the rails) happen
 * outside any database transaction: the PENDING row is committed first, so a crash or timeout always
 * leaves a record to settle later. See docs/design/phase1-ledger-and-transfers.md and
 * docs/design/phase3-rails.md.
 */
@Service
public class TransferService {

    private static final Logger log = LoggerFactory.getLogger(TransferService.class);

    /** A transfer, and whether it was created earlier under the same idempotency key. */
    public record Result(Transfer transfer, boolean replayed) {
    }

    /** What a rail callback did. */
    public enum CallbackOutcome { APPLIED, DUPLICATE, IGNORED, UNKNOWN, CONFLICT, RETRY_LATER }

    /** What reconciling one stuck transfer did (#58): its status afterwards, or why it did not move. */
    public enum ReconcileOutcome { COMPLETED, REVERSED, FAILED, DEBITED, SENT, WAITING, FLAGGED, SKIPPED }

    private final TransferRepository transfers;
    private final AccountClient accounts;
    private final IdempotencyKeys keys;
    private final TransactionTemplate transaction;
    private final MomoClient momo;
    private final MomoProperties momoProperties;
    private final GhipssClient ghipss;
    private final GhipssProperties ghipssProperties;

    public TransferService(TransferRepository transfers, AccountClient accounts, IdempotencyKeys keys,
                           TransactionTemplate transaction, MomoClient momo, MomoProperties momoProperties,
                           GhipssClient ghipss, GhipssProperties ghipssProperties) {
        this.transfers = transfers;
        this.accounts = accounts;
        this.keys = keys;
        this.transaction = transaction;
        this.momo = momo;
        this.momoProperties = momoProperties;
        this.ghipss = ghipss;
        this.ghipssProperties = ghipssProperties;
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
        return create(key, Transfer.walletToWallet(source, destination, amount, narration), transfer -> {
            Transfer debited = debit(transfer, destination);
            if (debited.getStatus() == TransferStatus.FAILED) {
                return debited;
            }
            // A wallet posting debits and credits at once, so the transfer completes in one step.
            debited.moveTo(TransferStatus.DEBITED);
            debited.moveTo(TransferStatus.SENT);
            debited.moveTo(TransferStatus.COMPLETED);
            log.info("Transfer {} completed", debited.getId());
            return transfers.save(debited);
        });
    }

    /**
     * Pays out to a MoMo number (#53): debits the wallet into MOMO_CLEARING, then asks the rail to
     * pay with the transfer id as reference. Returns the transfer as SENT (the rail accepted it;
     * its callback finishes it), DEBITED (no clear answer from the rail: it is sent again later),
     * REVERSED (the rail refused it outright) or FAILED (the debit was refused).
     *
     * @throws TransferOutcomeUnknownException when account-service gave no clear answer to the debit
     */
    public Result toMomo(@Nullable IdempotentRequest key, UUID source, String msisdn, BigDecimal amount,
                         String narration) {
        return create(key, Transfer.toMomo(source, msisdn, amount, narration), transfer -> {
            Transfer debited = debit(transfer, momoProperties.clearingAccount());
            if (debited.getStatus() == TransferStatus.FAILED) {
                return debited;
            }
            debited.moveTo(TransferStatus.DEBITED);
            return sendToMomo(transfers.save(debited));
        });
    }

    /**
     * Sends money to a bank account through GhIPSS (#54): debits the wallet into GHIPSS_CLEARING,
     * then sends the transfer with its id as reference. Returns it as SENT (accepted; the status job
     * finishes it), DEBITED (no clear answer from the rail), REVERSED (refused outright: unknown or
     * closed account) or FAILED (the debit was refused).
     *
     * @throws TransferOutcomeUnknownException when account-service gave no clear answer to the debit
     */
    public Result toBank(@Nullable IdempotentRequest key, UUID source, String bankCode, String accountNumber,
                         BigDecimal amount, String narration) {
        return create(key, Transfer.toBank(source, bankCode, accountNumber, amount, narration), transfer -> {
            Transfer debited = debit(transfer, ghipssProperties.clearingAccount());
            if (debited.getStatus() == TransferStatus.FAILED) {
                return debited;
            }
            debited.moveTo(TransferStatus.DEBITED);
            return sendToGhipss(transfers.save(debited));
        });
    }

    /**
     * Asks GhIPSS about one SENT bank transfer and applies its answer: SETTLED completes it, REJECTED
     * reverses it, PROCESSING leaves it. Safe to repeat and to run on several instances.
     */
    public void checkBankTransfer(UUID id) {
        Transfer transfer = get(id);
        if (transfer.getStatus() != TransferStatus.SENT || transfer.getType() != TransferType.BANK) {
            return;
        }
        Optional<GhipssClient.BankTransfer> onRail = ghipss.status(id);
        if (onRail.isEmpty()) {
            // Accepted earlier, unknown now: never guess. Reconciliation (#58) flags it for an admin.
            log.error("GhIPSS does not know SENT bank transfer {}", id);
            return;
        }
        GhipssClient.BankTransfer result = onRail.get();
        if (result.settled()) {
            Transfer completed = update(id, t -> {
                if (t.getStatus() == TransferStatus.SENT) {
                    t.completeOnRail(String.valueOf(result.sessionId()));
                }
            });
            log.info("Bank transfer {} settled: {}", id, completed.getStatus());
        } else if (result.rejected()) {
            reverse(transfer, result.reason() == null ? "GHIPSS_REJECTED" : result.reason());
        }
    }

    /**
     * Sends a DEBITED rail transfer again (#55): its first send got no clear answer, or the breaker
     * was open. The reference is the same, so the rail pays it once. Returns its status afterwards.
     */
    public TransferStatus dispatch(UUID id) {
        Transfer transfer = get(id);
        if (transfer.getStatus() != TransferStatus.DEBITED) {
            return transfer.getStatus();
        }
        Transfer after = switch (transfer.getType()) {
            case MOMO -> sendToMomo(transfer);
            case BANK -> sendToGhipss(transfer);
            case WALLET -> transfer;
        };
        return after.getStatus();
    }

    /**
     * Rolls a stuck PENDING transfer forward (#58, ADR 004 point 4): posts its debit again with the same
     * transfer id. The ledger posts an id once, so a debit that landed after a timeout is found, not
     * repeated; one that never arrived is made now. Refused: FAILED. A wallet transfer then completes;
     * a rail transfer is sent. No answer: it waits for the next run.
     */
    public ReconcileOutcome reconcilePending(UUID id) {
        Transfer transfer = get(id);
        if (transfer.getStatus() != TransferStatus.PENDING || transfer.isFlagged()) {
            return ReconcileOutcome.SKIPPED;
        }
        UUID credit = transfer.getType() == TransferType.WALLET
                ? UUID.fromString(transfer.getDestination()) : clearingFor(transfer);
        try {
            accounts.post(PostingRequest.transfer(id, transfer.getSourceAccountId(), credit, transfer.getAmount()));
        } catch (PostingRejectedException e) {
            update(id, t -> {
                if (t.getStatus() == TransferStatus.PENDING) {
                    t.fail(e.code());
                }
            });
            log.info("Stuck transfer {} failed: its debit was refused ({})", id, e.code());
            return ReconcileOutcome.FAILED;
        } catch (AccountServiceUnavailableException | PostingNotSentException e) {
            log.warn("Stuck transfer {} stays PENDING: {}", id, e.getMessage());
            return ReconcileOutcome.WAITING;
        }
        Transfer debited = update(id, t -> {
            if (t.getStatus() == TransferStatus.PENDING) {
                t.moveTo(TransferStatus.DEBITED);
                if (t.getType() == TransferType.WALLET) {
                    t.moveTo(TransferStatus.SENT);
                    t.moveTo(TransferStatus.COMPLETED);
                }
            }
        });
        log.info("Stuck transfer {} debited on reconciliation: {}", id, debited.getStatus());
        TransferStatus after = debited.getStatus() == TransferStatus.DEBITED ? dispatch(id) : debited.getStatus();
        return ReconcileOutcome.valueOf(after.name());
    }

    /**
     * Asks the rail about a transfer SENT for a while (#58): its callback may have been lost, or the
     * status job not reached it. Paid completes it, failed reverses it; a rail that does not know it,
     * reports another rail id, or has no result after {@code flagAfter} gets it flagged for an admin.
     */
    public ReconcileOutcome reconcileSent(UUID id, Duration flagAfter, Instant now) {
        Transfer transfer = get(id);
        if (transfer.getStatus() != TransferStatus.SENT || transfer.isFlagged()
                || transfer.getType() == TransferType.WALLET) {
            return ReconcileOutcome.SKIPPED;
        }
        RailAnswer answer;
        try {
            answer = askRail(transfer);
        } catch (RailUnavailableException e) {
            log.warn("Stuck transfer {} stays SENT, its rail gave no clear answer: {}", id, e.getMessage());
            return ReconcileOutcome.WAITING;
        }
        String ours = transfer.getRailReference();
        return switch (answer.action(Duration.between(transfer.getUpdatedAt(), now), flagAfter, ours)) {
            case COMPLETE -> {
                Transfer completed = update(id, t -> {
                    if (t.getStatus() == TransferStatus.SENT) {
                        t.completeOnRail(answer.railReference());
                    }
                });
                log.info("Stuck transfer {} completed on reconciliation", id);
                yield ReconcileOutcome.valueOf(completed.getStatus().name());
            }
            case REVERSE -> {
                try {
                    Transfer reversed = reverse(transfer, answer.reason() == null ? "RAIL_FAILED" : answer.reason());
                    yield ReconcileOutcome.valueOf(reversed.getStatus().name());
                } catch (AccountServiceUnavailableException | PostingNotSentException e) {
                    log.warn("Stuck transfer {} failed on its rail; reversal not posted yet: {}", id, e.getMessage());
                    yield ReconcileOutcome.WAITING;
                }
            }
            case FLAG -> {
                String reason = answer.flagReason(ours);
                update(id, t -> {
                    if (!t.getStatus().isTerminal()) {
                        t.flag(reason, now);
                    }
                });
                log.error("Transfer {} flagged for an admin: {} (SENT since {}, rail says {})", id, reason,
                        transfer.getUpdatedAt(), answer.result());
                yield ReconcileOutcome.FLAGGED;
            }
            case WAIT -> ReconcileOutcome.WAITING;
        };
    }

    private RailAnswer askRail(Transfer transfer) {
        return switch (transfer.getType()) {
            case MOMO -> momo.status(transfer.getId()).map(d -> new RailAnswer(switch (d.status()) {
                case "SUCCESSFUL" -> RailAnswer.Result.PAID;
                case "FAILED" -> RailAnswer.Result.FAILED;
                default -> RailAnswer.Result.PROCESSING;
            }, d.financialTransactionId() == null ? null : d.financialTransactionId().toString(), d.reason()))
                    .orElse(RailAnswer.UNKNOWN);
            case BANK -> ghipss.status(transfer.getId()).map(b -> new RailAnswer(
                    b.settled() ? RailAnswer.Result.PAID : b.rejected() ? RailAnswer.Result.FAILED
                            : RailAnswer.Result.PROCESSING,
                    b.sessionId() == null ? null : b.sessionId().toString(), b.reason()))
                    .orElse(RailAnswer.UNKNOWN);
            case WALLET -> throw new IllegalStateException("A wallet transfer has no rail");
        };
    }

    /** Applies a MoMo callback. Safe to repeat: a finished transfer is never changed again. */
    public CallbackOutcome momoCallback(MomoCallback callback) {
        Optional<Transfer> found = parse(callback.reference()).flatMap(transfers::findById)
                .filter(t -> t.getType() == TransferType.MOMO);
        if (found.isEmpty() || !"DISBURSEMENT".equals(callback.kind())) {
            log.warn("MoMo callback for unknown reference {} ({})", callback.reference(), callback.kind());
            return CallbackOutcome.UNKNOWN;
        }
        Transfer transfer = found.get();
        String railReference = String.valueOf(callback.financialTransactionId());
        if (transfer.getRailReference() != null && !transfer.getRailReference().equals(railReference)
                || callback.amount() == null || new BigDecimal(callback.amount()).compareTo(transfer.getAmount()) != 0) {
            log.error("MoMo callback for transfer {} does not match it (rail reference {}, amount {})",
                    transfer.getId(), railReference, callback.amount());
            return CallbackOutcome.CONFLICT;
        }
        if (transfer.getStatus().isTerminal()) {
            boolean agrees = callback.paid() ? transfer.getStatus() == TransferStatus.COMPLETED
                    : !callback.failed() || transfer.getStatus() == TransferStatus.REVERSED;
            if (!agrees) {
                log.error("MoMo says {} for transfer {}, already {}: an admin must look at it", callback.status(),
                        transfer.getId(), transfer.getStatus());
                return CallbackOutcome.CONFLICT;
            }
            log.info("Duplicate MoMo callback for transfer {} ignored", transfer.getId());
            return CallbackOutcome.DUPLICATE;
        }
        if (transfer.getStatus() == TransferStatus.PENDING) {
            log.error("MoMo callback for transfer {} before its debit was confirmed", transfer.getId());
            return CallbackOutcome.CONFLICT;
        }
        if (callback.paid()) {
            Transfer completed = update(transfer.getId(), t -> {
                if (!t.getStatus().isTerminal()) {
                    t.completeOnRail(railReference);
                }
            });
            log.info("Transfer {} paid out by MoMo: {}", completed.getId(), completed.getStatus());
            return CallbackOutcome.APPLIED;
        }
        if (callback.failed()) {
            try {
                reverse(transfer, callback.reason() == null ? "MOMO_FAILED" : callback.reason());
                return CallbackOutcome.APPLIED;
            } catch (AccountServiceUnavailableException | PostingNotSentException e) {
                log.warn("Transfer {} failed at MoMo but its reversal is not posted yet: {}", transfer.getId(),
                        e.getMessage());
                return CallbackOutcome.RETRY_LATER;
            }
        }
        return CallbackOutcome.IGNORED;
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

    /** Stores the PENDING transfer (with its key, if any) and runs {@code steps}, or replays the key's transfer. */
    private Result create(@Nullable IdempotentRequest key, Transfer candidate,
                          java.util.function.UnaryOperator<Transfer> steps) {
        if (key == null) {
            return new Result(steps.apply(transfers.save(candidate)), false);
        }
        Optional<Transfer> created = createWithKey(key, candidate);
        if (created.isEmpty()) {
            Transfer earlier = replay(key).orElseThrow(() -> new KeyInProgressException(null));
            return new Result(earlier, true);
        }
        return new Result(steps.apply(created.get()), false);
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

    /**
     * Posts the debit from the source wallet to {@code credit}. Returns the transfer still PENDING
     * when it was posted, or saved as FAILED when it was refused.
     */
    private Transfer debit(Transfer transfer, UUID credit) {
        try {
            accounts.post(PostingRequest.transfer(transfer.getId(), transfer.getSourceAccountId(), credit,
                    transfer.getAmount()));
            return transfer;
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
    }

    private Transfer sendToMomo(Transfer transfer) {
        try {
            MomoClient.Disbursement accepted = momo.disburse(transfer.getId(), transfer.getDestination(),
                    transfer.getAmount(), transfer.getNarration());
            String railReference = String.valueOf(accepted.financialTransactionId());
            // The callback may already have finished it: only a DEBITED transfer becomes SENT here.
            Transfer sent = update(transfer.getId(), t -> {
                if (t.getStatus() == TransferStatus.DEBITED) {
                    t.sentToRail(railReference);
                }
            });
            log.info("Transfer {} sent to MoMo as {}", sent.getId(), railReference);
            return sent;
        } catch (RailRejectedException e) {
            log.info("MoMo refused transfer {}: {}", transfer.getId(), e.reason());
            try {
                return reverse(transfer, e.reason());
            } catch (AccountServiceUnavailableException | PostingNotSentException notPosted) {
                log.warn("Transfer {} stays DEBITED until its reversal can be posted: {}", transfer.getId(),
                        notPosted.getMessage());
                return transfer;
            }
        } catch (RailUnavailableException e) {
            log.warn("Transfer {} stays DEBITED, MoMo gave no clear answer: {}", transfer.getId(), e.getMessage());
            return transfer;
        }
    }

    private Transfer sendToGhipss(Transfer transfer) {
        String[] account = transfer.bankAccount();
        try {
            GhipssClient.BankTransfer accepted = ghipss.send(transfer.getId(), account[0], account[1],
                    transfer.getAmount(), transfer.getNarration());
            String railReference = String.valueOf(accepted.sessionId());
            Transfer sent = update(transfer.getId(), t -> {
                if (t.getStatus() == TransferStatus.DEBITED) {
                    t.sentToRail(railReference);
                }
            });
            log.info("Transfer {} sent to GhIPSS as {}", sent.getId(), railReference);
            return sent;
        } catch (RailRejectedException e) {
            log.info("GhIPSS refused transfer {}: {}", transfer.getId(), e.reason());
            try {
                return reverse(transfer, e.reason());
            } catch (AccountServiceUnavailableException | PostingNotSentException notPosted) {
                log.warn("Transfer {} stays DEBITED until its reversal can be posted: {}", transfer.getId(),
                        notPosted.getMessage());
                return transfer;
            }
        } catch (RailUnavailableException e) {
            log.warn("Transfer {} stays DEBITED, GhIPSS gave no clear answer: {}", transfer.getId(), e.getMessage());
            return transfer;
        }
    }

    private UUID clearingFor(Transfer transfer) {
        return switch (transfer.getType()) {
            case MOMO -> momoProperties.clearingAccount();
            case BANK -> ghipssProperties.clearingAccount();
            case WALLET -> throw new IllegalStateException("A wallet transfer has no clearing account");
        };
    }

    /** Credits the wallet back from clearing (once per transfer, at the ledger), then marks it REVERSED. */
    private Transfer reverse(Transfer transfer, String reason) {
        try {
            accounts.post(PostingRequest.reversal(transfer.getId(), clearingFor(transfer),
                    transfer.getSourceAccountId(), transfer.getAmount()));
        } catch (PostingRejectedException e) {
            throw new IllegalStateException("account-service refused the reversal of transfer " + transfer.getId()
                    + ": " + e.code(), e);
        }
        Transfer reversed = update(transfer.getId(), t -> {
            if (!t.getStatus().isTerminal()) {
                t.reverse(reason);
            }
        });
        log.info("Transfer {} reversed: {}", reversed.getId(), reason);
        return reversed;
    }

    /** Reads, changes and saves a transfer in one transaction; retried when another writer got there first. */
    private Transfer update(UUID id, Consumer<Transfer> change) {
        for (int attempt = 1; ; attempt++) {
            try {
                return transaction.execute(status -> {
                    Transfer transfer = get(id);
                    change.accept(transfer);
                    return transfers.saveAndFlush(transfer);
                });
            } catch (OptimisticLockingFailureException e) {
                if (attempt == 3) {
                    throw e;
                }
            }
        }
    }

    private static Optional<UUID> parse(String reference) {
        try {
            return Optional.of(UUID.fromString(reference));
        } catch (IllegalArgumentException | NullPointerException e) {
            return Optional.empty();
        }
    }
}
