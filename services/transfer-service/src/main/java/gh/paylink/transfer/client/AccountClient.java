package gh.paylink.transfer.client;

import gh.paylink.common.ErrorCode;
import java.io.IOException;
import java.net.http.HttpClient;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpRequest;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.web.client.OAuth2ClientHttpRequestInterceptor;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Calls account-service over REST with two identities (Phase 2 design note, hops 5 and 7):
 * postings carry transfer-service's own Client Credentials token; ownership checks relay the
 * customer's token, so account-service applies its own owner rule. No retries yet: Resilience4j
 * arrives in Phase 3.
 */
@Component
public class AccountClient {

    private static final Logger log = LoggerFactory.getLogger(AccountClient.class);

    /** Service tokens are cached per this principal, never per customer. */
    private static final Authentication SERVICE = new AnonymousAuthenticationToken(
            "transfer-service", "transfer-service", AuthorityUtils.createAuthorityList("ROLE_SERVICE"));

    private final RestClient asService;
    private final RestClient asCaller;

    /** Takes Boot's builder, so shared customizers apply (the correlation-ID interceptor). */
    public AccountClient(AccountServiceProperties properties, RestClient.Builder builder,
                         OAuth2AuthorizedClientManager serviceTokenManager, OAuth2AuthorizedClientService serviceTokens) {
        HttpClient http = HttpClient.newBuilder().connectTimeout(properties.connectTimeout()).build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(properties.readTimeout());
        RestClient.Builder base = builder
                .baseUrl(properties.url().toString())
                .requestFactory(factory);

        OAuth2ClientHttpRequestInterceptor serviceToken = new OAuth2ClientHttpRequestInterceptor(serviceTokenManager);
        serviceToken.setClientRegistrationIdResolver(request -> ServiceTokenConfig.REGISTRATION);
        serviceToken.setPrincipalResolver(request -> SERVICE);
        // A 401 from account-service drops the cached token, so the next call fetches a fresh one.
        serviceToken.setAuthorizationFailureHandler(
                OAuth2ClientHttpRequestInterceptor.authorizationFailureHandler(serviceTokens));
        this.asService = base.clone().requestInterceptor(serviceToken).build();
        this.asCaller = base.clone().requestInterceptor(AccountClient::relayCallerToken).build();
    }

    /**
     * Whether the caller may read this account, asked as the caller. account-service answers 403 for
     * someone else's account and for one that does not exist.
     *
     * @throws AccountServiceUnavailableException when account-service gives no clear answer
     */
    public boolean callerCanRead(UUID accountId) {
        try {
            HttpStatusCode status = asCaller.get().uri("/accounts/{id}", accountId)
                    .exchange((request, response) -> response.getStatusCode());
            if (status.is2xxSuccessful()) {
                return true;
            }
            if (status.value() == 403 || status.value() == 404) {
                return false;
            }
            throw new AccountServiceUnavailableException("account-service answered " + status + " to an access check", null);
        } catch (ResourceAccessException e) {
            throw new AccountServiceUnavailableException("account-service did not answer: " + e.getMessage(), e);
        }
    }

    private static ClientHttpResponse relayCallerToken(HttpRequest request, byte[] body,
                                                       ClientHttpRequestExecution execution) throws IOException {
        if (SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken caller) {
            request.getHeaders().setBearerAuth(caller.getToken().getTokenValue());
        }
        return execution.execute(request, body);
    }

    /** Problem fields we rely on; unknown properties are ignored. */
    record RemoteProblem(String code, String detail) {
    }

    /**
     * Posts a debit and credit.
     *
     * @throws PostingRejectedException when account-service refuses it (4xx); nothing moved
     * @throws AccountServiceUnavailableException when there is no clear answer; it may have moved
     * @throws PostingNotSentException when no token could be had, so nothing was sent
     */
    public PostingResponse post(PostingRequest request) {
        try {
            return asService.post()
                    .uri("/internal/postings")
                    .body(request)
                    .exchange((req, response) -> {
                        HttpStatusCode status = response.getStatusCode();
                        if (status.is2xxSuccessful()) {
                            return response.bodyTo(PostingResponse.class);
                        }
                        if (status.is4xxClientError()) {
                            RemoteProblem problem = response.bodyTo(RemoteProblem.class);
                            throw new PostingRejectedException(toCode(problem), problem == null ? null : problem.detail());
                        }
                        throw new AccountServiceUnavailableException("account-service answered " + status, null);
                    });
        } catch (OAuth2AuthorizationException e) {
            throw new PostingNotSentException("No service token from auth-service: " + e.getError().getErrorCode(), e);
        } catch (ResourceAccessException e) {
            throw new AccountServiceUnavailableException("account-service did not answer: " + e.getMessage(), e);
        } catch (RestClientException e) {
            throw new AccountServiceUnavailableException("account-service sent an unreadable answer", e);
        }
    }

    private static ErrorCode toCode(RemoteProblem problem) {
        if (problem != null && problem.code() != null) {
            try {
                return ErrorCode.valueOf(problem.code());
            } catch (IllegalArgumentException e) {
                log.warn("account-service returned an unknown error code {}", problem.code());
            }
        }
        return ErrorCode.INTERNAL_ERROR;
    }
}
