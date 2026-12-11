package gh.paylink.onboarding.web;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RejectRequest(
        @Schema(example = "The selfie does not match the Ghana Card photo. Please take a new one in good light.",
                description = "Shown to the customer")
        @NotBlank @Size(max = 500)
        String reason) {
}
