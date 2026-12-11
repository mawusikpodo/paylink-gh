package gh.paylink.account.web;

import gh.paylink.account.domain.PostingType;
import gh.paylink.account.service.PostingResult;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record PostingResponse(
        UUID transferId,
        PostingType postingType,
        UUID debitAccountId,
        UUID creditAccountId,
        BigDecimal amount,
        Instant postedAt,
        boolean replayed) {

    static PostingResponse from(PostingResult result) {
        return new PostingResponse(result.transferId(), result.postingType(), result.debitAccountId(),
                result.creditAccountId(), result.amount(), result.postedAt(), result.replayed());
    }
}
