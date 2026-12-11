package gh.paylink.transfer.client;

import gh.paylink.common.ErrorCode;
import java.net.http.HttpClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** Calls account-service over REST. No retries yet: Resilience4j arrives in Phase 3. */
@Component
public class AccountClient {

    private static final Logger log = LoggerFactory.getLogger(AccountClient.class);

    private final RestClient rest;

    /** Takes Boot's builder, so shared customizers apply (the correlation-ID interceptor). */
    public AccountClient(AccountServiceProperties properties, RestClient.Builder builder) {
        HttpClient http = HttpClient.newBuilder().connectTimeout(properties.connectTimeout()).build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(properties.readTimeout());
        this.rest = builder
                .baseUrl(properties.url().toString())
                .requestFactory(factory)
                .build();
    }

    /** Problem fields we rely on; unknown properties are ignored. */
    record RemoteProblem(String code, String detail) {
    }

    /**
     * Posts a debit and credit.
     *
     * @throws PostingRejectedException when account-service refuses it (4xx); nothing moved
     * @throws AccountServiceUnavailableException when there is no clear answer; it may have moved
     */
    public PostingResponse post(PostingRequest request) {
        try {
            return rest.post()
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
