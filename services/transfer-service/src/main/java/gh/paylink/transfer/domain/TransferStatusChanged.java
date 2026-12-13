package gh.paylink.transfer.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * A transfer moved to {@code status}; {@code previousStatus} is null when it was created. Recorded by
 * {@link Transfer} and turned into an outbox row in the same transaction (#56). {@code destinationAccountId}
 * is the recipient's wallet for a WALLET transfer and null otherwise (#57): a phone number or bank account
 * stays in transfer-service.
 */
public record TransferStatusChanged(
        UUID eventId,
        UUID transferId,
        TransferType type,
        TransferStatus status,
        @Nullable TransferStatus previousStatus,
        UUID sourceAccountId,
        @Nullable UUID destinationAccountId,
        BigDecimal amount,
        String currency,
        Instant occurredAt) {

    public static final String EVENT_TYPE = "TransferStatusChanged";
}
