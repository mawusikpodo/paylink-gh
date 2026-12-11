package gh.paylink.onboarding.web;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Past;
import jakarta.validation.constraints.Pattern;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.multipart.MultipartFile;

/** The customer's KYC details, sent as multipart/form-data. Age and selfie content are checked by the service. */
public record KycForm(
        @Schema(example = "GHA-123456789-0")
        @NotBlank @Pattern(regexp = "GHA-[0-9]{9}-[0-9]", message = "must be a Ghana Card number like GHA-123456789-0")
        String ghanaCardNumber,

        @Schema(example = "1994-03-21", description = "The customer must be 18 or older")
        @NotNull @Past @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
        LocalDate dateOfBirth,

        @Schema(description = "JPEG or PNG, at most 2 MB", type = "string", format = "binary")
        @NotNull
        MultipartFile selfie) {

    @Override
    public String toString() {
        return "KycForm[ghanaCardNumber=***, dateOfBirth=***, selfie=***]";
    }
}
