package gh.paylink.account.kong;

import static org.assertj.core.api.Assertions.assertThat;

import gh.paylink.account.TestSecurityConfiguration;
import gh.paylink.account.TestcontainersConfiguration;
import gh.paylink.account.service.AccountService;
import gh.paylink.common.security.PayLinkAuthorities;
import gh.paylink.common.security.TestTokens;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.testcontainers.Testcontainers;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

/**
 * The Kong route of #33, as {@code deploy/docker-compose.yml} runs it: Kong 3.9 (open source,
 * DB-less) with Redis, in front of this account-service. Kong's config is rendered by the real
 * {@code deploy/scripts/kong-config.sh} from the committed template, with the test signing key.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "server.address=127.0.0.1")
@Import({TestcontainersConfiguration.class, TestSecurityConfiguration.class})
class KongRouteIT {

    private static final TestTokens TOKENS = TestSecurityConfiguration.TOKENS;
    /** High enough that the other tests' calls never reach it; the quota test uses up the rest. */
    private static final int DEMO_PARTNER_PER_MINUTE = 20;
    private static final Path SCRIPT = Path.of("../../deploy/scripts/kong-config.sh");

    private static Network network;
    private static GenericContainer<?> redis;
    private static GenericContainer<?> kong;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @LocalServerPort
    int port;

    @Autowired
    AccountService accountService;

    @BeforeEach
    void startKong() throws Exception {
        if (kong != null) {
            return;
        }
        Testcontainers.exposeHostPorts(port);
        Path config = renderConfig(Map.of(
                "KONG_UPSTREAM", "http://host.testcontainers.internal:" + port,
                "KONG_REDIS_HOST", "redis",
                "KONG_DEMO_PARTNER_PER_MINUTE", String.valueOf(DEMO_PARTNER_PER_MINUTE)));

        network = Network.newNetwork();
        redis = new GenericContainer<>(DockerImageName.parse("redis:7.4-alpine"))
                .withNetwork(network)
                .withNetworkAliases("redis")
                .withExposedPorts(6379);
        redis.start();
        // The settings of the compose service, minus the published ports.
        kong = new GenericContainer<>(DockerImageName.parse("kong:3.9.5"))
                .withNetwork(network)
                .withAccessToHost(true)
                .withEnv("KONG_DATABASE", "off")
                .withEnv("KONG_DECLARATIVE_CONFIG", "/kong/kong.yml")
                .withEnv("KONG_PROXY_LISTEN", "0.0.0.0:8000")
                .withEnv("KONG_STATUS_LISTEN", "0.0.0.0:8100")
                .withEnv("KONG_ADMIN_LISTEN", "off")
                .withEnv("KONG_HEADERS", "latency_tokens")
                .withCopyFileToContainer(MountableFile.forHostPath(config, 0644), "/kong/kong.yml")
                .withExposedPorts(8000, 8100)
                .waitingFor(Wait.forHttp("/status").forPort(8100).withStartupTimeout(Duration.ofMinutes(2)));
        kong.start();
    }

    @AfterAll
    static void stopKong() {
        if (kong != null) {
            kong.stop();
            redis.stop();
            network.close();
            kong = null;
        }
    }

    @Test
    void aPartnerGetsTheMaskedHolderThroughKong() throws Exception {
        UUID wallet = newWallet();

        HttpResponse<String> response = holder(wallet, TOKENS.partner("demo-partner"), Map.of());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body())
                .contains("\"accountId\":\"" + wallet + "\"")
                .contains("\"holderName\":\"Test C.\"")
                .doesNotContain("+233");
        assertThat(response.headers().firstValue("X-RateLimit-Limit-Minute")).hasValue(String.valueOf(DEMO_PARTNER_PER_MINUTE));
        assertThat(response.headers().firstValue("X-Correlation-Id")).hasValueSatisfying(id -> assertThat(id).matches("[0-9a-f-]{36}"));
        assertThat(response.headers().firstValue("Server")).isEmpty();
        assertThat(response.headers().firstValue("Via")).isEmpty();
    }

    @Test
    void aCorrelationIdFromTheClientIsKept() throws Exception {
        HttpResponse<String> response = holder(newWallet(), TOKENS.partner("demo-partner"),
                Map.of("X-Correlation-Id", "partner-request-42"));

        assertThat(response.headers().firstValue("X-Correlation-Id")).hasValue("partner-request-42");
    }

    @Test
    void kongRefusesTokensThatAreNotAPartners() throws Exception {
        UUID wallet = newWallet();

        // Signed by auth-service's key, but no consumer has this sub: Kong stops it.
        assertThat(holder(wallet, TOKENS.customer(UUID.randomUUID()), Map.of()).statusCode()).isEqualTo(401);
        assertThat(holder(wallet, TOKENS.service("transfer-service", "accounts.read"), Map.of()).statusCode()).isEqualTo(401);
        assertThat(holder(wallet, null, Map.of()).statusCode()).isEqualTo(401);
    }

    @Test
    void kongChecksTheSignatureAndExpiry() throws Exception {
        UUID wallet = newWallet();
        String otherKey = TestTokens.generate().partner("demo-partner");
        Instant past = Instant.now().minus(Duration.ofHours(1));
        String expired = TOKENS.token(claims -> claims.subject("demo-partner")
                .issuedAt(past).notBefore(past).expiresAt(past.plus(Duration.ofMinutes(15)))
                .claim("scope", new ArrayList<>(List.of("accounts.lookup")))
                .claim(PayLinkAuthorities.ROLES_CLAIM, new ArrayList<>(List.of("PARTNER"))));

        HttpResponse<String> forged = holder(wallet, otherKey, Map.of());
        assertThat(forged.statusCode()).isEqualTo(401);
        assertThat(forged.body()).contains("Invalid signature");
        assertThat(holder(wallet, expired, Map.of()).statusCode()).isEqualTo(401);
    }

    @Test
    void theScopeIsStillCheckedByAccountService() throws Exception {
        // Kong's jwt plugin cannot check scopes: a demo-partner token without accounts.lookup
        // passes Kong and is refused by account-service.
        String noScope = TOKENS.token(claims -> claims.subject("demo-partner")
                .claim(PayLinkAuthorities.ROLES_CLAIM, new ArrayList<>(List.of("PARTNER"))));

        HttpResponse<String> response = holder(newWallet(), noScope, Map.of());

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.body()).contains("\"code\":\"FORBIDDEN\"");
    }

    @Test
    void kongServesOnlyTheHolderRoute() throws Exception {
        UUID wallet = newWallet();
        String token = TOKENS.partner("demo-partner");

        assertThat(get("/api/v1/accounts/" + wallet, token).statusCode()).isEqualTo(404);
        assertThat(get("/api/v1/accounts/" + wallet + "/balance", token).statusCode()).isEqualTo(404);
        assertThat(get("/api/v1/accounts/not-a-uuid/holder", token).statusCode()).isEqualTo(404);
        assertThat(get("/accounts/" + wallet + "/holder", token).statusCode()).isEqualTo(404);
        HttpResponse<String> post = http.send(HttpRequest.newBuilder(kongUri("/api/v1/accounts/" + wallet + "/holder"))
                .header("Authorization", "Bearer " + token)
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(post.statusCode()).isEqualTo(404);
    }

    @Test
    void theQuotaIsEnforcedPerMinute() throws Exception {
        // Kong counts in fixed minute windows: keep the whole test inside one.
        if (LocalTime.now().getSecond() > 50) {
            TimeUnit.SECONDS.sleep(61 - LocalTime.now().getSecond());
        }
        UUID wallet = newWallet();
        String token = TOKENS.partner("demo-partner");

        HttpResponse<String> first = holder(wallet, token, Map.of());
        assertThat(first.statusCode()).isEqualTo(200);
        int remaining = Integer.parseInt(first.headers().firstValue("X-RateLimit-Remaining-Minute").orElseThrow());
        for (int i = 0; i < remaining; i++) {
            assertThat(holder(wallet, token, Map.of()).statusCode()).isEqualTo(200);
        }
        HttpResponse<String> over = holder(wallet, token, Map.of());

        assertThat(over.statusCode()).isEqualTo(429);
        assertThat(over.headers().firstValue("Retry-After")).isPresent();
        assertThat(over.headers().firstValue("X-RateLimit-Remaining-Minute")).hasValue("0");
    }

    private UUID newWallet() {
        return accountService.openWallet("Test Customer", "+2332" + String.format("%08d", (int) (Math.random() * 100_000_000)),
                UUID.randomUUID()).account().getId();
    }

    private HttpResponse<String> holder(UUID wallet, String token, Map<String, String> headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(kongUri("/api/v1/accounts/" + wallet + "/holder")).GET();
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        headers.forEach(request::header);
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        return http.send(HttpRequest.newBuilder(kongUri(path)).header("Authorization", "Bearer " + token).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static URI kongUri(String path) {
        return URI.create("http://" + kong.getHost() + ":" + kong.getMappedPort(8000) + path);
    }

    private static Path renderConfig(Map<String, String> settings) throws IOException, InterruptedException {
        assertThat(SCRIPT).as("the Kong config script, run from the module directory").exists();
        Path out = Files.createTempFile("kong", ".yml");
        out.toFile().deleteOnExit();
        ProcessBuilder script = new ProcessBuilder("/bin/bash", SCRIPT.toString(),
                TOKENS.writePrivateKeyPem().toString(), out.toString())
                .redirectErrorStream(true);
        script.environment().putAll(settings);
        Process process = script.start();
        String output = new String(process.getInputStream().readAllBytes());
        assertThat(process.waitFor()).as(output).isZero();
        assertThat(Files.readString(out)).contains("BEGIN PUBLIC KEY").doesNotContain("PRIVATE");
        return out;
    }
}
