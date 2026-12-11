package gh.paylink.simulator.momo;

import com.jayway.jsonpath.JsonPath;
import gh.paylink.common.security.TestTokens;
import gh.paylink.simulator.momo.faults.FaultInjector;
import gh.paylink.simulator.momo.faults.Faults;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The simulator on a real port against a real Postgres, with fast settlement and callback retries.
 * Tokens are minted by {@link #TOKENS}, whose key replaces auth-service's JWKS. Callbacks go to a
 * {@link CallbackReceiver}. Faults are reset after every test.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1",
        "management.server.port=0",
        // Never the developer's deploy/.env.
        "spring.config.import=",
        "paylink.momo.webhook-secret=" + IntegrationTest.WEBHOOK_SECRET,
        "paylink.momo.settlement-delay=300ms",
        "paylink.momo.poll-interval=100ms",
        "paylink.momo.callback-retry-delay=200ms",
        "paylink.momo.callback-max-attempts=3",
        "paylink.momo.timeout-delay=1500ms"})
@Import(IntegrationTest.TestBeans.class)
public abstract class IntegrationTest {

    /** Test-only value. */
    public static final String WEBHOOK_SECRET = "momo-webhook-test-secret-not-for-real-use";

    protected static final TestTokens TOKENS = TestTokens.generate();
    protected static final CallbackReceiver CALLBACKS = new CallbackReceiver();
    /** transfer-service's token, as auth-service would issue it with the scope momo. */
    protected static final String CLIENT = TOKENS.service("transfer-service", "momo");

    protected final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @LocalServerPort
    protected int port;

    @LocalManagementPort
    protected int managementPort;

    @Autowired
    protected FaultInjector faults;

    @TestConfiguration(proxyBeanMethods = false)
    static class TestBeans {

        @Bean
        @ServiceConnection
        PostgreSQLContainer postgres() {
            return new PostgreSQLContainer("postgres:16-alpine");
        }

        @Bean
        JwtDecoder jwtDecoder() {
            return TOKENS.decoder();
        }
    }

    @DynamicPropertySource
    static void callbacks(DynamicPropertyRegistry registry) {
        registry.add("paylink.momo.callback-url", CALLBACKS::url);
    }

    @AfterEach
    void noFaults() {
        faults.set(Faults.NONE);
    }

    protected static String newReference() {
        return UUID.randomUUID().toString();
    }

    protected static String newMsisdn() {
        return "+23324" + String.format("%07d", ThreadLocalRandom.current().nextInt(10_000_000));
    }

    protected static String payment(String reference, String msisdn, String amount) {
        return """
                {"reference": "%s", "msisdn": "%s", "amount": %s, "currency": "GHS", "note": "PayLink transfer"}"""
                .formatted(reference, msisdn, amount);
    }

    protected HttpResponse<String> post(String path, String token, String json) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(api(path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    protected HttpResponse<String> get(String path, String token) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(api(path)).GET();
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    protected URI api(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    protected URI admin(String path) {
        return URI.create("http://127.0.0.1:" + managementPort + path);
    }

    protected static <T> T json(HttpResponse<String> response, String path) {
        return JsonPath.read(response.body(), path);
    }
}
