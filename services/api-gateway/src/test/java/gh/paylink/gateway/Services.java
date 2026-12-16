package gh.paylink.gateway;

import gh.paylink.common.security.TestTokens;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Stream;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import gh.paylink.common.testing.RedisWithUsers;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/**
 * Everything behind the gateway, for real: Postgres, auth-service, account-service and
 * transfer-service, each from the jar its module built earlier in the reactor, on one Docker network,
 * and Redis for the rate limit.
 * auth-service signs with {@link #TOKENS}' key, so customer tokens minted by tests are accepted.
 */
public final class Services {

    private static final Path REPO = Path.of("../..");

    public static final Network NETWORK = Network.newNetwork();

    public static final String ISSUER = "http://auth-service:9000";
    public static final TestTokens TOKENS = TestTokens.generate(ISSUER);

    /** Test-only values, never used outside these containers. */
    public static final String TRANSFER_SERVICE_SECRET = "transfer-service-test-secret-not-for-real-use";
    public static final String ONBOARDING_SERVICE_SECRET = "onboarding-service-test-secret-not-for-real-use";
    public static final String NOTIFICATION_SERVICE_SECRET = "notification-service-test-secret-not-for-real-use";
    public static final String PARTNER_SECRET = "demo-partner-test-secret-not-for-real-use";

    public static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
            .withDatabaseName("gateway_tests")
            .withNetwork(NETWORK)
            .withNetworkAliases("postgres")
            .withCopyFileToContainer(
                    MountableFile.forHostPath(REPO.resolve("deploy/postgres/init-databases.sql")),
                    "/docker-entrypoint-initdb.d/01-init-databases.sql");

    /** With the cluster's users (#147): the gateway logs in as {@code gateway}. */
    public static final RedisWithUsers REDIS = new RedisWithUsers();

    public static final GenericContainer<?> AUTH_SERVICE = service("auth-service", 9000, "auth_db")
            .withCopyFileToContainer(MountableFile.forHostPath(TOKENS.writePrivateKeyPem()), "/app/signing-key.pem")
            .withEnv("PAYLINK_AUTH_SIGNING_KEY", "/app/signing-key.pem")
            .withEnv("TRANSFER_SERVICE_CLIENT_SECRET", TRANSFER_SERVICE_SECRET)
            .withEnv("ONBOARDING_SERVICE_CLIENT_SECRET", ONBOARDING_SERVICE_SECRET)
            .withEnv("NOTIFICATION_SERVICE_CLIENT_SECRET", NOTIFICATION_SERVICE_SECRET)
            .withEnv("DEMO_PARTNER_CLIENT_SECRET", PARTNER_SECRET)
            .dependsOn(POSTGRES);

    public static final GenericContainer<?> ACCOUNT_SERVICE = service("account-service", 8081, "account_db")
            .dependsOn(POSTGRES, AUTH_SERVICE);

    public static final GenericContainer<?> TRANSFER_SERVICE = service("transfer-service", 8082, "transfer_db")
            .withEnv("ACCOUNT_SERVICE_URL", "http://account-service:8081")
            .withEnv("PAYLINK_AUTH_URL", ISSUER)
            .withEnv("TRANSFER_SERVICE_CLIENT_SECRET", TRANSFER_SERVICE_SECRET)
            // No momo-simulator here: payouts are tested in transfer-service; the secret is only required.
            .withEnv("MOMO_WEBHOOK_SECRET", "momo-webhook-test-secret-not-for-real-use")
            .dependsOn(ACCOUNT_SERVICE);

    /** Its one-time codes go to its log (console delivery); {@link #lastCodeFor} reads them back. */
    public static final GenericContainer<?> ONBOARDING_SERVICE = service("onboarding-service", 8083, "onboarding_db")
            .withEnv("PAYLINK_AUTH_URL", ISSUER)
            .withEnv("ONBOARDING_SERVICE_CLIENT_SECRET", ONBOARDING_SERVICE_SECRET)
            .withEnv("ONBOARDING_OTP_KEY", "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff")
            .withEnv("ACCOUNT_SERVICE_URL", "http://account-service:8081")
            .dependsOn(POSTGRES, AUTH_SERVICE, ACCOUNT_SERVICE);

    static {
        TRANSFER_SERVICE.start(); // and everything it depends on
        ONBOARDING_SERVICE.start();
        REDIS.start();
    }

    private Services() {
    }

