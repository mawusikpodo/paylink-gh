package gh.paylink.notification;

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
 * One Postgres, one Kafka, and the real auth-service, account-service and transfer-service (from the jars
 * their modules built earlier in the reactor) for the whole run, on a private Docker network.
 */
public final class Containers {

    private static final Path REPO = Path.of("../..");

    public static final Network NETWORK = Network.newNetwork();

    public static final String ISSUER = "http://auth-service:9000";

    /** auth-service signs with this key, so customer tokens the tests mint are accepted everywhere. */
    public static final TestTokens TOKENS = TestTokens.generate(ISSUER);

    /** Test-only values, never used outside these containers. */
    public static final String NOTIFICATION_SERVICE_SECRET = "notification-service-test-secret-not-for-real-use";
    public static final String ONBOARDING_SERVICE_SECRET = "onboarding-service-test-secret-not-for-real-use";
    public static final String TRANSFER_SERVICE_SECRET = "transfer-service-test-secret-not-for-real-use";

    public static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
            .withDatabaseName("notification_db_tests")
            .withNetwork(NETWORK)
            .withNetworkAliases("postgres")
            .withCopyFileToContainer(
                    MountableFile.forHostPath(REPO.resolve("deploy/postgres/init-databases.sql")),
                    "/docker-entrypoint-initdb.d/01-init-databases.sql");

    /** Reached from the tests at its mapped port and from transfer-service at kafka:19092. */
    public static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.3.2")
            .withNetwork(NETWORK)
            .withListener("kafka:19092");

    public static final GenericContainer<?> AUTH_SERVICE = service("auth-service", 9000, "auth_db")
            .withCopyFileToContainer(MountableFile.forHostPath(TOKENS.writePrivateKeyPem()), "/app/signing-key.pem")
            .withEnv("PAYLINK_AUTH_SIGNING_KEY", "/app/signing-key.pem")
            .withEnv("TRANSFER_SERVICE_CLIENT_SECRET", TRANSFER_SERVICE_SECRET)
            .withEnv("ONBOARDING_SERVICE_CLIENT_SECRET", ONBOARDING_SERVICE_SECRET)
            .withEnv("NOTIFICATION_SERVICE_CLIENT_SECRET", NOTIFICATION_SERVICE_SECRET)
            .dependsOn(POSTGRES);

    public static final GenericContainer<?> ACCOUNT_SERVICE = service("account-service", 8081, "account_db")
            .dependsOn(POSTGRES, AUTH_SERVICE);

    /** For the end-to-end test: its outbox writes the events this service reads. */
    public static final GenericContainer<?> TRANSFER_SERVICE = service("transfer-service", 8082, "transfer_db")
            .withEnv("ACCOUNT_SERVICE_URL", "http://account-service:8081")
            .withEnv("PAYLINK_AUTH_URL", ISSUER)
            .withEnv("TRANSFER_SERVICE_CLIENT_SECRET", TRANSFER_SERVICE_SECRET)
            .withEnv("KAFKA_BOOTSTRAP_SERVERS", "kafka:19092")
            // No rail simulators: only wallet transfers here. The secret is required at startup.
            .withEnv("MOMO_WEBHOOK_SECRET", "momo-webhook-test-secret-not-for-real-use")
            .dependsOn(ACCOUNT_SERVICE, KAFKA);

    static {
        TRANSFER_SERVICE.start(); // and everything it depends on
    }

    private Containers() {
    }

    public static String url(GenericContainer<?> service) {
        return "http://" + service.getHost() + ":" + service.getMappedPort(service.getExposedPorts().getFirst());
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
