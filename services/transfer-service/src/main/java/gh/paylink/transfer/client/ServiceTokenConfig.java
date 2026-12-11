package gh.paylink.transfer.client;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;

/**
 * transfer-service's own token for account-service (Client Credentials, ADR 003). Tokens are kept
 * in memory and fetched again 60 seconds before they expire (the provider's default clock skew).
 * This manager works outside HTTP requests too, unlike Spring Security's default one.
 */
@Configuration(proxyBeanMethods = false)
public class ServiceTokenConfig {

    /** The registration under {@code spring.security.oauth2.client.registration}. */
    public static final String REGISTRATION = "account-service";

    @Bean
    OAuth2AuthorizedClientManager serviceTokenManager(ClientRegistrationRepository registrations,
                                                      OAuth2AuthorizedClientService tokens) {
        AuthorizedClientServiceOAuth2AuthorizedClientManager manager =
                new AuthorizedClientServiceOAuth2AuthorizedClientManager(registrations, tokens);
        manager.setAuthorizedClientProvider(OAuth2AuthorizedClientProviderBuilder.builder()
                .clientCredentials()
                .build());
        return manager;
    }
}
