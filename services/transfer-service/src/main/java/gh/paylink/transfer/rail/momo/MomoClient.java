package gh.paylink.transfer.rail.momo;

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
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Pays out to MoMo numbers through momo-simulator, with transfer-service's own token for the scope
 * {@code momo} (fetched and refreshed by the shared token manager). The transfer id is the reference,
 * so sending again never pays twice.
 */
@Component
public class MomoClient {

    /** The registration under {@code spring.security.oauth2.client.registration}. */
    public static final String REGISTRATION = "momo";

    record DisbursementRequest(String reference, String msisdn, BigDecimal amount, String currency, String note) {
    }

    /** The fields of momo-simulator's answer we use. */
    public record Disbursement(UUID financialTransactionId, String reference, String status, String reason) {
    }

    record RemoteProblem(String code, String detail) {
    }

    private final RestClient http;
    private final RailGuard guard;

    public MomoClient(MomoProperties properties, RestClient.Builder builder, RailGuards guards,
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
     * Asks the rail to pay out. 202 (new) and 200 (the reference was sent before) both mean accepted.
     *
     * @throws RailRejectedException    when the rail refuses it (4xx)
     * @throws RailUnavailableException when there is no clear answer
     */
    public Disbursement disburse(UUID transferId, String msisdn, BigDecimal amount, String note) {
        return guard.call(() -> send(transferId, msisdn, amount, note));
    }

    /**
     * The rail's record of the payout with this reference, or empty when the rail does not know it
     * (#58: a lost callback is found this way).
     *
     * @throws RailUnavailableException when there is no clear answer
     */
    public Optional<Disbursement> status(UUID transferId) {
        return guard.call(() -> {
            try {
                return http.get()
                        .uri("/disbursements/{reference}", transferId)
                        .exchange((request, response) -> {
                            HttpStatusCode status = response.getStatusCode();
                            if (status.is2xxSuccessful()) {
                                Disbursement found = response.bodyTo(Disbursement.class);
                                // #79: no status, or another payout, is no answer about this one.
                                if (found == null || found.status() == null || !ours(transferId, found.reference())) {
                                    throw new RailUnavailableException("momo-simulator answered " + status
                                            + " to a status query without this payout's status", null, true);
                                }
                                return Optional.of(found);
                            }
                            if (status.value() == 404) {
                                return Optional.<Disbursement>empty();
                            }
                            throw new RailUnavailableException("momo-simulator answered " + status + " to a status query",
                                    null, status.is5xxServerError());
                        });
            } catch (OAuth2AuthorizationException e) {
                throw new RailUnavailableException("No token for momo-simulator: " + e.getError().getErrorCode(), e,
                        false);
            } catch (RestClientException e) {
                throw new RailUnavailableException("momo-simulator did not answer: " + e.getMessage(), e);
            }
        });
    }

    private Disbursement send(UUID transferId, String msisdn, BigDecimal amount, String note) {
        try {
            return http.post()
                    .uri("/disbursements")
                    .body(new DisbursementRequest(transferId.toString(), msisdn, amount, "GHS", note))
                    .exchange((request, response) -> {
                        HttpStatusCode status = response.getStatusCode();
                        if (status.is2xxSuccessful()) {
                            Disbursement accepted = response.bodyTo(Disbursement.class);
                            // #79: without its id the callback can't be matched to the payout, and another
                            // reference is another payout. Neither says this one was taken: send it again.
                            if (accepted == null || accepted.financialTransactionId() == null
                                    || !transferId.toString().equals(accepted.reference())) {
                                throw new RailUnavailableException("momo-simulator answered " + status
                                        + " without this payout's id and reference", null, true);
                            }
                            return accepted;
                        }
                        if (status.is4xxClientError() && status.value() != 401 && status.value() != 403) {
                            RemoteProblem problem = problem(response);
                            throw new RailRejectedException(problem == null || problem.code() == null
                                    ? "MOMO_REFUSED" : problem.code(), problem == null ? null : problem.detail());
                        }
                        // 401/403 is our credentials, not the payout; 5xx is the rail. Neither is a refusal,
                        // and only 5xx may pass if tried again.
                        throw new RailUnavailableException("momo-simulator answered " + status, null,
                                status.is5xxServerError());
                    });
        } catch (OAuth2AuthorizationException e) {
            throw new RailUnavailableException("No token for momo-simulator: " + e.getError().getErrorCode(), e, false);
        } catch (RestClientException e) {
            throw new RailUnavailableException("momo-simulator did not answer: " + e.getMessage(), e);
        }
    }

    /** A refusal's problem document, or null when its body can't be read: a 4xx refuses either way (#79). */
    private static @Nullable RemoteProblem problem(RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse response) {
        try {
            return response.bodyTo(RemoteProblem.class);
        } catch (RestClientException e) {
            return null;
        }
    }

    private static boolean ours(UUID transferId, @Nullable String reference) {
        return reference == null || transferId.toString().equals(reference);
    }
}
