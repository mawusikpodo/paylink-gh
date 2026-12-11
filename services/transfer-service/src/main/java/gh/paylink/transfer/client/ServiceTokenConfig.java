package gh.paylink.transfer.client;

import gh.paylink.common.security.ServiceTokens;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.web.client.RestClient;

/** transfer-service's own token for account-service (Client Credentials, ADR 003); see {@link ServiceTokens}. */
@Configuration(proxyBeanMethods = false)
public class ServiceTokenConfig {

    /** The registration under {@code spring.security.oauth2.client.registration}. */
    public static final String REGISTRATION = "account-service";

    @Bean
    OAuth2AuthorizedClientManager serviceTokenManager(ClientRegistrationRepository registrations,
                                                      OAuth2AuthorizedClientService tokens,
                                                      RestClient.Builder builder) {
        return ServiceTokens.manager(registrations, tokens, builder);
    }
}
