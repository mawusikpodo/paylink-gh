package gh.paylink.transfer.idempotency;

import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Another request with the same key has not finished: either it still holds the key (no transfer id
 * yet), or its transfer is still PENDING. The client should retry shortly or read the transfer.
 */
public class KeyInProgressException extends RuntimeException {

    private final @Nullable UUID transferId;

    public KeyInProgressException(@Nullable UUID transferId) {
        super(transferId == null ? "Another request holds this idempotency key"
                : "Transfer " + transferId + " for this idempotency key is still pending");
        this.transferId = transferId;
    }

    public @Nullable UUID transferId() {
        return transferId;
    }
}
