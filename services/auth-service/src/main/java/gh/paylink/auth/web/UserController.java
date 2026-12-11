package gh.paylink.auth.web;

import gh.paylink.auth.users.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Service-to-service API. The gateway does not route {@code /internal/**}. */
@RestController
@RequestMapping("/internal/users")
@Tag(name = "Users (internal)", description = "Called by onboarding-service; not exposed through the gateway")
@SecurityRequirement(name = OpenApiConfig.SERVICE_TOKEN)
public class UserController {

    private final UserService users;

    public UserController(UserService users) {
        this.users = users;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create a customer login",
            description = "Needs a service token with scope users.write. The phone number becomes the username; "
                    + "a taken number returns 409 USER_ALREADY_EXISTS.")
    public UserResponse create(@Valid @RequestBody CreateUserRequest request) {
        return UserResponse.from(users.createCustomer(request.phoneNumber(), request.password()));
    }
}
