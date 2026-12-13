package gh.paylink.transfer;

import gh.paylink.common.security.TestTokens;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.stream.Stream;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/**
 * One Postgres, one Kafka, one real auth-service and one real account-service for the whole test run, on a
 * private Docker network. Postgres gets the same init script as docker-compose, so it has every
 * service's database. Both services run from the jars their own modules built earlier in the reactor.
 *
 * <p>auth-service signs with {@link #TOKENS}' key, so the customer and admin tokens tests mint are
 * accepted exactly like the ones it issues; services get real Client Credentials tokens from it.
 */
public final class Containers {

    private static final Path REPO = Path.of("../..");

    public static final Network NETWORK = Network.newNetwork();

    /** The issuer as services inside the network see it; tokens carry it as {@code iss}. */
    public static final String ISSUER = "http://auth-service:9000";

    public static final TestTokens TOKENS = TestTokens.generate(ISSUER);

    /** Test-only values, never used outside these containers. */
    public static final String TRANSFER_SERVICE_SECRET = "transfer-service-test-secret-not-for-real-use";
    public static final String ONBOARDING_SERVICE_SECRET = "onboarding-service-test-secret-not-for-real-use";
    public static final String NOTIFICATION_SERVICE_SECRET = "notification-service-test-secret-not-for-real-use";
    public static final String MOMO_WEBHOOK_SECRET = "momo-webhook-test-secret-not-for-real-use";

    public static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
            .withDatabaseName("transfer_db_tests")
            .withNetwork(NETWORK)
            .withNetworkAliases("postgres")
            // Each cached test context keeps a pool of 10, and the services and simulators in
            // containers keep theirs: past Postgres's default of 100 once the rail tests arrived.
            .withCommand("postgres", "-c", "max_connections=300")
            .withCopyFileToContainer(
                    MountableFile.forHostPath(REPO.resolve("deploy/postgres/init-databases.sql")),
                    "/docker-entrypoint-initdb.d/01-init-databases.sql");

    public static final GenericContainer<?> AUTH_SERVICE = new GenericContainer<>("eclipse-temurin:21-jre")
            .withNetwork(NETWORK)
            .withNetworkAliases("auth-service")
            .withCopyFileToContainer(MountableFile.forHostPath(jar("auth-service")), "/app/auth-service.jar")
            .withCopyFileToContainer(MountableFile.forHostPath(TOKENS.writePrivateKeyPem()), "/app/signing-key.pem")
            .withCommand("java", "-jar", "/app/auth-service.jar")
            .withEnv("SERVER_ADDRESS", "0.0.0.0")
            .withEnv("DB_HOST", "postgres")
            .withEnv("DB_NAME", "auth_db")
            .withEnv("DB_USER", "test")
            .withEnv("DB_PASSWORD", "test")
            .withEnv("PAYLINK_AUTH_ISSUER", ISSUER)
            .withEnv("PAYLINK_AUTH_SIGNING_KEY", "/app/signing-key.pem")
            .withEnv("TRANSFER_SERVICE_CLIENT_SECRET", TRANSFER_SERVICE_SECRET)
            .withEnv("ONBOARDING_SERVICE_CLIENT_SECRET", ONBOARDING_SERVICE_SECRET)
            .withEnv("NOTIFICATION_SERVICE_CLIENT_SECRET", NOTIFICATION_SERVICE_SECRET)
            .withExposedPorts(9000)
            .dependsOn(POSTGRES)
            .waitingFor(Wait.forHttp("/actuator/health").forStatusCode(200))
            .withStartupTimeout(Duration.ofMinutes(2));

    public static final GenericContainer<?> ACCOUNT_SERVICE = new GenericContainer<>("eclipse-temurin:21-jre")
            .withNetwork(NETWORK)
            .withCopyFileToContainer(MountableFile.forHostPath(jar("account-service")), "/app/account-service.jar")
            .withCommand("java", "-jar", "/app/account-service.jar")
            .withEnv("SERVER_ADDRESS", "0.0.0.0")
            .withEnv("DB_HOST", "postgres")
            .withEnv("DB_NAME", "account_db")
            .withEnv("DB_USER", "test")
            .withEnv("DB_PASSWORD", "test")
            .withEnv("PAYLINK_AUTH_JWKS_URI", ISSUER + "/oauth2/jwks")
            .withEnv("PAYLINK_AUTH_ISSUER", ISSUER)
            .withExposedPorts(8081)
            .dependsOn(POSTGRES, AUTH_SERVICE)
            .waitingFor(Wait.forHttp("/actuator/health").forStatusCode(200))
            .withStartupTimeout(Duration.ofMinutes(2));

    /** Transfer events (#56). transfer-service runs on the host, so it uses the mapped port. */
    public static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.3.2");

    static {
        ACCOUNT_SERVICE.start(); // starts Postgres and auth-service first
        KAFKA.start();
    }

    private Containers() {
    }

    public static String accountServiceUrl() {
        return "http://" + ACCOUNT_SERVICE.getHost() + ":" + ACCOUNT_SERVICE.getMappedPort(8081);
    }

    /** auth-service from the host, which reaches it through the mapped port. */
    public static String authServiceUrl() {
        return "http://" + AUTH_SERVICE.getHost() + ":" + AUTH_SERVICE.getMappedPort(9000);
    }

    static Path jar(String service) {
        Path target = REPO.resolve((service.endsWith("-simulator") ? "simulators/" : "services/") + service + "/target");
        try (Stream<Path> files = Files.exists(target) ? Files.list(target) : Stream.empty()) {
            return files.filter(p -> p.getFileName().toString().matches(service + "-[0-9].*\\.jar"))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException(service + " jar not found. Build it first: "
                            + "./mvnw -pl <module> -am package -DskipTests"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
