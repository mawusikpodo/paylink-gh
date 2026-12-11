package gh.paylink.transfer;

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
 * One Postgres and one real account-service for the whole test run, on a private Docker network.
 * Postgres gets the same init script as docker-compose, so it has transfer_db and account_db.
 * account-service runs from the jar its own module built earlier in the reactor.
 */
public final class Containers {

    private static final Path REPO = Path.of("../..");

    public static final Network NETWORK = Network.newNetwork();

    public static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine")
            .withDatabaseName("transfer_db_tests")
            .withNetwork(NETWORK)
            .withNetworkAliases("postgres")
            .withCopyFileToContainer(
                    MountableFile.forHostPath(REPO.resolve("deploy/postgres/init-databases.sql")),
                    "/docker-entrypoint-initdb.d/01-init-databases.sql");

    public static final GenericContainer<?> ACCOUNT_SERVICE = new GenericContainer<>("eclipse-temurin:21-jre")
            .withNetwork(NETWORK)
            .withCopyFileToContainer(MountableFile.forHostPath(accountServiceJar()), "/app/account-service.jar")
            .withCommand("java", "-jar", "/app/account-service.jar")
            .withEnv("SERVER_ADDRESS", "0.0.0.0")
            .withEnv("DB_HOST", "postgres")
            .withEnv("DB_NAME", "account_db")
            .withEnv("DB_USER", "test")
            .withEnv("DB_PASSWORD", "test")
            .withExposedPorts(8081)
            .dependsOn(POSTGRES)
            .waitingFor(Wait.forHttp("/actuator/health").forStatusCode(200))
            .withStartupTimeout(Duration.ofMinutes(2));

    static {
        ACCOUNT_SERVICE.start();
    }

    private Containers() {
    }

    public static String accountServiceUrl() {
        return "http://" + ACCOUNT_SERVICE.getHost() + ":" + ACCOUNT_SERVICE.getMappedPort(8081);
    }

    private static Path accountServiceJar() {
        Path target = REPO.resolve("services/account-service/target");
        try (Stream<Path> files = Files.exists(target) ? Files.list(target) : Stream.empty()) {
            return files.filter(p -> p.getFileName().toString().matches("account-service-.*\\.jar"))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException(
                            "account-service jar not found. Build it first: ./mvnw -pl services/account-service -am package -DskipTests"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
