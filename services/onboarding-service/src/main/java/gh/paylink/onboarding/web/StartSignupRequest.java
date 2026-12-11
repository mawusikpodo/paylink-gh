package gh.paylink.onboarding.web;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record StartSignupRequest(
        @Schema(example = "Ama Mensah", description = "2 to 100 letters, spaces, apostrophes, dots or hyphens")
        @NotBlank @Pattern(regexp = "[\\p{L} .'-]{2,100}", message = "must be 2 to 100 letters, spaces, . ' or -")
        String fullName,

        @Schema(example = "+233241234567")
        @NotBlank @Pattern(regexp = "\\+233[0-9]{9}", message = "must be a Ghana number in the form +233XXXXXXXXX")
        String phoneNumber) {

    /** Personal data stays out of logs and error messages. */
    @Override
    public String toString() {
        return "StartSignupRequest[fullName=***, phoneNumber=***]";
    }
}
