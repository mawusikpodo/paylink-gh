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

/** Opens the customer's wallet in account-service with onboarding-service's own token (scope {@code accounts.write}). */
@Component
public class AccountClient {

    /** The registration under {@code spring.security.oauth2.client.registration}. */
    public static final String REGISTRATION = "account-service";

    record OpenedAccount(UUID id) {
    }

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(AccountClient.class);

    private final RestClient rest;

    public AccountClient(OnboardingProperties properties, RestClient.Builder builder,
                         OAuth2AuthorizedClientManager serviceTokenManager, OAuth2AuthorizedClientService serviceTokens) {
        this.rest = builder.clone()
                .baseUrl(properties.accountService().url().toString())
                .requestInterceptor(ServiceTokens.interceptor(serviceTokenManager, serviceTokens,
                        REGISTRATION, "onboarding-service"))
                .build();
    }

    /**
     * @return the new wallet's id
     * @throws PayLinkException {@code CUSTOMER_ALREADY_EXISTS} if account-service has this customer,
     *                          {@code SERVICE_UNAVAILABLE} if it gives no clear answer
     */
    public UUID openWallet(String fullName, String phoneNumber, UUID authUserId) {
        try {
            return rest.post().uri("/accounts")
                    .body(Map.of("fullName", fullName, "phoneNumber", phoneNumber, "authUserId", authUserId))
                    .exchange((request, response) -> {
                        int status = response.getStatusCode().value();
                        if (status == 201) {
                            return response.bodyTo(OpenedAccount.class).id();
                        }
                        if (status == 409) {
                            throw new PayLinkException(ErrorCode.CUSTOMER_ALREADY_EXISTS,
                                    "account-service already has this customer. Check before approving again.");
                        }
                        log.warn("account-service answered {} when opening a wallet for login {}", status, authUserId);
                        throw new PayLinkException(ErrorCode.SERVICE_UNAVAILABLE,
                                "The wallet could not be opened. The sign-up is still waiting; approve it again.");
                    });
        } catch (OAuth2AuthorizationException | RestClientException e) {
            // The exception's class and message only: they name no customer data.
            log.warn("Could not reach account-service to open a wallet for login {}: {}", authUserId, e.toString());
            throw new PayLinkException(ErrorCode.SERVICE_UNAVAILABLE,
                    "The wallet could not be opened. The sign-up is still waiting; approve it again.");
        }
    }
}
