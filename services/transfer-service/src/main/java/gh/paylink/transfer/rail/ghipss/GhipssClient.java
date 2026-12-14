package gh.paylink.transfer.rail.ghipss;

import gh.paylink.common.security.ServiceTokens;
import gh.paylink.transfer.rail.RailGuard;
import gh.paylink.transfer.rail.RailGuards;
import gh.paylink.transfer.rail.RailRejectedException;
import gh.paylink.transfer.rail.RailUnavailableException;
import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Name enquiry and transfers through ghipss-simulator, with transfer-service's own token for the
 * scope {@code ghipss}. The transfer id is the reference, so sending again never pays twice.
 */
@Component
public class GhipssClient {

    /** The registration under {@code spring.security.oauth2.client.registration}. */
    public static final String REGISTRATION = "ghipss";

    /** A name enquiry's answer. */
    public record BankAccount(String bankCode, String bankName, String accountNumber, String accountName,
                              String status) {
    }

    record TransferRequest(String reference, String bankCode, String accountNumber, BigDecimal amount,
                           String currency, String narration) {
    }

    /** The fields of ghipss-simulator's transfer we use. */
    public record BankTransfer(UUID sessionId, String reference, String status, String reason) {

        public boolean settled() {
            return "SETTLED".equals(status);
        }

        public boolean rejected() {
            return "REJECTED".equals(status);
        }
    }

    record RemoteProblem(String code, String detail) {
    }

    private final RestClient http;
    private final RailGuard guard;

    public GhipssClient(GhipssProperties properties, RestClient.Builder builder, RailGuards guards,
                        OAuth2AuthorizedClientManager serviceTokenManager, OAuth2AuthorizedClientService serviceTokens) {
        this.guard = guards.get(REGISTRATION);
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(properties.connectTimeout()).build());
        factory.setReadTimeout(properties.readTimeout());
        this.http = builder.clone()
                .baseUrl(properties.url().toString())
                .requestFactory(factory)
                .requestInterceptor(ServiceTokens.interceptor(serviceTokenManager, serviceTokens, REGISTRATION,
                        "transfer-service"))
                .build();
    }

    /**
     * Who holds an account; empty when the bank has no such account.
     *
     * @throws RailUnavailableException when there is no clear answer
     */
    public Optional<BankAccount> nameEnquiry(String bankCode, String accountNumber) {
        return call(() -> http.get()
                .uri("/accounts/{bank}/{number}", bankCode, accountNumber)
                .exchange((request, response) -> {
                    HttpStatusCode status = response.getStatusCode();
                    if (status.is2xxSuccessful()) {
                        return Optional.ofNullable(response.bodyTo(BankAccount.class));
                    }
                    if (status.value() == 404) {
                        return Optional.<BankAccount>empty();
                    }
                    throw new RailUnavailableException("ghipss-simulator answered " + status + " to a name enquiry", null,
                            status.is5xxServerError());
                }));
    }

    /**
     * Sends a transfer. 202 (new) and 200 (the reference was sent before) both mean accepted.
     *
     * @throws RailRejectedException    when the rail refuses it (unknown or closed account, 4xx)
     * @throws RailUnavailableException when there is no clear answer
     */
    public BankTransfer send(UUID transferId, String bankCode, String accountNumber, BigDecimal amount,
                             String narration) {
        return call(() -> http.post()
                .uri("/transfers")
                .body(new TransferRequest(transferId.toString(), bankCode, accountNumber, amount, "GHS", narration))
                .exchange((request, response) -> {
                    HttpStatusCode status = response.getStatusCode();
                    if (status.is2xxSuccessful()) {
                        BankTransfer accepted = response.bodyTo(BankTransfer.class);
                        // #79: without its session id, or under another reference, it is no answer about this one.
                        if (accepted == null || accepted.sessionId() == null
                                || !transferId.toString().equals(accepted.reference())) {
                            throw new RailUnavailableException("ghipss-simulator answered " + status
                                    + " without this transfer's session id and reference", null, true);
                        }
                        return accepted;
                    }
                    if (status.is4xxClientError() && status.value() != 401 && status.value() != 403) {
                        RemoteProblem problem = problem(response);
                        throw new RailRejectedException(problem == null || problem.code() == null
                                ? "GHIPSS_REFUSED" : problem.code(), problem == null ? null : problem.detail());
                    }
                    throw new RailUnavailableException("ghipss-simulator answered " + status, null,
                            status.is5xxServerError());
                }));
    }

    /**
     * The rail's view of a transfer; empty when it has none under that reference.
     *
     * @throws RailUnavailableException when there is no clear answer
     */
    public Optional<BankTransfer> status(UUID transferId) {
        return call(() -> http.get()
                .uri("/transfers/{reference}", transferId)
                .exchange((request, response) -> {
                    HttpStatusCode status = response.getStatusCode();
                    if (status.is2xxSuccessful()) {
                        BankTransfer found = response.bodyTo(BankTransfer.class);
                        if (found == null || found.status() == null
                                || found.reference() != null && !transferId.toString().equals(found.reference())) {
                            throw new RailUnavailableException("ghipss-simulator answered " + status
                                    + " to a status query without this transfer's status", null, true);
                        }
                        return Optional.of(found);
                    }
                    if (status.value() == 404) {
                        return Optional.<BankTransfer>empty();
                    }
                    throw new RailUnavailableException("ghipss-simulator answered " + status + " to a status query", null,
                            status.is5xxServerError());
                }));
    }

    /** Every call goes through the rail's guard (#55); a retried call is the same request. */
    private <T> T call(java.util.function.Supplier<T> request) {
        return guard.call(() -> {
            try {
                return request.get();
            } catch (OAuth2AuthorizationException e) {
                throw new RailUnavailableException("No token for ghipss-simulator: " + e.getError().getErrorCode(), e,
                        false);
            } catch (RestClientException e) {
                throw new RailUnavailableException("ghipss-simulator did not answer: " + e.getMessage(), e);
            }
        });
    }

    /** A refusal's problem document, or null when its body can't be read: a 4xx refuses either way (#79). */
    private static @Nullable RemoteProblem problem(RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse response) {
        try {
            return response.bodyTo(RemoteProblem.class);
        } catch (RestClientException e) {
            return null;
        }
    }
}
