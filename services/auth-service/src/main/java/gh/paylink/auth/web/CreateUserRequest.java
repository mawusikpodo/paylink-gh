package gh.paylink.auth.web;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** A customer login, created by onboarding-service once the phone number is confirmed. */
public record CreateUserRequest(
        @Schema(example = "+233241234567")
        @NotBlank @Pattern(regexp = "\\+233[0-9]{9}", message = "must be a Ghana number in the form +233XXXXXXXXX")
        String phoneNumber,

        @Schema(description = "8 to 72 characters; stored only as a BCrypt hash", format = "password")
        @NotBlank @Size(min = 8, max = 72)
        String password) {

    @Override
    public String toString() {
        return "CreateUserRequest[phoneNumber=***, password=***]";
    }
}
