package gh.paylink.transfer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.time.Duration;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.testcontainers.Testcontainers;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.MountableFile;

/**
 * The real momo-simulator, from its jar, on the test network with the other services. Its callbacks
 * come back to the transfer-service under test on {@link #CALLBACK_PORT} of the host, which the test
 * must listen on. Started the first time a test uses this class.
 */
public final class MomoRail {

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(MomoRail.class);

    /** A port free now, for the test's transfer-service: the simulator must know it before it starts. */
    public static final int CALLBACK_PORT = freePort();

    public static final GenericContainer<?> MOMO;

    static {
        Testcontainers.exposeHostPorts(CALLBACK_PORT);
        MOMO = new GenericContainer<>("eclipse-temurin:21-jre")
                .withNetwork(Containers.NETWORK)
                .withCopyFileToContainer(MountableFile.forHostPath(Containers.jar("momo-simulator")), "/app/momo.jar")
                .withCommand("java", "-jar", "/app/momo.jar")
                .withEnv("SERVER_ADDRESS", "0.0.0.0")
                .withEnv("MANAGEMENT_ADDRESS", "0.0.0.0")
                .withEnv("DB_HOST", "postgres")
                .withEnv("DB_NAME", "momo_db")
                .withEnv("DB_USER", "test")
                .withEnv("DB_PASSWORD", "test")
                .withEnv("PAYLINK_AUTH_JWKS_URI", Containers.ISSUER + "/oauth2/jwks")
                .withEnv("PAYLINK_AUTH_ISSUER", Containers.ISSUER)
                .withEnv("MOMO_WEBHOOK_SECRET", Containers.MOMO_WEBHOOK_SECRET)
                .withEnv("MOMO_CALLBACK_URL",
                        "http://host.testcontainers.internal:" + CALLBACK_PORT + "/internal/rails/momo/callbacks")
                .withEnv("MOMO_SETTLEMENT_DELAY", "1s")
                .withExposedPorts(8085, 8185)
                .dependsOn(Containers.ACCOUNT_SERVICE)
                .waitingFor(Wait.forHttp("/admin/health").forPort(8185).forStatusCode(200))
                .withStartupTimeout(Duration.ofMinutes(2))
                .withLogConsumer(frame -> LOG.debug("momo-simulator: {}", frame.getUtf8StringWithoutLineEnding()));
        MOMO.start();
    }

    private MomoRail() {
    }

    public static String url() {
        return "http://" + MOMO.getHost() + ":" + MOMO.getMappedPort(8085);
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
        return RestClient.create("http://" + MOMO.getHost() + ":" + MOMO.getMappedPort(8185));
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
