package gh.paylink.onboarding.web;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record VerifySignupRequest(
        @Schema(example = "042917", description = "The 6-digit code sent to the phone")
        @NotBlank @Pattern(regexp = "[0-9]{6}", message = "must be 6 digits")
        String code,

        @Schema(description = "The new login's password, 8 to 72 characters; passed to auth-service and never stored here",
                format = "password")
        @NotBlank @Size(min = 8, max = 72)
        String password) {

    @Override
    public String toString() {
        return "VerifySignupRequest[code=***, password=***]";
    }
}
