package gh.paylink.account.web;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;

public record OpenAccountRequest(
        @Schema(example = "Ama Mensah")
        @NotBlank @Size(max = 120)
        String fullName,

        @Schema(example = "+233241234567", description = "Ghana number in international format")
        @NotBlank @Pattern(regexp = "^\\+233[0-9]{9}$", message = "must be a Ghana number like +233241234567")
        String phoneNumber,

        @Schema(description = "The customer's user id in auth-service (the sub of their tokens)")
        @NotNull
        UUID authUserId) {
}
