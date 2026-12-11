package gh.paylink.simulator.momo.payment;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** One collection or disbursement, as stored. {@code id} is the operator's financial transaction id. */
public record Transaction(
        UUID id,
        String clientId,
        Kind kind,
        String reference,
        String msisdn,
        BigDecimal amount,
        String currency,
        String note,
        Status status,
        String reason,
        Instant createdAt,
        Instant settleAt,
        Instant settledAt,
        CallbackStatus callbackStatus,
        int callbackAttempts,
        Instant nextCallbackAt,
        boolean duplicateCallback,
        int callbacksSent) {

    /** Whether a request with the same reference asks for the same thing. */
    public boolean sameRequestAs(Transaction other) {
        return kind == other.kind
                && msisdn.equals(other.msisdn)
                && amount.compareTo(other.amount) == 0
                && currency.equals(other.currency);
    }

    /** "+233241234567" → "+23324***4567", for logs. */
    public String maskedMsisdn() {
        return msisdn.length() < 9 ? "***" : msisdn.substring(0, 6) + "***" + msisdn.substring(msisdn.length() - 4);
    }
}
