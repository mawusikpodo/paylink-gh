package gh.paylink.transfer.client;

import java.math.BigDecimal;
import java.util.UUID;

/** Body of account-service's {@code POST /internal/postings}. */
public record PostingRequest(
        UUID transferId,
        String postingType,
        UUID debitAccountId,
        UUID creditAccountId,
        BigDecimal amount) {

    /** Undoes the TRANSFER posting of {@code transferId}: {@code debit} and {@code credit} swapped back. */
    public static PostingRequest reversal(UUID transferId, UUID debit, UUID credit, BigDecimal amount) {
        return new PostingRequest(transferId, "REVERSAL", debit, credit, amount);
    }

    public static PostingRequest transfer(UUID transferId, UUID debit, UUID credit, BigDecimal amount) {
        return new PostingRequest(transferId, "TRANSFER", debit, credit, amount);
    }
}
