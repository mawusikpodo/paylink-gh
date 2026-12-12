package gh.paylink.transfer.web;

import gh.paylink.common.ErrorCode;
import gh.paylink.transfer.domain.Transfer;
import gh.paylink.transfer.domain.TransferStatus;
import gh.paylink.transfer.domain.TransferType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record TransferResponse(
        UUID id,
        UUID sourceAccountId,
        String destination,
        TransferType type,
        BigDecimal amount,
        String currency,
        TransferStatus status,
        ErrorCode failureReason,
        String narration,
        String railReference,
        String railReason,
        Instant createdAt,
        Instant updatedAt) {

    static TransferResponse from(Transfer t) {
        return new TransferResponse(t.getId(), t.getSourceAccountId(), t.getDestination(), t.getType(),
                t.getAmount(), t.getCurrency(), t.getStatus(), t.getFailureReason(), t.getNarration(),
                t.getRailReference(), t.getRailReason(), t.getCreatedAt(), t.getUpdatedAt());
    }
}
