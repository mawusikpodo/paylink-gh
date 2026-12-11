package gh.paylink.transfer.client;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.endpoint.RestClientClientCredentialsTokenResponseClient;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.web.client.RestClient;

/**
 * transfer-service's own token for account-service (Client Credentials, ADR 003). Tokens are kept
 * in memory and fetched again 60 seconds before they expire (the provider's default clock skew).
 * This manager works outside HTTP requests too, unlike Spring Security's default one. The token
 * request is built from Boot's {@link RestClient.Builder}, so it carries the correlation ID and the
 * configured timeouts; Spring Security's default client would have neither.
 */
@Configuration(proxyBeanMethods = false)
public class ServiceTokenConfig {

    /** The registration under {@code spring.security.oauth2.client.registration}. */
    public static final String REGISTRATION = "account-service";

    @Bean
    OAuth2AuthorizedClientManager serviceTokenManager(ClientRegistrationRepository registrations,
                                                      OAuth2AuthorizedClientService tokens,
                                                      RestClient.Builder builder) {
        AuthorizedClientServiceOAuth2AuthorizedClientManager manager =
                new AuthorizedClientServiceOAuth2AuthorizedClientManager(registrations, tokens);
        manager.setAuthorizedClientProvider(OAuth2AuthorizedClientProviderBuilder.builder()
                .clientCredentials(clientCredentials -> clientCredentials.accessTokenResponseClient(tokenClient(builder)))
                .build());
        return manager;
    }

    /** The same client Spring Security builds by default, but from Boot's builder. */
    static RestClientClientCredentialsTokenResponseClient tokenClient(RestClient.Builder builder) {
        RestClientClientCredentialsTokenResponseClient client = new RestClientClientCredentialsTokenResponseClient();
        client.setRestClient(builder.clone()
                .configureMessageConverters(converters -> converters
                        .addCustomConverter(new FormHttpMessageConverter())
                        .addCustomConverter(new OAuth2AccessTokenResponseHttpMessageConverter()))
                .defaultStatusHandler(new OAuth2ErrorResponseErrorHandler())
                .build());
        return client;
    }
}
