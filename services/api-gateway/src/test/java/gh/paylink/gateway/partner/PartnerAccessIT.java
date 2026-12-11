package gh.paylink.gateway.partner;

import static org.assertj.core.api.Assertions.assertThat;

import gh.paylink.gateway.Services;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** #31 through the gateway: a partner's one endpoint, its quota, and its usage metrics. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1",
        // Small, so the test reaches it; demo-partner keeps a larger one of its own.
        "paylink.gateway.partners.default-per-minute=3",
        "paylink.gateway.partners.quotas.demo-partner=100"})
class PartnerAccessIT {

    @LocalServerPort
    private int port;

    @LocalManagementPort
    private int managementPort;

    private final HttpClient http = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void services(DynamicPropertyRegistry registry) {
        registry.add("ACCOUNT_SERVICE_URL", () -> Services.url(Services.ACCOUNT_SERVICE));
        registry.add("TRANSFER_SERVICE_URL", () -> Services.url(Services.TRANSFER_SERVICE));
        registry.add("ONBOARDING_SERVICE_URL", () -> Services.url(Services.ONBOARDING_SERVICE));
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri",
                () -> Services.url(Services.AUTH_SERVICE) + "/oauth2/jwks");
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> Services.ISSUER);
        registry.add("REDIS_URL", () -> "redis://" + Services.REDIS.getHost() + ":" + Services.REDIS.getMappedPort(6379));
    }

    /** With a real token from auth-service, as a partner would get one. */
    @Test
    void aPartnerConfirmsWhoHoldsAWallet() throws Exception {
        String partner = Services.serviceToken("demo-partner", Services.PARTNER_SECRET, "accounts.lookup");
        UUID wallet = Services.wallet(UUID.randomUUID(), "25.00");

        HttpResponse<String> response = send(get("/api/v1/accounts/" + wallet + "/holder", partner));

        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(response.body()).contains("\"accountId\":\"" + wallet + "\"").contains("\"holderName\":\"")
                .doesNotContain("phoneNumber").doesNotContain("25.00");
        assertThat(response.headers().firstValue(PartnerQuotaFilter.LIMIT_HEADER)).hasValue("100");
    }

    @Test
    void aPartnerCanReachNothingElse() throws Exception {
        String partner = Services.serviceToken("demo-partner", Services.PARTNER_SECRET, "accounts.lookup");
        UUID wallet = Services.wallet(UUID.randomUUID(), "0");
        for (HttpRequest request : List.of(
                get("/api/v1/accounts/" + wallet, partner),
                get("/api/v1/accounts/" + wallet + "/balance", partner),
                get("/api/v1/onboarding/signups", partner),
                post("/api/v1/transfers", partner, "{}"),
                post("/api/v1/onboarding/kyc", partner, "{}"))) {
            HttpResponse<String> response = send(request);
            assertThat(response.statusCode()).as(request.uri().getPath()).isEqualTo(403);
            assertThat(response.body()).contains("\"code\":\"FORBIDDEN\"");
        }
    }

    @Test
    void customersStillUseTheNameEnquiryWithoutAQuota() throws Exception {
        UUID wallet = Services.wallet(UUID.randomUUID(), "0");
        HttpResponse<String> response = send(get("/api/v1/accounts/" + wallet + "/holder",
                Services.TOKENS.customer(UUID.randomUUID())));

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue(PartnerQuotaFilter.LIMIT_HEADER)).isEmpty();
    }

    @Test
    void theQuotaStopsAPartnerAndTheMetricsShowIt() throws Exception {
        String client = "partner-" + UUID.randomUUID();
        String partner = Services.TOKENS.partner(client);
        UUID wallet = Services.wallet(UUID.randomUUID(), "0");

        for (int remaining = 2; remaining >= 0; remaining--) {
            HttpResponse<String> ok = send(get("/api/v1/accounts/" + wallet + "/holder", partner));
            assertThat(ok.statusCode()).isEqualTo(200);
            assertThat(ok.headers().firstValue(PartnerQuotaFilter.REMAINING_HEADER)).hasValue(String.valueOf(remaining));
        }
        HttpResponse<String> refused = send(get("/api/v1/accounts/" + wallet + "/holder", partner));
        assertThat(refused.statusCode()).isEqualTo(429);
        assertThat(refused.body()).contains("\"code\":\"RATE_LIMITED\"");
        assertThat(refused.headers().firstValue("Retry-After")).isPresent();

        String metrics = send(HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + managementPort + "/actuator/prometheus")).GET().build()).body();
        assertThat(metrics)
                .contains("paylink_partner_requests_seconds_count{client=\"" + client + "\",outcome=\"allowed\",status=\"200\"} 3")
                .contains("paylink_partner_requests_seconds_count{client=\"" + client + "\",outcome=\"quota_exceeded\",status=\"429\"} 1");
    }

    private HttpRequest get(String path, String token) {
        return HttpRequest.newBuilder(uri(path)).header("Authorization", "Bearer " + token).GET().build();
    }

    private HttpRequest post(String path, String token, String json) {
        return HttpRequest.newBuilder(uri(path)).header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json)).build();
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
