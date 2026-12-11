package gh.paylink.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * #27 and #28 end to end through the gateway: sign up, verify, KYC, ADMIN approval, then the wallet.
 * The customer cannot move money until the approval.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "server.address=127.0.0.1")
class OnboardingJourneyIT {

    private static final String BOUNDARY = "paylink-test-boundary";

    @LocalServerPort
    private int port;

    private final HttpClient http = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void services(DynamicPropertyRegistry registry) {
        registry.add("ACCOUNT_SERVICE_URL", () -> Services.url(Services.ACCOUNT_SERVICE));
        registry.add("TRANSFER_SERVICE_URL", () -> Services.url(Services.TRANSFER_SERVICE));
        registry.add("ONBOARDING_SERVICE_URL", () -> Services.url(Services.ONBOARDING_SERVICE));
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri",
                () -> Services.url(Services.AUTH_SERVICE) + "/oauth2/jwks");
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> Services.ISSUER);
        registry.add("REDIS_URL", () -> "redis://" + Services.REDIS.getHost() + ":" + Services.REDIS.getMappedPort(6379));
    }

    @Test
    void aNewCustomerCanMoveMoneyOnlyAfterApproval() throws Exception {
        // Sign up and verify, with no token.
        String phone = "+2332" + String.format("%08d", ThreadLocalRandom.current().nextInt(100_000_000));
        String signup = field(send(json("/api/v1/onboarding/signups", null,
                "{\"fullName\": \"Abena Owusu\", \"phoneNumber\": \"" + phone + "\"}")), 202, "signupId");
        String login = field(send(json("/api/v1/onboarding/signups/" + signup + "/verify", null,
                "{\"code\": \"" + Services.lastCodeFor(signup) + "\", \"password\": \"correct-horse-battery\"}")),
                201, "userId");
        String abena = Services.TOKENS.customer(UUID.fromString(login));

        // Logged in, but no wallet: any transfer is refused, because no source wallet is hers.
        UUID someoneElses = Services.wallet(UUID.randomUUID(), "50.00");
        HttpResponse<String> early = send(json("/api/v1/transfers", abena, """
                {"sourceAccountId": "%s", "destinationAccountId": "%s", "amount": 1.00}"""
                .formatted(someoneElses, Services.wallet(UUID.randomUUID(), "0"))));
        assertThat(early.statusCode()).as(early.body()).isEqualTo(403);
        assertThat(send(get("/api/v1/onboarding/me", abena)).body()).contains("\"walletId\":null");

        // KYC, then an ADMIN approves.
        assertThat(send(kyc(abena, "GHA-" + String.format("%09d", ThreadLocalRandom.current().nextInt(1_000_000_000)) + "-4",
                "1992-06-30")).statusCode()).isEqualTo(200);
        String admin = Services.TOKENS.admin(UUID.randomUUID());
        HttpResponse<String> queue = send(get("/api/v1/onboarding/signups?size=100", admin));
        assertThat(queue.body()).contains(signup);
        String wallet = field(send(json("/api/v1/onboarding/signups/" + signup + "/approve", admin, "")), 200, "walletId");

        // Her wallet now exists and is hers: a transfer from it reaches the ledger's rules.
        assertThat(send(get("/api/v1/onboarding/me", abena)).body()).contains("\"walletId\":\"" + wallet + "\"");
        HttpResponse<String> balance = send(get("/api/v1/accounts/" + wallet + "/balance", abena));
        assertThat(balance.statusCode()).isEqualTo(200);
        HttpResponse<String> now = send(json("/api/v1/transfers", abena, """
                {"sourceAccountId": "%s", "destinationAccountId": "%s", "amount": 1.00}"""
                .formatted(wallet, someoneElses)));
        assertThat(now.statusCode()).as(now.body()).isEqualTo(422);
        assertThat(now.body()).contains("\"code\":\"INSUFFICIENT_FUNDS\"");
    }

    private HttpRequest kyc(String token, String card, String dateOfBirth) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        part(body, "Content-Disposition: form-data; name=\"ghanaCardNumber\"\r\n\r\n" + card);
        part(body, "Content-Disposition: form-data; name=\"dateOfBirth\"\r\n\r\n" + dateOfBirth);
        body.writeBytes(("--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"selfie\"; filename=\"me.jpg\"\r\n"
                + "Content-Type: image/jpeg\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        body.writeBytes(Arrays.copyOf(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0}, 64));
        body.writeBytes(("\r\n--" + BOUNDARY + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return HttpRequest.newBuilder(uri("/api/v1/onboarding/kyc"))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "multipart/form-data; boundary=" + BOUNDARY)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
                .build();
    }

    private static void part(ByteArrayOutputStream body, String content) {
        body.writeBytes(("--" + BOUNDARY + "\r\n" + content + "\r\n").getBytes(StandardCharsets.UTF_8));
    }

    private HttpRequest json(String path, String token, String json) {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return request.build();
    }

    private HttpRequest get(String path, String token) {
        return HttpRequest.newBuilder(uri(path)).header("Authorization", "Bearer " + token).GET().build();
    }

    private static String field(HttpResponse<String> response, int status, String name) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        return response.body().replaceAll(".*\"" + name + "\":\"([^\"]+)\".*", "$1");
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
