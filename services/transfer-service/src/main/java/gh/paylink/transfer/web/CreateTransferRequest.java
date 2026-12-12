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
 * {@code destinationPhone}) or to a bank account ({@code type} BANK, with {@code destinationBankCode}
 * and {@code destinationAccountNumber}).
 */
public record CreateTransferRequest(
        @Schema(description = "WALLET (the default), MOMO or BANK", example = "WALLET",
                allowableValues = {"WALLET", "MOMO", "BANK"})
        TransferType type,

        @NotNull UUID sourceAccountId,

        @Schema(description = "The receiving wallet, for WALLET")
        UUID destinationAccountId,

        @Schema(description = "The receiving MoMo number, for MOMO: +233 or 0 followed by nine digits",
                example = "+233241234567")
        @Pattern(regexp = "(\\+233|0)[0-9]{9}", message = "must be a Ghana number such as +233241234567 or 0241234567")
        String destinationPhone,

        @Schema(description = "The receiving bank's code, for BANK", example = "300302")
        @Pattern(regexp = "[0-9]{6}", message = "must be a 6-digit bank code")
        String destinationBankCode,

        @Schema(description = "The receiving account at that bank, for BANK", example = "2020000000014")
        @Pattern(regexp = "[0-9]{10,16}", message = "must be 10 to 16 digits")
        String destinationAccountNumber,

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
    @AssertTrue(message = "give destinationAccountId for WALLET, destinationPhone for MOMO, or "
            + "destinationBankCode and destinationAccountNumber for BANK, and nothing else")
    public boolean isDestinationGiven() {
        boolean wallet = destinationAccountId != null;
        boolean momo = destinationPhone != null;
        boolean bank = destinationBankCode != null || destinationAccountNumber != null;
        return switch (effectiveType()) {
            case WALLET -> wallet && !momo && !bank;
            case MOMO -> momo && !wallet && !bank;
            case BANK -> destinationBankCode != null && destinationAccountNumber != null && !wallet && !momo;
        };
    }
}
