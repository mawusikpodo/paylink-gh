package gh.paylink.simulator.ghipss.web;

import gh.paylink.simulator.ghipss.transfer.BankTransfer;
import gh.paylink.simulator.ghipss.transfer.TransferStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record TransferResponse(UUID sessionId, String reference, String bankCode, String accountNumber,
                               BigDecimal amount, String currency, String narration, TransferStatus status,
                               String reason, Instant createdAt, Instant settledAt) {

    static TransferResponse of(BankTransfer t) {
        return new TransferResponse(t.id(), t.reference(), t.bankCode(), t.accountNumber(), t.amount(), t.currency(),
                t.narration(), t.status(), t.reason(), t.createdAt(), t.settledAt());
    }
}
