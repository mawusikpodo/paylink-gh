package gh.paylink.simulator.ghipss.web;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

/**
 * A transfer to a bank account.
 *
 * @param reference the client's own id for it; repeating a reference never moves money twice
 */
public record TransferRequest(
        @Schema(example = "5d2f8c1e-0b7a-4c4e-9a51-2c0e8d4b7f10")
        @NotNull @Pattern(regexp = "[A-Za-z0-9-]{1,64}", message = "must be 1 to 64 letters, digits or hyphens")
        String reference,
        @Schema(example = "300302")
        @NotNull @Pattern(regexp = "[0-9]{6}", message = "must be a 6-digit bank code")
        String bankCode,
        @Schema(example = "2020000000014")
        @NotNull @Pattern(regexp = "[0-9]{10,16}", message = "must be 10 to 16 digits")
        String accountNumber,
        @Schema(example = "150.00")
        @NotNull @DecimalMin("0.01") @Digits(integer = 17, fraction = 2)
        BigDecimal amount,
        @Schema(example = "GHS")
        @NotNull @Pattern(regexp = "GHS", message = "must be GHS")
        String currency,
        @Schema(example = "School fees")
        @Size(max = 100)
        String narration) {
}
