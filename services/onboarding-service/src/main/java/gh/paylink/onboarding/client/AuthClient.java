package gh.paylink.onboarding.client;

import gh.paylink.common.ErrorCode;
import gh.paylink.common.PayLinkException;
import gh.paylink.common.security.ServiceTokens;
import gh.paylink.onboarding.config.OnboardingProperties;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** Creates customer logins in auth-service with onboarding-service's own token (scope {@code users.write}). */
@Component
public class AuthClient {

    /** The registration under {@code spring.security.oauth2.client.registration}. */
    public static final String REGISTRATION = "auth-service";

    record CreatedUser(UUID id) {
    }

    private final RestClient rest;

    public AuthClient(OnboardingProperties properties, RestClient.Builder builder,
                      OAuth2AuthorizedClientManager serviceTokenManager, OAuth2AuthorizedClientService serviceTokens) {
        this.rest = builder.clone()
                .baseUrl(properties.authService().url().toString())
                .requestInterceptor(ServiceTokens.interceptor(serviceTokenManager, serviceTokens,
                        REGISTRATION, "onboarding-service"))
                .build();
    }

    /**
     * @return the new login's id: the {@code sub} of the customer's tokens
     * @throws PayLinkException {@code CUSTOMER_ALREADY_EXISTS} if the number has a login,
     *                          {@code SERVICE_UNAVAILABLE} if auth-service gives no clear answer
     */
    public UUID createCustomer(String phoneNumber, String password) {
        try {
            return rest.post().uri("/internal/users")
                    .body(Map.of("phoneNumber", phoneNumber, "password", password))
                    .exchange((request, response) -> {
                        if (response.getStatusCode().value() == 201 || response.getStatusCode().value() == 200) {
                            return response.bodyTo(CreatedUser.class).id();
                        }
                        if (response.getStatusCode().value() == 409) {
                            throw new PayLinkException(ErrorCode.CUSTOMER_ALREADY_EXISTS,
                                    "This phone number already has a PayLink login. Log in instead.");
                        }
                        throw new PayLinkException(ErrorCode.SERVICE_UNAVAILABLE,
                                "The login could not be created. Try again with the same code.");
                    });
        } catch (OAuth2AuthorizationException | RestClientException e) {
            throw new PayLinkException(ErrorCode.SERVICE_UNAVAILABLE,
                    "The login could not be created. Try again with the same code.");
        }
    }
}
