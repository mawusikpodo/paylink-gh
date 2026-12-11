package gh.paylink.onboarding.web;

import gh.paylink.common.ErrorCode;
import gh.paylink.common.PayLinkException;
import gh.paylink.onboarding.service.KycService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.io.IOException;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/onboarding")
@Tag(name = "KYC (customer)", description = "Needs the customer's token; the sign-up is found by its subject")
public class KycController {

    private final KycService kyc;

    public KycController(KycService kyc) {
        this.kyc = kyc;
    }

    @PostMapping(path = "/kyc", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Submit KYC details for review",
            description = "Allowed after the phone is verified, or again after a rejection. The customer must be 18 or "
                    + "older; the selfie must be a JPEG or PNG of at most 2 MB. A Ghana Card already used by another "
                    + "customer gives 409 IDENTITY_ALREADY_REGISTERED.")
    public MyOnboarding submit(@Valid @ModelAttribute KycForm form, Authentication caller) throws IOException {
        return MyOnboarding.from(kyc.submit(customer(caller), form.ghanaCardNumber(), form.dateOfBirth(),
                form.selfie().getBytes()));
    }

    @GetMapping("/me")
    @Operation(summary = "Where my onboarding is",
            description = "The status, a rejection reason, and the wallet id once an ADMIN approves.")
    public MyOnboarding mine(Authentication caller) {
        return MyOnboarding.from(kyc.mine(customer(caller)));
    }

    private static UUID customer(Authentication caller) {
        try {
            return UUID.fromString(caller.getName());
        } catch (IllegalArgumentException e) {
            throw new PayLinkException(ErrorCode.SIGNUP_NOT_FOUND, "No sign-up for this login.");
        }
    }
}
