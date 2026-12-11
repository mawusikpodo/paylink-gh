package gh.paylink.auth.web;

import static org.assertj.core.api.Assertions.assertThat;

import gh.paylink.auth.IntegrationTest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

/** POST /internal/users with real service tokens from this server. */
class UserApiIT extends IntegrationTest {

    private static final ParameterizedTypeReference<Map<String, Object>> JSON = new ParameterizedTypeReference<>() {
    };

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    private RestClient http;

    @BeforeEach
    void client() {
        http = RestClient.builder()
                .baseUrl("http://127.0.0.1:" + port)
                .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> { })
                .build();
    }

    @Test
    void onboardingCreatesACustomerLogin() {
        String phone = randomPhone();

        ResponseEntity<Map<String, Object>> response = create(serviceToken("onboarding-service", ONBOARDING_SECRET, "users.write"),
                phone, "a-good-password");

        assertThat(response.getStatusCode().value()).isEqualTo(201);
        assertThat(response.getBody()).containsEntry("username", phone).containsKey("id")
                .doesNotContainKeys("password", "passwordHash");
        assertThat(response.getBody().get("roles")).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.LIST)
                .containsExactly("CUSTOMER");
        assertThat(jdbc.queryForObject("SELECT password_hash FROM users WHERE username = ?", String.class, phone))
                .startsWith("{bcrypt}$2").doesNotContain("a-good-password");
    }

    @Test
    void aTakenPhoneNumberIsAConflict() {
        String token = serviceToken("onboarding-service", ONBOARDING_SECRET, "users.write");
        String phone = randomPhone();
        create(token, phone, "a-good-password");

        ResponseEntity<Map<String, Object>> response = create(token, phone, "another-password");

        assertThat(response.getStatusCode().value()).isEqualTo(409);
        assertThat(response.getBody()).containsEntry("code", "USER_ALREADY_EXISTS");
    }

    @Test
    void invalidInputListsTheFields() {
        ResponseEntity<Map<String, Object>> response = create(serviceToken("onboarding-service", ONBOARDING_SECRET, "users.write"),
                "0241234567", "short");

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getBody()).containsEntry("code", "VALIDATION_FAILED");
        assertThat(response.getBody().toString()).contains("phoneNumber", "password").doesNotContain("short");
    }

    @Test
    void aPasswordOver72BytesIsRefused() {
        ResponseEntity<Map<String, Object>> response = create(serviceToken("onboarding-service", ONBOARDING_SECRET, "users.write"),
                randomPhone(), "é".repeat(40));

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getBody()).containsEntry("code", "VALIDATION_FAILED");
    }

    @Test
    void aTokenWithoutUsersWriteIsForbidden() {
        ResponseEntity<Map<String, Object>> response = create(serviceToken("transfer-service", TRANSFER_SECRET, "internal.postings"),
                randomPhone(), "a-good-password");

        assertThat(response.getStatusCode().value()).isEqualTo(403);
        assertThat(response.getBody()).containsEntry("code", "FORBIDDEN");
    }

    @Test
    void noTokenIsUnauthorized() {
        ResponseEntity<Map<String, Object>> response = create(null, randomPhone(), "a-good-password");

        assertThat(response.getStatusCode().value()).isEqualTo(401);
        assertThat(response.getBody()).containsEntry("code", "UNAUTHENTICATED");
    }

    @Test
    void otherInternalPathsAreDenied() {
        String token = serviceToken("onboarding-service", ONBOARDING_SECRET, "users.write");

        assertThat(http.get().uri("/internal/users").headers(h -> h.setBearerAuth(token))
                .retrieve().toBodilessEntity().getStatusCode().value()).isEqualTo(403);
    }

    /** Keeps docs/api/auth-service.yaml in step with the code; CI fails if it is not committed. */
    @Test
    void exportOpenApiSpec() throws Exception {
        ResponseEntity<String> spec = http.get().uri("/v3/api-docs.yaml").retrieve().toEntity(String.class);
        assertThat(spec.getStatusCode().value()).isEqualTo(200);
        String yaml = spec.getBody()
                // The test server's URL is not part of the contract.
                .replaceAll("(?m)^servers:\\n(?:[ -].*\\n)*", "");
        assertThat(yaml).contains("/internal/users", "serviceToken");
        Path target = Path.of("../../docs/api/auth-service.yaml");
        Files.createDirectories(target.getParent());
        Files.writeString(target, yaml, StandardCharsets.UTF_8);
    }

    private ResponseEntity<Map<String, Object>> create(String token, String phone, String password) {
        return http.post().uri("/internal/users")
                .headers(h -> {
                    if (token != null) {
                        h.setBearerAuth(token);
                    }
                })
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("phoneNumber", phone, "password", password))
                .retrieve()
                .toEntity(JSON);
    }

    /** Client Credentials grants no scope that is not asked for, so services name theirs. */
    private String serviceToken(String clientId, String secret, String scope) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        form.add("scope", scope);
        Map<String, Object> body = http.post().uri("/oauth2/token")
                .headers(h -> h.setBasicAuth(clientId, secret))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .body(JSON);
        return (String) body.get("access_token");
    }

    private static String randomPhone() {
        return "+2332" + String.format("%08d", ThreadLocalRandom.current().nextInt(100_000_000));
    }
}
