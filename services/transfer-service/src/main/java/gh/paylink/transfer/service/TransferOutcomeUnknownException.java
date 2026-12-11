package gh.paylink.transfer.service;

import java.util.UUID;

/** The debit may or may not have happened; the transfer stays PENDING until it is settled. */
public class TransferOutcomeUnknownException extends RuntimeException {

    private final UUID transferId;

    public TransferOutcomeUnknownException(UUID transferId, Throwable cause) {
        super("Transfer " + transferId + " is pending: account-service did not confirm the posting", cause);
        this.transferId = transferId;
    }

    public UUID transferId() {
        return transferId;
    }
}
