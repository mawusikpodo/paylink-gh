package gh.paylink.simulator.momo.callback;

import gh.paylink.simulator.momo.payment.Transaction;
import java.time.Instant;
import java.util.UUID;

/**
 * The body of a callback. {@code amount} is a decimal string, so no receiver reads it as a double.
 */
public record CallbackPayload(String reference, String kind, String status, String reason,
                              UUID financialTransactionId, String amount, String currency, Instant settledAt) {

    static CallbackPayload of(Transaction transaction) {
        return new CallbackPayload(transaction.reference(), transaction.kind().name(), transaction.status().name(),
                transaction.reason(), transaction.id(), transaction.amount().toPlainString(), transaction.currency(),
                transaction.settledAt());
    }
}
