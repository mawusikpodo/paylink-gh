package gh.paylink.transfer.web;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.UUID;

/** A wallet-to-wallet transfer. Bank and MoMo destinations arrive in Phase 3. */
public record CreateTransferRequest(
        @NotNull UUID sourceAccountId,

        @NotNull UUID destinationAccountId,

        @Schema(example = "150.00")
        @NotNull @DecimalMin("0.01") @Digits(integer = 17, fraction = 2)
        BigDecimal amount,

        @Schema(example = "Rent for December")
        @Size(max = 100)
        String narration) {

    @Schema(hidden = true)
    @AssertTrue(message = "source and destination accounts must differ")
    public boolean isDifferentAccounts() {
        return sourceAccountId == null || !sourceAccountId.equals(destinationAccountId);
    }
}
