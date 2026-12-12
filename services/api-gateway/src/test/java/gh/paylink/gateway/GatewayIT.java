package gh.paylink.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import gh.paylink.common.correlation.CorrelationId;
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

/**
 * #25 end to end: the gateway in this JVM, the services behind it in containers. Requests go over
 * real HTTP with the JDK client, which sends paths exactly as written.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1",
        "paylink.gateway.cors.allowed-origins=https://app.paylink.test"})
class GatewayIT {

    private static final String WEB_ORIGIN = "https://app.paylink.test";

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

    @Test
    void aCustomerSendsMoneyAndReadsItBackThroughTheGateway() throws Exception {
        UUID login = UUID.randomUUID();
        String customer = Services.TOKENS.customer(login);
        UUID wallet = Services.wallet(login, "100.00");
        UUID kofi = Services.wallet(UUID.randomUUID(), "0");

        HttpResponse<String> balance = send(get("/api/v1/accounts/" + wallet + "/balance", customer));
        assertThat(balance.statusCode()).isEqualTo(200);
        assertThat(balance.body()).contains("\"availableBalance\":100.00");

        HttpResponse<String> sent = send(post("/api/v1/transfers", customer, """
                {"sourceAccountId": "%s", "destinationAccountId": "%s", "amount": 25.00}""".formatted(wallet, kofi)));
        assertThat(sent.statusCode()).as(sent.body()).isEqualTo(201);
        String location = sent.headers().firstValue("Location").orElseThrow();
        assertThat(location).as("Location points back through the gateway").startsWith("/api/v1/transfers/");

        HttpResponse<String> transfer = send(get(location, customer));
        assertThat(transfer.statusCode()).isEqualTo(200);
        assertThat(transfer.body()).contains("\"status\":\"COMPLETED\"");
        assertThat(Services.balance(kofi)).isEqualByComparingTo("25.00");
    }

    /** #52: the key reaches transfer-service and the replay marker comes back. */
    @Test
    void aRetriedTransferWithAKeyMovesMoneyOnceThroughTheGateway() throws Exception {
        UUID login = UUID.randomUUID();
        String customer = Services.TOKENS.customer(login);
        UUID wallet = Services.wallet(login, "100.00");
        UUID kofi = Services.wallet(UUID.randomUUID(), "0");
        String key = UUID.randomUUID().toString();
        String body = """
                {"sourceAccountId": "%s", "destinationAccountId": "%s", "amount": 25.00}""".formatted(wallet, kofi);

        HttpResponse<String> first = send(withKey(post("/api/v1/transfers", customer, body), key));
        HttpResponse<String> retry = send(withKey(post("/api/v1/transfers", customer, body), key));

        assertThat(first.statusCode()).as(first.body()).isEqualTo(201);
        assertThat(retry.statusCode()).as(retry.body()).isEqualTo(201);
        assertThat(retry.headers().firstValue("Idempotent-Replayed")).contains("true");
        assertThat(retry.headers().firstValue("Location")).isEqualTo(first.headers().firstValue("Location"));
        assertThat(Services.balance(kofi)).isEqualByComparingTo("25.00");
    }

    /**
     * #54: name enquiry is routed to transfer-service. No ghipss-simulator runs in these tests, so
     * transfer-service's own "rail unavailable" answer shows the request got there.
     */
    @Test
    void nameEnquiryIsRoutedToTransferService() throws Exception {
        String customer = Services.TOKENS.customer(UUID.randomUUID());

        HttpResponse<String> enquiry = send(get("/api/v1/banks/300302/accounts/2020000000014", customer));
        assertThat(enquiry.statusCode()).as(enquiry.body()).isEqualTo(503);
        assertThat(enquiry.body()).contains("\"code\":\"RAIL_UNAVAILABLE\"");
        assertThat(send(get("/api/v1/banks/300302/accounts/2020000000014", null)).statusCode()).isEqualTo(401);
    }

    @Test
    void theServicesOwnRulesStillApplyBehindTheGateway() throws Exception {
        UUID wallet = Services.wallet(UUID.randomUUID(), "10.00");

        HttpResponse<String> response = send(get("/api/v1/accounts/" + wallet, Services.TOKENS.customer(UUID.randomUUID())));

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.body()).contains("\"code\":\"FORBIDDEN\"");
    }

    @Test
    void badTokensStopAtTheGateway() throws Exception {
        String wrongKey = gh.paylink.common.security.TestTokens.generate(Services.ISSUER).customer(UUID.randomUUID());
        for (HttpRequest request : new HttpRequest[] {
                get("/api/v1/accounts/" + UUID.randomUUID(), null),
                get("/api/v1/transfers/" + UUID.randomUUID(), "not-a-jwt"),
                get("/api/v1/transfers/" + UUID.randomUUID(), wrongKey),
                get("/api/v1/transfers/" + UUID.randomUUID(), Services.TOKENS.expiredCustomer(UUID.randomUUID()))}) {
            HttpResponse<String> response = send(request);
            assertThat(response.statusCode()).as(request.uri().toString()).isEqualTo(401);
            assertThat(response.body()).contains("\"code\":\"UNAUTHENTICATED\"");
            assertThat(response.headers().firstValue("WWW-Authenticate")).get().asString().startsWith("Bearer");
        }
    }

    @Test
    void internalPathsAreNeverRouted() throws Exception {
        UUID wallet = Services.wallet(UUID.randomUUID(), "10.00");
        String serviceToken = Services.serviceToken("transfer-service", Services.TRANSFER_SERVICE_SECRET,
                "internal.postings");
        String posting = """
                {"transferId": "%s", "debitAccountId": "%s", "creditAccountId": "00000000-0000-0000-0000-000000000001", "amount": 10.00}"""
                .formatted(UUID.randomUUID(), wallet);

        for (String path : new String[] {"/internal/postings", "/api/v1/internal/postings",
                "/api/v1/accounts/internal/postings"}) {
            assertThat(send(post(path, serviceToken, posting)).statusCode()).as(path).isIn(404, 405);
        }
        for (String path : new String[] {"/api/v1/accounts/../internal/postings",
                "/api/v1/accounts/%2e%2e/internal/postings", "/api/v1/accounts/..%2Finternal%2Fpostings"}) {
            assertThat(send(post(path, serviceToken, posting)).statusCode()).as(path).isBetween(400, 404);
        }
        assertThat(Services.balance(wallet)).as("no posting got through").isEqualByComparingTo("10.00");
    }

    @Test
    void actuatorIsOnlyOnTheManagementPort() throws Exception {
        for (String path : List.of("/actuator/health", "/actuator/prometheus", "/actuator/env")) {
            assertThat(send(get(path, null)).statusCode()).as("public port " + path).isEqualTo(404);
        }
        assertThat(send(management("/actuator/health")).statusCode()).isEqualTo(200);
        assertThat(send(management("/actuator/prometheus")).statusCode()).isEqualTo(200);
        assertThat(send(management("/actuator/env")).statusCode()).isEqualTo(404);
        assertThat(send(get("/api/v1/accounts/../actuator/env", Services.TOKENS.admin(UUID.randomUUID()))).statusCode())
                .isBetween(400, 404);
    }

    @Test
    void oneCorrelationIdTravelsThroughEveryService() throws Exception {
        UUID login = UUID.randomUUID();
        UUID wallet = Services.wallet(login, "20.00");
        String id = "gw-" + UUID.randomUUID();

        HttpResponse<String> sent = send(HttpRequest.newBuilder(uri("/api/v1/transfers"))
                .header("Authorization", "Bearer " + Services.TOKENS.customer(login))
                .header("Content-Type", "application/json")
                .header(CorrelationId.HEADER, id)
                .POST(HttpRequest.BodyPublishers.ofString("""
                        {"sourceAccountId": "%s", "destinationAccountId": "%s", "amount": 1.00}"""
                        .formatted(wallet, Services.wallet(UUID.randomUUID(), "0"))))
                .build());

        assertThat(sent.statusCode()).isEqualTo(201);
        assertThat(sent.headers().firstValue(CorrelationId.HEADER)).contains(id);
        String field = "\"" + CorrelationId.MDC_KEY + "\":\"" + id + "\"";
        assertThat(Services.logLines(Services.TRANSFER_SERVICE, field)).as("transfer-service").isNotEmpty();
        assertThat(Services.logLines(Services.ACCOUNT_SERVICE, field)).as("account-service").isNotEmpty();
    }

    @Test
    void anUnsafeCorrelationIdIsReplacedBeforeItTravels() throws Exception {
        UUID login = UUID.randomUUID();
        UUID wallet = Services.wallet(login, "5.00");

        HttpResponse<String> sent = send(HttpRequest.newBuilder(uri("/api/v1/transfers"))
                .header("Authorization", "Bearer " + Services.TOKENS.customer(login))
                .header("Content-Type", "application/json")
                .header(CorrelationId.HEADER, "evil\",\"level\":\"ERROR")
                .POST(HttpRequest.BodyPublishers.ofString("""
                        {"sourceAccountId": "%s", "destinationAccountId": "%s", "amount": 1.00}"""
                        .formatted(wallet, Services.wallet(UUID.randomUUID(), "0"))))
                .build());

        assertThat(sent.statusCode()).isEqualTo(201);
        String id = sent.headers().firstValue(CorrelationId.HEADER).orElseThrow();
        assertThat(UUID.fromString(id)).as("a fresh UUID").isNotNull();
        String field = "\"" + CorrelationId.MDC_KEY + "\":\"" + id + "\"";
        assertThat(Services.logLines(Services.TRANSFER_SERVICE, field))
                .as("transfer-service got the gateway's ID, not the caller's").isNotEmpty();
        assertThat(Services.logLines(Services.ACCOUNT_SERVICE, field)).as("and passed it on").isNotEmpty();
        assertThat(sent.headers().allValues(CorrelationId.HEADER)).as("one ID on the response").hasSize(1);
    }

    @Test
    void corsAllowsOnlyTheWebApp() throws Exception {
        HttpResponse<String> allowed = send(preflight(WEB_ORIGIN));
        assertThat(allowed.statusCode()).isEqualTo(200);
        assertThat(allowed.headers().firstValue("Access-Control-Allow-Origin")).contains(WEB_ORIGIN);
        assertThat(allowed.headers().firstValue("Access-Control-Allow-Headers")).get().asString()
                .containsIgnoringCase("authorization").containsIgnoringCase("idempotency-key");

        HttpResponse<String> refused = send(preflight("https://evil.example"));
        assertThat(refused.statusCode()).isEqualTo(403);
        assertThat(refused.headers().firstValue("Access-Control-Allow-Origin")).isEmpty();
    }

    /** #27: a new customer has no token yet, so sign-up and its code check are the gateway's only open API paths. */
    @Test
    void aNewCustomerSignsUpWithoutATokenThroughTheGateway() throws Exception {
        String phone = "+2332" + String.format("%08d", java.util.concurrent.ThreadLocalRandom.current().nextInt(100_000_000));
        HttpResponse<String> started = send(anonymousPost("/api/v1/onboarding/signups",
                "{\"fullName\": \"Ama Mensah\", \"phoneNumber\": \"" + phone + "\"}"));
        assertThat(started.statusCode()).isEqualTo(202);
        String signupId = started.body().replaceAll(".*\"signupId\":\"([^\"]+)\".*", "$1");
        assertThat(started.headers().firstValue("Location")).hasValue("/api/v1/onboarding/signups/" + signupId);

        HttpResponse<String> verified = send(anonymousPost("/api/v1/onboarding/signups/" + signupId + "/verify",
                "{\"code\": \"" + Services.lastCodeFor(signupId) + "\", \"password\": \"correct-horse-battery\"}"));
        assertThat(verified.statusCode()).isEqualTo(201);
        assertThat(verified.body()).contains("\"status\":\"PHONE_VERIFIED\"");
    }

    @Test
    void everyOtherOnboardingPathNeedsAToken() throws Exception {
        assertThat(send(get("/api/v1/onboarding/signups/" + UUID.randomUUID(), null)).statusCode()).isEqualTo(401);
        assertThat(send(anonymousPost("/api/v1/onboarding/kyc", "{}")).statusCode()).isEqualTo(401);
    }

    private HttpRequest preflight(String origin) {
        return HttpRequest.newBuilder(uri("/api/v1/transfers"))
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .header("Origin", origin)
                .header("Access-Control-Request-Method", "POST")
                .header("Access-Control-Request-Headers", "authorization,content-type,idempotency-key")
                .build();
    }

    private HttpRequest get(String path, String token) {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path)).GET();
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return request.build();
    }

    private static HttpRequest withKey(HttpRequest request, String key) {
        return HttpRequest.newBuilder(request, (name, value) -> true).header("Idempotency-Key", key).build();
    }

    private HttpRequest post(String path, String token, String json) {
        return HttpRequest.newBuilder(uri(path))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .build();
    }

    private HttpRequest anonymousPost(String path, String json) {
        return HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .build();
    }

    private HttpRequest management(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + managementPort + path)).GET().build();
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
