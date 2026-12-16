package gh.paylink.gateway.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import gh.paylink.common.security.TestTokens;
import gh.paylink.common.testing.RedisWithUsers;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * #26 with the real configuration (10 a minute) against Redis in a container. Nothing listens
 * behind the gateway, so a request the limit lets through gets 503; one it stops gets 429.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1",
        "TRANSFER_SERVICE_URL=http://127.0.0.1:9",
        "ACCOUNT_SERVICE_URL=http://127.0.0.1:9"})
@Import(RateLimitIT.Tokens.class)
class RateLimitIT {

    /** With the cluster's users (#147): the limits work as the {@code gateway} user. */
    static final RedisWithUsers REDIS = new RedisWithUsers();

    static {
        REDIS.start();
    }

    static final TestTokens TOKENS = TestTokens.generate();

    @TestConfiguration(proxyBeanMethods = false)
    static class Tokens {
        @Bean
        JwtDecoder jwtDecoder() {
            return TOKENS.decoder();
        }
    }

    @DynamicPropertySource
    static void redis(DynamicPropertyRegistry registry) {
        registry.add("REDIS_URL", () -> "redis://" + REDIS.getHost() + ":" + REDIS.port());
        registry.add("REDIS_USERNAME", () -> "gateway");
        registry.add("REDIS_PASSWORD", () -> RedisWithUsers.password("gateway"));
    }

    @LocalServerPort
    private int port;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void theEleventhTransferInAMinuteIs429UntilTheBucketRefills() throws Exception {
        String customer = TOKENS.customer(UUID.randomUUID());
        List<String> remaining = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            HttpResponse<String> response = transfer(customer);
            assertThat(response.statusCode()).as("request %d is let through", i + 1).isEqualTo(503);
            remaining.add(response.headers().firstValue(TransferRateLimitFilter.REMAINING_HEADER).orElseThrow());
        }
        assertThat(remaining).containsExactly("9", "8", "7", "6", "5", "4", "3", "2", "1", "0");

        HttpResponse<String> eleventh = transfer(customer);

        assertThat(eleventh.statusCode()).isEqualTo(429);
        assertThat(eleventh.headers().firstValue("Content-Type")).contains("application/problem+json");
        assertThat(eleventh.body()).contains("\"code\":\"RATE_LIMITED\"", "\"status\":429");
        long retryAfter = Long.parseLong(eleventh.headers().firstValue("Retry-After").orElseThrow());
        assertThat(retryAfter).as("one token comes back every 6 s").isBetween(1L, 6L);

        Thread.sleep(retryAfter * 1000);
        assertThat(transfer(customer).statusCode()).as("after Retry-After").isEqualTo(503);
        assertThat(transfer(customer).statusCode()).as("but only one came back").isEqualTo(429);
    }

    @Test
    void everyCustomerHasTheirOwnBucket() throws Exception {
        String ama = TOKENS.customer(UUID.randomUUID());
        for (int i = 0; i < 11; i++) {
            transfer(ama);
        }
        assertThat(transfer(ama).statusCode()).isEqualTo(429);

        assertThat(transfer(TOKENS.customer(UUID.randomUUID())).statusCode()).isEqualTo(503);
    }

    @Test
    void readsAreNotLimited() throws Exception {
        String customer = TOKENS.customer(UUID.randomUUID());
        for (int i = 0; i < 15; i++) {
            HttpResponse<String> response = send(HttpRequest.newBuilder(uri("/api/v1/transfers/" + UUID.randomUUID()))
                    .header("Authorization", "Bearer " + customer).GET().build());
            assertThat(response.statusCode()).isEqualTo(503);
            assertThat(response.headers().firstValue(TransferRateLimitFilter.REMAINING_HEADER)).isEmpty();
        }
    }

    @Test
    void callersWithoutATokenAre401NotCounted() throws Exception {
        HttpResponse<String> response = send(HttpRequest.newBuilder(uri("/api/v1/transfers"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build());

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().firstValue(TransferRateLimitFilter.REMAINING_HEADER)).isEmpty();
    }

    @Test
    void bucketsLiveInRedisAndExpire() throws Exception {
        UUID login = UUID.randomUUID();
        transfer(TOKENS.customer(login));

        var ttl = REDIS.execInContainer("redis-cli", "--user", "gateway", "--pass", RedisWithUsers.password("gateway"),
                "--no-auth-warning", "PTTL", TransferRateLimiter.KEY_PREFIX + login);

        assertThat(Long.parseLong(ttl.getStdout().trim())).as("milliseconds to live").isBetween(1L, 20_000L);
    }

    private HttpResponse<String> transfer(String token) throws Exception {
        return send(HttpRequest.newBuilder(uri("/api/v1/transfers"))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""
                        {"sourceAccountId": "%s", "destinationAccountId": "%s", "amount": 1.00}"""
                        .formatted(UUID.randomUUID(), UUID.randomUUID())))
                .build());
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
