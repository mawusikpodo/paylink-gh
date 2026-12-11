package gh.paylink.simulator.momo.web;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

/**
 * A collection (money from {@code msisdn}) or a disbursement (money to it).
 *
 * @param reference the client's own id for it; repeating a reference never moves money twice
 */
public record PaymentRequest(
        @Schema(example = "5d2f8c1e-0b7a-4c4e-9a51-2c0e8d4b7f10")
        @NotNull @Pattern(regexp = "[A-Za-z0-9-]{1,64}", message = "must be 1 to 64 letters, digits or hyphens")
        String reference,
        @Schema(example = "+233241234567")
        @NotNull @Pattern(regexp = "\\+233[0-9]{9}", message = "must be a Ghana number such as +233241234567")
        String msisdn,
        @Schema(example = "150.00")
        @NotNull @DecimalMin("0.01") @Digits(integer = 17, fraction = 2)
        BigDecimal amount,
        @Schema(example = "GHS")
        @NotNull @Pattern(regexp = "GHS", message = "must be GHS")
        String currency,
        @Schema(example = "PayLink transfer")
        @Size(max = 100)
        String note) {
}
