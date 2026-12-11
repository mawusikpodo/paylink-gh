package gh.paylink.onboarding.client;

import gh.paylink.common.security.ServiceTokens;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.web.client.RestClient;

/** onboarding-service's own tokens for auth-service and account-service; see {@link ServiceTokens}. */
@Configuration(proxyBeanMethods = false)
public class ServiceTokenConfig {

    @Bean
    OAuth2AuthorizedClientManager serviceTokenManager(ClientRegistrationRepository registrations,
                                                      OAuth2AuthorizedClientService tokens,
                                                      RestClient.Builder builder) {
        return ServiceTokens.manager(registrations, tokens, builder);
    }
}
