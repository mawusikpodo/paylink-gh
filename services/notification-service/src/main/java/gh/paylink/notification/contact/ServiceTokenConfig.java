package gh.paylink.notification.contact;

import gh.paylink.common.security.ServiceTokens;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.web.client.RestClient;

/** notification-service's own token for account-service; see {@link ServiceTokens}. Works on Kafka listener threads. */
@Configuration(proxyBeanMethods = false)
public class ServiceTokenConfig {

    @Bean
    OAuth2AuthorizedClientManager serviceTokenManager(ClientRegistrationRepository registrations,
                                                      OAuth2AuthorizedClientService tokens,
                                                      RestClient.Builder builder) {
        return ServiceTokens.manager(registrations, tokens, builder);
    }
}
