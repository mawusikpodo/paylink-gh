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
import java.math.BigDecimal;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Runs a transfer through its state machine. The remote call to account-service happens outside
 * any database transaction: the PENDING row is committed first, so a crash or timeout always
 * leaves a record to settle later. See docs/design/phase1-ledger-and-transfers.md.
 */
@Service
public class TransferService {

    private static final Logger log = LoggerFactory.getLogger(TransferService.class);

    private final TransferRepository transfers;
    private final AccountClient accounts;

    public TransferService(TransferRepository transfers, AccountClient accounts) {
        this.transfers = transfers;
        this.accounts = accounts;
    }

    /**
     * Moves money between two wallets. Returns the transfer as COMPLETED or FAILED.
     *
     * @throws TransferOutcomeUnknownException when account-service gave no clear answer
     */
    public Transfer walletToWallet(UUID source, UUID destination, BigDecimal amount, String narration) {
        Transfer transfer = transfers.save(Transfer.walletToWallet(source, destination, amount, narration));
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
