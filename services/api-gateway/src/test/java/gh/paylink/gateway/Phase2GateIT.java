package gh.paylink.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import gh.paylink.common.correlation.CorrelationId;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The Phase 2 gate (#30): one transfer sent through the gateway, then the same correlation ID is
 * found in the JSON logs of the gateway, transfer-service and account-service. The services run
 * from their jars in containers with their real logging setup; the gateway runs here, so its
 * console output is captured.
 */
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "server.address=127.0.0.1")
class Phase2GateIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @LocalServerPort
    private int port;

    @DynamicPropertySource
    static void services(DynamicPropertyRegistry registry) {
        registry.add("ACCOUNT_SERVICE_URL", () -> Services.url(Services.ACCOUNT_SERVICE));
        registry.add("TRANSFER_SERVICE_URL", () -> Services.url(Services.TRANSFER_SERVICE));
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri",
                () -> Services.url(Services.AUTH_SERVICE) + "/oauth2/jwks");
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> Services.ISSUER);
        registry.add("REDIS_URL", () -> "redis://" + Services.REDIS.getHost() + ":" + Services.REDIS.getMappedPort(6379));
    }

    @Test
    void theCallersIdFollowsOneTransferThroughEveryService(CapturedOutput output) throws Exception {
        String id = "gate-" + UUID.randomUUID();

        String transferId = sendTransfer(id);

        assertTraced(id, transferId, output);
    }

    @Test
    void withoutAnIdTheGatewayCreatesOneAndItTravelsTheSameWay(CapturedOutput output) throws Exception {
        UUID login = UUID.randomUUID();
        HttpResponse<String> sent = transfer(login, Services.wallet(login, "20.00"), null);
        assertThat(sent.statusCode()).isEqualTo(201);
        String id = sent.headers().firstValue(CorrelationId.HEADER).orElseThrow();
        assertThat(UUID.fromString(id)).as("created by the gateway").isNotNull();

        assertTraced(id, transferId(sent), output);
    }

    private String sendTransfer(String id) throws Exception {
        UUID login = UUID.randomUUID();
        HttpResponse<String> sent = transfer(login, Services.wallet(login, "50.00"), id);
        assertThat(sent.statusCode()).as(sent.body()).isEqualTo(201);
        assertThat(sent.headers().allValues(CorrelationId.HEADER)).containsExactly(id);
        return transferId(sent);
    }

    /** Every log line carrying the ID is valid JSON, and each of the three services wrote at least one. */
    private void assertTraced(String id, String transferId, CapturedOutput output) throws InterruptedException {
        List<JsonNode> gateway = eventually(() -> linesWith(id, output.getOut()));
        List<JsonNode> transfers = eventually(() -> linesWith(id, Services.TRANSFER_SERVICE.getLogs()));
        List<JsonNode> accounts = eventually(() -> linesWith(id, Services.ACCOUNT_SERVICE.getLogs()));

        assertThat(gateway).as("gateway: the request line")
                .anySatisfy(line -> {
                    assertThat(line.path("logger_name").asString()).isEqualTo(RequestLogFilter.class.getName());
                    assertThat(line.path("method").asString()).isEqualTo("POST");
                    assertThat(line.path("path").asString()).isEqualTo("/api/v1/transfers");
                    assertThat(line.path("status").asInt()).isEqualTo(201);
                });
        assertThat(transfers).as("transfer-service: the transfer completed")
                .anySatisfy(line -> assertThat(line.path("message").asString()).contains(transferId, "completed"));
        assertThat(accounts).as("account-service: the posting applied")
                .anySatisfy(line -> assertThat(line.path("message").asString()).contains(transferId, "applied"));
    }

    /** JSON log lines whose correlationId is exactly {@code id}; any other line is skipped. */
    private static List<JsonNode> linesWith(String id, String log) {
        return log.lines()
                .filter(line -> line.startsWith("{") && line.contains(id))
                .map(JSON::readTree)
                .filter(node -> id.equals(node.path(CorrelationId.MDC_KEY).asString()))
                .toList();
    }

    /** Container logs reach Docker a little late. */
    private static List<JsonNode> eventually(Supplier<List<JsonNode>> lines) throws InterruptedException {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
        List<JsonNode> found = lines.get();
        while (found.isEmpty() && Instant.now().isBefore(deadline)) {
            Thread.sleep(200);
            found = lines.get();
        }
        return found;
    }

    private HttpResponse<String> transfer(UUID login, UUID wallet, String correlationId) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/transfers"))
                .header("Authorization", "Bearer " + Services.TOKENS.customer(login))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""
                        {"sourceAccountId": "%s", "destinationAccountId": "%s", "amount": 12.50}"""
                        .formatted(wallet, Services.wallet(UUID.randomUUID(), "0"))));
        if (correlationId != null) {
            request.header(CorrelationId.HEADER, correlationId);
        }
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String transferId(HttpResponse<String> sent) {
        return sent.headers().firstValue("Location").orElseThrow().replaceAll(".*/", "");
    }
}
