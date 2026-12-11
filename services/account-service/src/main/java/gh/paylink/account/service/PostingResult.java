package gh.paylink.account.service;

import gh.paylink.account.domain.PostingType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * The outcome of a posting. {@code replayed} is true when the same posting already existed and
 * nothing new was written.
 */
public record PostingResult(
        UUID transferId,
        PostingType postingType,
        UUID debitAccountId,
        UUID creditAccountId,
        BigDecimal amount,
        Instant postedAt,
        boolean replayed) {
}
