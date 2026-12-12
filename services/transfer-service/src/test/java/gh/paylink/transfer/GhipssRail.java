package gh.paylink.transfer;

import java.time.Duration;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.MountableFile;

/**
 * The real ghipss-simulator, from its jar, on the test network with the other services, with its
 * seeded banks. It sends no callbacks. Started the first time a test uses this class.
 */
public final class GhipssRail {

    public static final GenericContainer<?> GHIPSS = new GenericContainer<>("eclipse-temurin:21-jre")
            .withNetwork(Containers.NETWORK)
            .withCopyFileToContainer(MountableFile.forHostPath(Containers.jar("ghipss-simulator")), "/app/ghipss.jar")
            .withCommand("java", "-jar", "/app/ghipss.jar")
            .withEnv("SERVER_ADDRESS", "0.0.0.0")
            .withEnv("MANAGEMENT_ADDRESS", "0.0.0.0")
            .withEnv("DB_HOST", "postgres")
            .withEnv("DB_NAME", "ghipss_db")
            .withEnv("DB_USER", "test")
            .withEnv("DB_PASSWORD", "test")
            .withEnv("PAYLINK_AUTH_JWKS_URI", Containers.ISSUER + "/oauth2/jwks")
            .withEnv("PAYLINK_AUTH_ISSUER", Containers.ISSUER)
            .withEnv("GHIPSS_SETTLEMENT_DELAY", "1s")
            .withExposedPorts(8086, 8186)
            .dependsOn(Containers.ACCOUNT_SERVICE)
            .waitingFor(Wait.forHttp("/admin/health").forPort(8186).forStatusCode(200))
            .withStartupTimeout(Duration.ofMinutes(2));

    static {
        GHIPSS.start();
    }

    private GhipssRail() {
    }

    public static String url() {
        return "http://" + GHIPSS.getHost() + ":" + GHIPSS.getMappedPort(8086);
    }

    /** Sets fault rates, e.g. {@code {"rejectionRate": 1}}. */
    public static void faults(String json) {
        admin().post().uri("/admin/faults").contentType(MediaType.APPLICATION_JSON).body(json)
                .retrieve().toBodilessEntity();
    }

    public static void noFaults() {
        admin().delete().uri("/admin/faults").retrieve().toBodilessEntity();
    }

    private static RestClient admin() {
        return RestClient.create("http://" + GHIPSS.getHost() + ":" + GHIPSS.getMappedPort(8186));
    }
}
