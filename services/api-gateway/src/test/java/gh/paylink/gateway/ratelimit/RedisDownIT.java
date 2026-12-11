package gh.paylink.gateway.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import gh.paylink.common.security.TestTokens;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;

/** Without Redis the gateway starts and lets transfer requests through (fail open), never 429 or 500. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1",
        "TRANSFER_SERVICE_URL=http://127.0.0.1:9",
        "ACCOUNT_SERVICE_URL=http://127.0.0.1:9",
        "paylink.gateway.partners.default-per-minute=2",
        "REDIS_URL=redis://127.0.0.1:9"})
@Import(RedisDownIT.Tokens.class)
class RedisDownIT {

    static final TestTokens TOKENS = TestTokens.generate();

    @TestConfiguration(proxyBeanMethods = false)
    static class Tokens {
        @Bean
        JwtDecoder jwtDecoder() {
            return TOKENS.decoder();
        }
    }

    @LocalServerPort
    private int port;

    @Autowired
    private MeterRegistry meters;

    /** #31: partners are not stopped by an outage of the quota store either; the metric says so. */
    @Test
    void partnerQuotasAreNotAppliedWhileRedisIsDown() throws Exception {
        HttpClient http = HttpClient.newHttpClient();
        String client = "partner-" + UUID.randomUUID();
        for (int i = 0; i < 4; i++) {
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + port + "/api/v1/accounts/" + UUID.randomUUID() + "/holder"))
                    .header("Authorization", "Bearer " + TOKENS.partner(client)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).as("request %d reaches routing past a quota of 2", i + 1).isEqualTo(503);
        }
        assertThat(meters.get(gh.paylink.gateway.partner.PartnerQuotaFilter.METRIC)
                .tags("client", client, "outcome", "not_limited").timer().count()).isEqualTo(4);
    }

    @Test
    void transfersAreNotLimitedWhileRedisIsDown() throws Exception {
        HttpClient http = HttpClient.newHttpClient();
        String customer = TOKENS.customer(UUID.randomUUID());
        long started = System.nanoTime();
        for (int i = 0; i < 12; i++) {
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + port + "/api/v1/transfers"))
                    .header("Authorization", "Bearer " + customer)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{}")).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).as("request %d reaches routing", i + 1).isEqualTo(503);
        }
        assertThat(java.time.Duration.ofNanos(System.nanoTime() - started)).as("no long waits on Redis")
                .isLessThan(java.time.Duration.ofSeconds(10));
    }
}
