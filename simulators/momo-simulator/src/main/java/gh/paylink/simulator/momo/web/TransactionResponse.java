package gh.paylink.simulator.momo.web;

import gh.paylink.simulator.momo.payment.Kind;
import gh.paylink.simulator.momo.payment.Status;
import gh.paylink.simulator.momo.payment.Transaction;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record TransactionResponse(UUID financialTransactionId, String reference, Kind kind, String msisdn,
                                  BigDecimal amount, String currency, String note, Status status, String reason,
                                  Instant createdAt, Instant settledAt) {

    static TransactionResponse of(Transaction t) {
        return new TransactionResponse(t.id(), t.reference(), t.kind(), t.msisdn(), t.amount(), t.currency(),
                t.note(), t.status(), t.reason(), t.createdAt(), t.settledAt());
    }
}
