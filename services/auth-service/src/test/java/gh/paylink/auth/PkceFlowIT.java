package gh.paylink.auth;

import static org.assertj.core.api.Assertions.assertThat;

import gh.paylink.auth.users.UserAccount;
import gh.paylink.auth.users.UserRepository;
import gh.paylink.auth.users.UserService;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import tools.jackson.databind.json.JsonMapper;

/**
 * The web app's login, as a browser does it: Authorization Code with PKCE, the login form, the
 * code exchange without a secret, then refresh-token rotation and logout (#21, ADR 003).
 */
class PkceFlowIT extends IntegrationTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String PASSWORD = "customer-password";

    @LocalServerPort
    private int port;

    @Autowired
    private UserService userService;

    @Autowired
    private UserRepository users;

    @Autowired
    private JdbcTemplate jdbc;

    private Browser browser;
    private UserAccount customer;
    private String verifier;

    @BeforeEach
    void setUp() {
        browser = new Browser(port);
        customer = userService.createCustomer(randomPhone(), PASSWORD);
        verifier = randomVerifier();
    }

    @Test
    void fullPkceFlowGivesATokenWithTheUsersIdAndRoles() {
        Map<String, Object> tokens = logInAndExchange(customer.username(), PASSWORD);

        assertThat(tokens).containsEntry("token_type", "Bearer").containsKeys("refresh_token", "id_token");
        assertThat(((Number) tokens.get("expires_in")).longValue()).isBetween(899L, 900L);

        Jwt access = verified((String) tokens.get("access_token"));
        assertThat(access.getSubject()).isEqualTo(customer.id().toString());
        assertThat(access.getClaimAsStringList("roles")).containsExactly("CUSTOMER");
        assertThat(access.getAudience()).containsExactly(WEB_CLIENT);
        assertThat(access.getClaimAsStringList("scope")).containsExactlyInAnyOrder("openid", "profile");
        assertThat(Duration.between(access.getIssuedAt(), access.getExpiresAt())).isEqualTo(Duration.ofMinutes(15));
        assertThat(access.getClaims().values()).as("no phone number in the token")
                .noneMatch(value -> String.valueOf(value).contains(customer.username()));

        Jwt id = verified((String) tokens.get("id_token"));
        assertThat(id.getSubject()).isEqualTo(customer.id().toString());
    }

    @Test
    void anAdminGetsTheAdminRole() {
        Jwt access = verified((String) logInAndExchange(ADMIN_USERNAME, ADMIN_PASSWORD).get("access_token"));

        assertThat(access.getClaimAsStringList("roles")).containsExactly("ADMIN");
    }

    @Test
    void refreshTokensRotateAndTheOldOneStopsWorking() {
        String first = (String) logInAndExchange(customer.username(), PASSWORD).get("refresh_token");

        HttpResponse<String> refreshed = refresh(first);
        assertThat(refreshed.statusCode()).isEqualTo(200);
        Map<String, Object> body = json(refreshed);
        String second = (String) body.get("refresh_token");
        assertThat(second).isNotBlank().isNotEqualTo(first);
        assertThat(verified((String) body.get("access_token")).getSubject()).isEqualTo(customer.id().toString());

        assertThat(refresh(first)).satisfies(replay -> {
            assertThat(replay.statusCode()).isEqualTo(400);
            assertThat(json(replay)).containsEntry("error", "invalid_grant");
        });
        assertThat(refresh(second).statusCode()).isEqualTo(200);
    }

    @Test
    void rotationNeverExtendsTheLogin() {
        String first = (String) logInAndExchange(customer.username(), PASSWORD).get("refresh_token");
        Timestamp loginExpiry = refreshExpiry();

        refresh(first);

        assertThat(refreshExpiry()).isEqualTo(loginExpiry);
    }

    @Test
    void aDisabledUserCannotRefresh() {
        String refreshToken = (String) logInAndExchange(customer.username(), PASSWORD).get("refresh_token");
        users.setEnabled(customer.id(), false);

        HttpResponse<String> response = refresh(refreshToken);

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(json(response)).containsEntry("error", "invalid_grant");
    }

    @Test
    void logoutRevokesTheRefreshToken() {
        String refreshToken = (String) logInAndExchange(customer.username(), PASSWORD).get("refresh_token");

        HttpResponse<String> revoked = browser.postForm("/oauth2/revoke",
                Map.of("token", refreshToken, "token_type_hint", "refresh_token", "client_id", WEB_CLIENT));

        assertThat(revoked.statusCode()).isEqualTo(200);
        assertThat(refresh(refreshToken).statusCode()).isEqualTo(400);
    }

    @Test
    void aWrongCodeVerifierIsRefused() {
        String code = authorizationCode(customer.username(), PASSWORD);
        verifier = randomVerifier();

        HttpResponse<String> response = exchange(code);

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(json(response)).containsEntry("error", "invalid_grant");
    }

    @Test
    void anAuthorizationRequestWithoutPkceIsRefused() {
        browser.logIn(customer.username(), PASSWORD);

        HttpResponse<String> response = browser.get("/oauth2/authorize?response_type=code&client_id=" + WEB_CLIENT
                + "&redirect_uri=" + REDIRECT_URI + "&scope=openid&state=s1");

        assertThat(Browser.queryParam(Browser.location(response), "error")).isEqualTo("invalid_request");
        assertThat(Browser.queryParam(Browser.location(response), "code")).isNull();
    }

    @Test
    void anUnregisteredRedirectUriGetsNoRedirect() {
        browser.logIn(customer.username(), PASSWORD);

        HttpResponse<String> response = browser.get(authorizeUrl().replace(REDIRECT_URI, "http://evil.example/callback"));

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.headers().firstValue("Location")).isEmpty();
    }

    @Test
    void aWrongPasswordGoesBackToTheLoginPage() {
        browser.get(authorizeUrl());

        HttpResponse<String> response = browser.logIn(customer.username(), "not-the-password");

        assertThat(Browser.location(response)).endsWith("/login?error");
    }

    @Test
    void theTokenEndpointAllowsTheWebOriginOnly() {
        assertThat(preflight("http://localhost:5173")).isEqualTo("http://localhost:5173");
        assertThat(preflight("http://evil.example")).isNull();
    }

    private Map<String, Object> logInAndExchange(String username, String password) {
        HttpResponse<String> response = exchange(authorizationCode(username, password));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return json(response);
    }

    /** authorize -> login page -> log in -> back to authorize -> redirect with the code. */
    private String authorizationCode(String username, String password) {
        HttpResponse<String> toLogin = browser.get(authorizeUrl());
        assertThat(Browser.location(toLogin)).endsWith("/login");

        HttpResponse<String> loggedIn = browser.logIn(username, password);
        String back = Browser.location(loggedIn);
        assertThat(back).contains("/oauth2/authorize");

        String callback = Browser.location(browser.get(back));
        assertThat(callback).startsWith(REDIRECT_URI);
        assertThat(Browser.queryParam(callback, "state")).isEqualTo("state-123");
        return Browser.queryParam(callback, "code");
    }

    private HttpResponse<String> exchange(String code) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "authorization_code");
        form.put("code", code);
        form.put("redirect_uri", REDIRECT_URI);
        form.put("client_id", WEB_CLIENT);
        form.put("code_verifier", verifier);
        return browser.postForm("/oauth2/token", form);
    }

    private HttpResponse<String> refresh(String refreshToken) {
        return browser.postForm("/oauth2/token",
                Map.of("grant_type", "refresh_token", "refresh_token", refreshToken, "client_id", WEB_CLIENT));
    }

    private String authorizeUrl() {
        return "/oauth2/authorize?response_type=code&client_id=" + WEB_CLIENT
                + "&redirect_uri=" + REDIRECT_URI
                + "&scope=openid%20profile&state=state-123"
                + "&code_challenge=" + challenge(verifier) + "&code_challenge_method=S256";
    }

    private Timestamp refreshExpiry() {
        return jdbc.queryForObject("""
                SELECT a.refresh_token_expires_at FROM oauth2_authorization a
                WHERE a.principal_name = ? AND a.refresh_token_value IS NOT NULL""",
                Timestamp.class, customer.username());
    }

    private String preflight(String origin) {
        try {
            var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + port + "/oauth2/token"))
                    .method("OPTIONS", java.net.http.HttpRequest.BodyPublishers.noBody())
                    .header("Origin", origin)
                    .header("Access-Control-Request-Method", "POST")
                    .build();
            return java.net.http.HttpClient.newHttpClient()
                    .send(request, HttpResponse.BodyHandlers.discarding())
                    .headers().firstValue("Access-Control-Allow-Origin").orElse(null);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private Jwt verified(String token) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri("http://127.0.0.1:" + port + "/oauth2/jwks").build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(ISSUER));
        return decoder.decode(token);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> json(HttpResponse<String> response) {
        return JSON.readValue(response.body(), Map.class);
    }

    private static String randomVerifier() {
        byte[] bytes = new byte[48];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String challenge(String verifier) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String randomPhone() {
        return "+2332" + String.format("%08d", ThreadLocalRandom.current().nextInt(100_000_000));
    }
}
