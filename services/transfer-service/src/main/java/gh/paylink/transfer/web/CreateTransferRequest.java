package gh.paylink.transfer.web;

import gh.paylink.transfer.domain.TransferType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.UUID;

/**
 * A transfer from one of the caller's wallets: to another wallet ({@code type} WALLET, the default,
 * with {@code destinationAccountId}) or to a MoMo number ({@code type} MOMO, with
 * {@code destinationPhone}). Bank transfers arrive with #54.
 */
public record CreateTransferRequest(
        @Schema(description = "WALLET (the default) or MOMO", example = "WALLET", allowableValues = {"WALLET", "MOMO"})
        TransferType type,

        @NotNull UUID sourceAccountId,

        @Schema(description = "The receiving wallet, for WALLET")
        UUID destinationAccountId,

        @Schema(description = "The receiving MoMo number, for MOMO: +233 or 0 followed by nine digits",
                example = "+233241234567")
        @Pattern(regexp = "(\\+233|0)[0-9]{9}", message = "must be a Ghana number such as +233241234567 or 0241234567")
        String destinationPhone,

        @Schema(example = "150.00")
        @NotNull @DecimalMin("0.01") @Digits(integer = 17, fraction = 2)
        BigDecimal amount,

        @Schema(example = "Rent for December")
        @Size(max = 100)
        String narration) {

    public TransferType effectiveType() {
        return type == null ? TransferType.WALLET : type;
    }

    /** The MoMo number in {@code +233} form. */
    public String msisdn() {
        return destinationPhone.startsWith("0") ? "+233" + destinationPhone.substring(1) : destinationPhone;
    }

    @Schema(hidden = true)
    @AssertTrue(message = "source and destination accounts must differ")
    public boolean isDifferentAccounts() {
        return sourceAccountId == null || !sourceAccountId.equals(destinationAccountId);
    }

    @Schema(hidden = true)
    @AssertTrue(message = "give destinationAccountId for WALLET or destinationPhone for MOMO, not both")
    public boolean isDestinationGiven() {
        return switch (effectiveType()) {
            case WALLET -> destinationAccountId != null && destinationPhone == null;
            case MOMO -> destinationPhone != null && destinationAccountId == null;
            case BANK -> false;
        };
    }
}
