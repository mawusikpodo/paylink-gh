package gh.paylink.auth.sessions;

import static org.assertj.core.api.Assertions.assertThat;

import gh.paylink.auth.AuthServiceApplication;
import gh.paylink.auth.Browser;
import gh.paylink.auth.IntegrationTest;
import gh.paylink.auth.TestKeys;
import gh.paylink.auth.users.UserAccount;
import gh.paylink.auth.users.UserService;
import gh.paylink.common.testing.RedisWithUsers;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * #147: the login's sessions are in Redis, so a login can start on one auth-service pod and finish
 * on another, as it does when the pods roll. A second instance runs beside the test's own, on the
 * same Postgres and Redis.
 */
class SessionsIT extends IntegrationTest {

    private static final String PASSWORD = "customer-password";
    private static final String SESSIONS = "paylink:auth:session:sessions:";

    @LocalServerPort
    private int port;

    @Autowired
    private UserService userService;

    @Autowired
    private PostgreSQLContainer postgres;

    private final List<ConfigurableApplicationContext> others = new ArrayList<>();
    private UserAccount customer;
    private String verifier;

    @BeforeEach
    void setUp() {
        customer = userService.createCustomer("+2332" + String.format("%08d",
                ThreadLocalRandom.current().nextInt(100_000_000)), PASSWORD);
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
    }

    @AfterEach
    void stopOthers() {
        others.forEach(ConfigurableApplicationContext::close);
        others.clear();
    }

    @Test
    void aLoginStartedOnOneInstanceFinishesOnTheOther() {
        int other = startInstance(REDIS.port());
        Browser onThis = new Browser(port);
        Browser onOther = onThis.at(other);

        // This pod saves the authorization request and sends the browser to the login page...
        assertThat(Browser.location(onThis.get(authorizeUrl()))).endsWith("/login");
        // ...the other pod serves that page and its CSRF token...
        HttpResponse<String> page = onOther.get("/login");
        assertThat(page.statusCode()).isEqualTo(200);
        // ...this one checks the token and the password, and goes back to the saved request...
        HttpResponse<String> loggedIn = onThis.submitLogin(Browser.csrfToken(page.body()), customer.username(), PASSWORD);
        String back = Browser.location(loggedIn);
        assertThat(back).contains("/oauth2/authorize").doesNotContain("error");
        // ...which the other pod completes, with the login it never saw.
        String callback = Browser.location(onOther.get(onPort(back, other)));
        assertThat(callback).startsWith(REDIRECT_URI);

        HttpResponse<String> tokens = onThis.postForm("/oauth2/token", Map.of(
                "grant_type", "authorization_code", "code", Browser.queryParam(callback, "code"),
                "redirect_uri", REDIRECT_URI, "client_id", WEB_CLIENT, "code_verifier", verifier));
        assertThat(tokens.statusCode()).as(tokens.body()).isEqualTo(200);
        assertThat(tokens.body()).contains("access_token", "refresh_token");
    }

    @Test
    void sessionsAreKeptUnderAuthServicesPrefixAndExpireAfter15Minutes() throws Exception {
        Browser browser = new Browser(port);
        browser.get(authorizeUrl());

        String key = SESSIONS + sessionId(browser);
        long ttl = Long.parseLong(redis("PTTL", key));
        assertThat(ttl).as("milliseconds left").isBetween(890_000L, 900_000L);
    }

    @Test
    void aSessionThatCannotBeReadMeansANewLoginNotAnError() throws Exception {
        Browser browser = new Browser(port);
        browser.get(authorizeUrl());
        // As after an upgrade that changed a class's serial version: the saved request no longer reads.
        redis("HSET", SESSIONS + sessionId(browser), "sessionAttr:SPRING_SECURITY_SAVED_REQUEST", "not-java-serialization");

        HttpResponse<String> loggedIn = browser.logIn(customer.username(), PASSWORD);

        assertThat(loggedIn.statusCode()).isEqualTo(302);
        assertThat(Browser.location(loggedIn)).as("logged in; the saved request is gone")
                .doesNotContain("error").doesNotContain("/oauth2/authorize");
        String callback = Browser.location(browser.get(authorizeUrl()));
        assertThat(callback).as("the login itself was kept").startsWith(REDIRECT_URI);
    }

