package gh.paylink.onboarding.web;

import gh.paylink.onboarding.service.SignupService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/onboarding/signups")
@Tag(name = "Sign-up", description = "Open to callers without a token: the customer has no login yet")
public class SignupController {

    private final SignupService signups;

    public SignupController(SignupService signups) {
        this.signups = signups;
    }

    @PostMapping
    @SecurityRequirements
    @Operation(summary = "Start a sign-up and send a 6-digit code to the phone",
            description = "The code is valid for 5 minutes. A number gets at most one code a minute and 5 a day "
                    + "(429 RATE_LIMITED with Retry-After). The answer does not say whether the number already "
                    + "has a login.")
    public ResponseEntity<SignupStarted> start(@Valid @RequestBody StartSignupRequest request) {
        SignupStarted body = SignupStarted.from(signups.start(request.fullName(), request.phoneNumber()));
        return ResponseEntity.accepted()
                .location(URI.create("/onboarding/signups/" + body.signupId()))
                .body(body);
    }

    @PostMapping("/{id}/verify")
    @SecurityRequirements
    @Operation(summary = "Check the code and create the login",
            description = "Wrong code: 422 OTP_INVALID with attemptsLeft. The 5th wrong code locks the sign-up "
                    + "(423 OTP_LOCKED). After 5 minutes: 410 OTP_EXPIRED. A number that already has a login: "
                    + "409 CUSTOMER_ALREADY_EXISTS. If auth-service is down (503), try again with the same code.")
    public ResponseEntity<SignupVerified> verify(@PathVariable UUID id, @Valid @RequestBody VerifySignupRequest request) {
        return ResponseEntity.status(201).body(SignupVerified.from(signups.verify(id, request.code(), request.password())));
    }
}
