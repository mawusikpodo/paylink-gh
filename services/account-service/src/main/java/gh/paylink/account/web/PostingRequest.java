package gh.paylink.account.web;

import gh.paylink.account.domain.PostingType;
import gh.paylink.account.service.PostingCommand;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.util.UUID;

public record PostingRequest(
        @Schema(description = "The transfer this posting belongs to; with postingType it is the idempotency key")
        @NotNull UUID transferId,

        @Schema(description = "Defaults to TRANSFER")
        PostingType postingType,

        @NotNull UUID debitAccountId,

        @NotNull UUID creditAccountId,

        @Schema(example = "150.00")
        @NotNull @DecimalMin("0.01") @Digits(integer = 17, fraction = 2)
        BigDecimal amount) {

    @Schema(hidden = true)
    @AssertTrue(message = "debit and credit accounts must differ")
    public boolean isDifferentAccounts() {
        return debitAccountId == null || !debitAccountId.equals(creditAccountId);
    }

    PostingCommand toCommand() {
        return new PostingCommand(transferId, postingType, debitAccountId, creditAccountId, amount);
    }
}
