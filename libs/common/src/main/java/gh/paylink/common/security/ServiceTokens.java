package gh.paylink.common.security;

import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.endpoint.RestClientClientCredentialsTokenResponseClient;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.client.OAuth2ClientHttpRequestInterceptor;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.web.client.RestClient;

/**
 * A service's own token for calls to another service (Client Credentials, ADR 003):
 *
 * <pre>{@code
 * @Bean OAuth2AuthorizedClientManager serviceTokenManager(ClientRegistrationRepository r, OAuth2AuthorizedClientService t,
 *                                                         RestClient.Builder b) {
 *     return ServiceTokens.manager(r, t, b);
 * }
 * RestClient accounts = builder.requestInterceptor(ServiceTokens.interceptor(manager, tokens, "account-service", "transfer-service")).build();
 * }</pre>
 *
 * Tokens are kept in memory under one fixed principal (never per customer) and fetched again a
 * minute before they expire; a 401 from the called service drops the cached one. The token request
 * is built from Boot's {@link RestClient.Builder}, so it carries the correlation ID and the
 * configured timeouts, which Spring Security's default client would not.
 */
public final class ServiceTokens {

    private ServiceTokens() {
    }

    /** Works outside HTTP requests too (scheduled jobs), unlike Spring Security's default manager. */
    public static OAuth2AuthorizedClientManager manager(ClientRegistrationRepository registrations,
                                                        OAuth2AuthorizedClientService tokens,
                                                        RestClient.Builder builder) {
        AuthorizedClientServiceOAuth2AuthorizedClientManager manager =
                new AuthorizedClientServiceOAuth2AuthorizedClientManager(registrations, tokens);
        manager.setAuthorizedClientProvider(OAuth2AuthorizedClientProviderBuilder.builder()
                .clientCredentials(clientCredentials -> clientCredentials.accessTokenResponseClient(tokenClient(builder)))
                .build());
        return manager;
    }

    /** Adds the token of registration {@code registrationId} to every request, cached for {@code serviceName}. */
    public static ClientHttpRequestInterceptor interceptor(OAuth2AuthorizedClientManager manager,
                                                           OAuth2AuthorizedClientService tokens,
                                                           String registrationId, String serviceName) {
        Authentication service = new AnonymousAuthenticationToken(serviceName, serviceName,
                AuthorityUtils.createAuthorityList("ROLE_SERVICE"));
        OAuth2ClientHttpRequestInterceptor interceptor = new OAuth2ClientHttpRequestInterceptor(manager);
        interceptor.setClientRegistrationIdResolver(request -> registrationId);
        interceptor.setPrincipalResolver(request -> service);
        interceptor.setAuthorizationFailureHandler(OAuth2ClientHttpRequestInterceptor.authorizationFailureHandler(tokens));
        return interceptor;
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
