package gh.paylink.simulator.ghipss;

import com.jayway.jsonpath.JsonPath;
import gh.paylink.common.security.TestTokens;
import gh.paylink.simulator.faults.FaultInjector;
import gh.paylink.simulator.faults.Faults;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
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
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The simulator on a real port against a real Postgres, with fast settlement. Tokens are minted by
 * {@link #TOKENS}, whose key replaces auth-service's JWKS. Faults are reset after every test.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1",
        "management.server.port=0",
        "paylink.ghipss.settlement-delay=300ms",
        "paylink.ghipss.poll-interval=100ms",
        "paylink.ghipss.timeout-delay=1500ms"})
@Import(IntegrationTest.TestBeans.class)
public abstract class IntegrationTest {

    /** Seeded accounts (V2__seed_banks.sql). */
    protected static final String BANK = "300302";
    protected static final String ACCOUNT = "2020000000014";
    protected static final String CLOSED_BANK = "300301";
    protected static final String CLOSED_ACCOUNT = "1010000000037";

    protected static final TestTokens TOKENS = TestTokens.generate();
    /** transfer-service's token, as auth-service would issue it with the scope ghipss. */
    protected static final String CLIENT = TOKENS.service("transfer-service", "ghipss");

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

    @AfterEach
    void noFaults() {
        faults.set(Faults.NONE);
    }

    protected static String newReference() {
        return UUID.randomUUID().toString();
    }

    protected static String transfer(String reference, String bank, String account, String amount) {
        return """
                {"reference": "%s", "bankCode": "%s", "accountNumber": "%s", "amount": %s, "currency": "GHS",
                 "narration": "School fees"}""".formatted(reference, bank, account, amount);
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
