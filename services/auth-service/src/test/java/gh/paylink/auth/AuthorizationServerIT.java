package gh.paylink.auth;

import static org.assertj.core.api.Assertions.assertThat;

import gh.paylink.auth.clients.ClientRegistrar;
import gh.paylink.common.correlation.CorrelationId;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

/** The #20 acceptance criteria, over real HTTP as curl would do them. */
class AuthorizationServerIT extends IntegrationTest {

    private static final ParameterizedTypeReference<Map<String, Object>> JSON = new ParameterizedTypeReference<>() {
    };

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ClientRegistrar registrar;

    private RestClient http;

    @BeforeEach
    void client() {
        http = RestClient.builder()
                .baseUrl("http://127.0.0.1:" + port)
                .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> { })
                .build();
    }

    @Test
    void aServiceGetsASignedAccessTokenWithClientCredentials() {
        ResponseEntity<Map<String, Object>> response = token("transfer-service", TRANSFER_SECRET, "internal.postings");

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        Map<String, Object> body = response.getBody();
        assertThat(body).containsEntry("token_type", "Bearer").containsEntry("scope", "internal.postings");
        assertThat(((Number) body.get("expires_in")).longValue()).isBetween(899L, 900L);
        assertThat(body).doesNotContainKey("refresh_token");

        Jwt jwt = verifiedWithPublishedKeys((String) body.get("access_token"));
        assertThat(jwt.getSubject()).isEqualTo("transfer-service");
        assertThat(jwt.getIssuer()).hasToString(ISSUER);
        assertThat(jwt.getAudience()).containsExactly("transfer-service");
        assertThat(jwt.getClaimAsStringList("scope")).containsExactly("internal.postings");
        assertThat(Duration.between(jwt.getIssuedAt(), jwt.getExpiresAt())).isEqualTo(Duration.ofMinutes(15));
        assertThat(jwt.getHeaders()).containsEntry("alg", "RS256").containsKey("kid");
    }

    /** #50, #51: transfer-service asks for a token per rail; each carries only that rail's scope. */
    @Test
    void transferServiceGetsATokenForEachRail() {
        for (String rail : new String[] {"momo", "ghipss"}) {
            ResponseEntity<Map<String, Object>> response = token("transfer-service", TRANSFER_SECRET, rail);

            assertThat(response.getStatusCode().value()).isEqualTo(200);
            Jwt jwt = verifiedWithPublishedKeys((String) response.getBody().get("access_token"));
            assertThat(jwt.getClaimAsStringList("scope")).containsExactly(rail);
            assertThat(token("onboarding-service", ONBOARDING_SECRET, rail).getStatusCode().value()).isEqualTo(400);
        }
    }

    /** #31: a partner's token says it is a partner, and carries only the partner scope. */
    @Test
    void aPartnerGetsATokenWithThePartnerRole() {
        ResponseEntity<Map<String, Object>> response = token("demo-partner", PARTNER_SECRET, "accounts.lookup");

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        Jwt jwt = verifiedWithPublishedKeys((String) response.getBody().get("access_token"));
        assertThat(jwt.getSubject()).isEqualTo("demo-partner");
        assertThat(jwt.getClaimAsStringList("roles")).containsExactly("PARTNER");
        assertThat(jwt.getClaimAsStringList("scope")).containsExactly("accounts.lookup");
    }

    @Test
    void aPartnerCannotAskForAnInternalScope() {
        assertThat(token("demo-partner", PARTNER_SECRET, "accounts.write").getBody()).containsEntry("error", "invalid_scope");
    }

    @Test
    void serviceTokensCarryNoRoles() {
        Jwt jwt = verifiedWithPublishedKeys((String) token("transfer-service", TRANSFER_SECRET, null).getBody().get("access_token"));
        assertThat(jwt.hasClaim("roles")).isFalse();
    }

    @Test
    void aWrongSecretIsRefused() {
        ResponseEntity<Map<String, Object>> response = token("transfer-service", "wrong-" + TRANSFER_SECRET, null);

        assertThat(response.getStatusCode().value()).isEqualTo(401);
        assertThat(response.getBody()).containsEntry("error", "invalid_client");
    }

    @Test
    void aScopeTheClientWasNotGivenIsRefused() {
        ResponseEntity<Map<String, Object>> response = token("transfer-service", TRANSFER_SECRET, "users.write");

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getBody()).containsEntry("error", "invalid_scope");
    }

    @Test
    void jwksPublishesOnlyThePublicKey() {
        Map<String, Object> jwks = http.get().uri("/oauth2/jwks").retrieve().body(JSON);

        @SuppressWarnings("unchecked")
        var keys = (java.util.List<Map<String, Object>>) jwks.get("keys");
        assertThat(keys).singleElement().satisfies(key -> assertThat(key)
                .containsEntry("kty", "RSA").containsEntry("use", "sig").containsKey("kid")
                .containsKeys("n", "e").doesNotContainKeys("d", "p", "q"));
    }

    @Test
    void openIdDiscoveryNamesTheIssuerAndEndpoints() {
        Map<String, Object> config = http.get().uri("/.well-known/openid-configuration").retrieve().body(JSON);

        assertThat(config)
                .containsEntry("issuer", ISSUER)
                .containsEntry("jwks_uri", ISSUER + "/oauth2/jwks")
                .containsEntry("token_endpoint", ISSUER + "/oauth2/token");
    }

    @Test
    void healthIsOpenAndOtherPagesAreNot() {
        assertThat(http.get().uri("/actuator/health").retrieve().toBodilessEntity().getStatusCode().value())
                .isEqualTo(200);
        assertThat(http.get().uri("/actuator/env").retrieve().toBodilessEntity().getStatusCode().value())
                .isIn(302, 401, 403);
    }

    @Test
    void tokenResponsesCarryACorrelationId() {
        assertThat(token("transfer-service", TRANSFER_SECRET, null).getHeaders().getFirst(CorrelationId.HEADER))
                .isNotBlank();
    }

    @Test
    void clientsAreStoredInTheDatabaseWithHashedSecretsAndRegisteringAgainAddsNoRow() {
        registrar.afterPropertiesSet();

        assertThat(jdbc.queryForList("SELECT client_id FROM oauth2_registered_client ORDER BY client_id", String.class))
                .containsExactly("demo-partner", "notification-service", "onboarding-service", "paylink-web",
                        "transfer-service");
        assertThat(jdbc.queryForList("SELECT client_secret FROM oauth2_registered_client WHERE client_secret IS NOT NULL",
                String.class))
                .allSatisfy(secret -> assertThat(secret).startsWith("{bcrypt}$2"))
                .doesNotContain(TRANSFER_SECRET, ONBOARDING_SECRET, PARTNER_SECRET);
        assertThat(token("transfer-service", TRANSFER_SECRET, null).getStatusCode().value()).isEqualTo(200);
    }

    private ResponseEntity<Map<String, Object>> token(String clientId, String secret, String scope) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        if (scope != null) {
            form.add("scope", scope);
        }
        return http.post().uri("/oauth2/token")
                .headers(h -> h.setBasicAuth(clientId, secret))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .toEntity(JSON);
    }

    /** Checks the signature against /oauth2/jwks, the way every resource server will. */
    private Jwt verifiedWithPublishedKeys(String token) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri("http://127.0.0.1:" + port + "/oauth2/jwks").build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(ISSUER));
        return decoder.decode(token);
    }
}