    @Test
    void withRedisDownALoginGets503AndTokensForServicesStillWork() throws Exception {
        int other = startInstance(closedPort());
        HttpClient http = HttpClient.newHttpClient();
        String base = "http://127.0.0.1:" + other;

        HttpResponse<String> page = http.send(HttpRequest.newBuilder(URI.create(base + "/login"))
                .header("Accept", "text/html").build(), HttpResponse.BodyHandlers.ofString());
        assertThat(page.statusCode()).isEqualTo(503);
        assertThat(page.headers().firstValue("Retry-After")).contains("60");
        assertThat(page.body()).contains("try again in a minute");

        HttpResponse<String> api = http.send(HttpRequest.newBuilder(URI.create(base + "/login")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(api.statusCode()).isEqualTo(503);
        assertThat(api.body()).contains("\"code\":\"SERVICE_UNAVAILABLE\"");

        String basic = Base64.getEncoder().encodeToString(
                ("transfer-service:" + TRANSFER_SECRET).getBytes(StandardCharsets.UTF_8));
        HttpResponse<String> token = http.send(HttpRequest.newBuilder(URI.create(base + "/oauth2/token"))
                .header("Authorization", "Basic " + basic)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("grant_type=client_credentials&scope=internal.postings"))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertThat(token.statusCode()).as(token.body()).isEqualTo(200);

        HttpResponse<String> jwks = http.send(HttpRequest.newBuilder(URI.create(base + "/oauth2/jwks")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(jwks.statusCode()).isEqualTo(200);
    }

    /** Another auth-service on the same Postgres, with sessions in the Redis on {@code redisPort}. */
    private int startInstance(int redisPort) {
        Map<String, Object> properties = new HashMap<>();
        properties.put("server.port", 0);
        properties.put("server.address", "127.0.0.1");
        properties.put("spring.config.import", "");
        properties.put("spring.security.oauth2.authorizationserver.issuer", ISSUER);
        properties.put("paylink.auth.clients.transfer-service.secret", TRANSFER_SECRET);
        properties.put("paylink.auth.clients.onboarding-service.secret", ONBOARDING_SECRET);
        properties.put("paylink.auth.clients.notification-service.secret", NOTIFICATION_SECRET);
        properties.put("paylink.auth.partners.demo-partner.secret", PARTNER_SECRET);
        properties.put("paylink.auth.admin.username", ADMIN_USERNAME);
        properties.put("paylink.auth.admin.password", ADMIN_PASSWORD);
        properties.put("paylink.auth.signing-key", TestKeys.rsaPemFile().toString());
        properties.put("spring.datasource.url", postgres.getJdbcUrl());
        properties.put("spring.datasource.username", postgres.getUsername());
        properties.put("spring.datasource.password", postgres.getPassword());
        properties.put("spring.data.redis.host", REDIS.getHost());
        properties.put("spring.data.redis.port", redisPort);
        properties.put("spring.data.redis.username", "auth-service");
        properties.put("spring.data.redis.password", RedisWithUsers.password("auth-service"));
        // As command-line arguments: they outrank application.yml, as the test's own properties do.
        String[] args = properties.entrySet().stream()
                .map(property -> "--" + property.getKey() + "=" + property.getValue())
                .toArray(String[]::new);
        ConfigurableApplicationContext context = new SpringApplicationBuilder(AuthServiceApplication.class).run(args);
        others.add(context);
        return context.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
    }

    private String authorizeUrl() {
        return "/oauth2/authorize?response_type=code&client_id=" + WEB_CLIENT
                + "&redirect_uri=" + REDIRECT_URI
                + "&scope=openid%20profile&state=state-123"
                + "&code_challenge=" + challenge(verifier) + "&code_challenge_method=S256";
    }

    /** Spring Session's cookie holds the session id, Base64-encoded. */
    private static String sessionId(Browser browser) {
        String cookie = browser.cookie("SESSION");
        assertThat(cookie).as("a SESSION cookie").isNotNull();
        return new String(Base64.getDecoder().decode(cookie), StandardCharsets.UTF_8);
    }

    private static String redis(String... command) throws Exception {
        List<String> args = new ArrayList<>(List.of("redis-cli", "--user", "auth-service",
                "--pass", RedisWithUsers.password("auth-service"), "--no-auth-warning"));
        args.addAll(List.of(command));
        return REDIS.execInContainer(args.toArray(String[]::new)).getStdout().strip();
    }

    private static String onPort(String url, int port) {
        return url.replaceFirst("^http://127\\.0\\.0\\.1:\\d+/", "http://127.0.0.1:" + port + "/");
    }

    private static int closedPort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static String challenge(String verifier) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
