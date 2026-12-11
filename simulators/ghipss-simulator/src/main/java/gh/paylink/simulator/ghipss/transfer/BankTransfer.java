package gh.paylink.simulator.ghipss.transfer;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** A transfer to a bank account, as stored. {@code id} is the rail's own session id. */
public record BankTransfer(UUID id, String clientId, String reference, String bankCode, String accountNumber,
                           BigDecimal amount, String currency, String narration, TransferStatus status, String reason,
                           Instant createdAt, Instant settleAt, Instant settledAt) {

    /** Whether a request with the same reference asks for the same thing. */
    public boolean sameRequestAs(BankTransfer other) {
        return bankCode.equals(other.bankCode)
                && accountNumber.equals(other.accountNumber)
                && amount.compareTo(other.amount) == 0
                && currency.equals(other.currency);
    }
}
