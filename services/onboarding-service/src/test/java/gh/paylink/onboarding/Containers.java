package gh.paylink.onboarding;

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
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/**
 * One Postgres, a real auth-service and a real account-service (from the jars their modules built
 * earlier in the reactor) for the whole test run, on a private Docker network. Postgres gets the docker-compose init script, so it
 * has every service's database.
 */
public final class Containers {

    private static final Path REPO = Path.of("../..");

    public static final Network NETWORK = Network.newNetwork();

    public static final String ISSUER = "http://auth-service:9000";

    /** auth-service signs with this key, so customer and admin tokens the tests mint are accepted everywhere. */
    public static final TestTokens TOKENS = TestTokens.generate(ISSUER);

    /** Test-only values, never used outside these containers. */
    public static final String ONBOARDING_SERVICE_SECRET = "onboarding-service-test-secret-not-for-real-use";
    public static final String NOTIFICATION_SERVICE_SECRET = "notification-service-test-secret-not-for-real-use";
    public static final String OTP_KEY = "00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff";

    public static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
            .withDatabaseName("onboarding_db_tests")
            .withNetwork(NETWORK)
            .withNetworkAliases("postgres")
            .withCopyFileToContainer(
                    MountableFile.forHostPath(REPO.resolve("deploy/postgres/init-databases.sql")),
                    "/docker-entrypoint-initdb.d/01-init-databases.sql");

    public static final GenericContainer<?> AUTH_SERVICE = new GenericContainer<>("eclipse-temurin:21-jre")
            .withNetwork(NETWORK)
            .withNetworkAliases("auth-service")
            .withCopyFileToContainer(MountableFile.forHostPath(jar("auth-service")), "/app/auth-service.jar")
            .withCopyFileToContainer(MountableFile.forHostPath(
                    TOKENS.writePrivateKeyPem()), "/app/signing-key.pem")
            .withCommand("java", "-jar", "/app/auth-service.jar")
            .withEnv("SERVER_ADDRESS", "0.0.0.0")
            .withEnv("DB_HOST", "postgres")
            .withEnv("DB_NAME", "auth_db")
            .withEnv("DB_USER", "test")
            .withEnv("DB_PASSWORD", "test")
            .withEnv("PAYLINK_AUTH_ISSUER", ISSUER)
            .withEnv("PAYLINK_AUTH_SIGNING_KEY", "/app/signing-key.pem")
            .withEnv("ONBOARDING_SERVICE_CLIENT_SECRET", ONBOARDING_SERVICE_SECRET)
            .withEnv("NOTIFICATION_SERVICE_CLIENT_SECRET", NOTIFICATION_SERVICE_SECRET)
            // auth-service requires every client's secret; transfer-service is not used here.
            .withEnv("TRANSFER_SERVICE_CLIENT_SECRET", "transfer-service-test-secret-not-for-real-use")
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

    static {
        ACCOUNT_SERVICE.start(); // starts Postgres and auth-service first
    }

    public static String accountServiceUrl() {
        return "http://" + ACCOUNT_SERVICE.getHost() + ":" + ACCOUNT_SERVICE.getMappedPort(8081);
    }

    private Containers() {
    }

    public static String authServiceUrl() {
        return "http://" + AUTH_SERVICE.getHost() + ":" + AUTH_SERVICE.getMappedPort(9000);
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