    private static GenericContainer<?> service(String name, int port, String database) {
        return new GenericContainer<>("eclipse-temurin:21-jre")
                .withNetwork(NETWORK)
                .withNetworkAliases(name)
                .withCopyFileToContainer(MountableFile.forHostPath(jar(name)), "/app/" + name + ".jar")
                .withCommand("java", "-jar", "/app/" + name + ".jar")
                .withEnv("SERVER_ADDRESS", "0.0.0.0")
                .withEnv("DB_HOST", "postgres")
                .withEnv("DB_NAME", database)
                .withEnv("DB_USER", "test")
                .withEnv("DB_PASSWORD", "test")
                .withEnv("PAYLINK_AUTH_ISSUER", ISSUER)
                .withEnv("PAYLINK_AUTH_JWKS_URI", ISSUER + "/oauth2/jwks")
                .withExposedPorts(port)
                .waitingFor(Wait.forHttp("/actuator/health").forStatusCode(200))
                .withStartupTimeout(Duration.ofMinutes(2));
    }

    /** Points the gateway at {@link #REDIS}, logged in as its own Redis user. */
    public static void redis(DynamicPropertyRegistry registry) {
        registry.add("REDIS_URL", () -> "redis://" + REDIS.getHost() + ":" + REDIS.port());
        registry.add("REDIS_USERNAME", () -> "gateway");
        registry.add("REDIS_PASSWORD", () -> RedisWithUsers.password("gateway"));
    }

    public static String url(GenericContainer<?> service) {
        return "http://" + service.getHost() + ":" + service.getMappedPort(service.getExposedPorts().getFirst());
    }

    // Setting up wallets the way onboarding and transfer-service would, straight at account-service.

    record Created(UUID id) {
    }

    record Balance(BigDecimal availableBalance) {
    }

    record Token(String access_token) {
    }

    /** A wallet owned by the customer whose tokens have {@code sub = owner}, holding {@code amount}. */
    public static UUID wallet(UUID owner, String amount) {
        RestClient accounts = RestClient.create(url(ACCOUNT_SERVICE));
        String phone = "+2332" + String.format("%08d", ThreadLocalRandom.current().nextInt(100_000_000));
        UUID wallet = accounts.post().uri("/accounts")
                .headers(h -> h.setBearerAuth(serviceToken("onboarding-service", ONBOARDING_SERVICE_SECRET, "accounts.write")))
                .body(Map.of("fullName", "Gateway Test", "phoneNumber", phone, "authUserId", owner))
                .retrieve().body(Created.class).id();
        if (new BigDecimal(amount).signum() > 0) {
            accounts.post().uri("/internal/postings")
                    .headers(h -> h.setBearerAuth(serviceToken("transfer-service", TRANSFER_SERVICE_SECRET, "internal.postings")))
                    .body(Map.of("transferId", UUID.randomUUID(),
                            "debitAccountId", UUID.fromString("00000000-0000-0000-0000-000000000001"),
                            "creditAccountId", wallet, "amount", new BigDecimal(amount)))
                    .retrieve().toBodilessEntity();
        }
        return wallet;
    }

    public static BigDecimal balance(UUID wallet) {
        return RestClient.create(url(ACCOUNT_SERVICE)).get().uri("/accounts/{id}/balance", wallet)
                .headers(h -> h.setBearerAuth(TOKENS.admin(UUID.randomUUID())))
                .retrieve().body(Balance.class).availableBalance();
    }

    public static String serviceToken(String clientId, String secret, String scope) {
        LinkedMultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        form.add("scope", scope);
        return RestClient.create(url(AUTH_SERVICE)).post().uri("/oauth2/token")
                .headers(h -> h.setBasicAuth(clientId, secret))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve().body(Token.class).access_token();
    }

    /** Log lines of a container that mention {@code text}. Docker delivers logs late, so wait a moment. */
    public static List<String> logLines(GenericContainer<?> service, String text) throws InterruptedException {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
        List<String> lines = service.getLogs().lines().filter(l -> l.contains(text)).toList();
        while (lines.isEmpty() && Instant.now().isBefore(deadline)) {
            Thread.sleep(200);
            lines = service.getLogs().lines().filter(l -> l.contains(text)).toList();
        }
        return lines;
    }

    /** The code onboarding-service "sent" for a sign-up, read from its log. */
    public static String lastCodeFor(String signupId) throws InterruptedException {
        List<String> lines = logLines(ONBOARDING_SERVICE, "One-time code for sign-up " + signupId);
        java.util.regex.Matcher code = java.util.regex.Pattern.compile(signupId + ": ([0-9]{6})")
                .matcher(lines.isEmpty() ? "" : lines.getLast());
        if (!code.find()) {
            throw new IllegalStateException("No code logged for sign-up " + signupId);
        }
        return code.group(1);
    }

    private static Path jar(String service) {
        Path target = REPO.resolve("services/" + service + "/target");
        try (Stream<Path> files = Files.exists(target) ? Files.list(target) : Stream.empty()) {
            return files.filter(p -> p.getFileName().toString().matches(service + "-[0-9].*\\.jar"))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException(service + " jar not found. Build it first: "
                            + "./mvnw -pl services/" + service + " -am package -DskipTests"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
