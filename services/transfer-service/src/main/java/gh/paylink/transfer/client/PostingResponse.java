package gh.paylink.transfer.client;

import java.time.Instant;
import java.util.UUID;

/** The fields transfer-service reads from account-service's posting response. */
public record PostingResponse(UUID transferId, Instant postedAt, boolean replayed) {
}
