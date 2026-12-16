package gh.paylink.auth;

import gh.paylink.common.testing.RedisWithUsers;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * auth-service on a random port against real Postgres and Redis (the login's sessions, #147, with
 * the cluster's users), with a throwaway signing key and secrets.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1",
        "spring.config.import=",
        "spring.security.oauth2.authorizationserver.issuer=" + IntegrationTest.ISSUER,
        "paylink.auth.clients.transfer-service.secret=" + IntegrationTest.TRANSFER_SECRET,
        "paylink.auth.clients.onboarding-service.secret=" + IntegrationTest.ONBOARDING_SECRET,
        "paylink.auth.clients.notification-service.secret=" + IntegrationTest.NOTIFICATION_SECRET,
        "paylink.auth.partners.demo-partner.secret=" + IntegrationTest.PARTNER_SECRET,
        "paylink.auth.admin.username=" + IntegrationTest.ADMIN_USERNAME,
        "paylink.auth.admin.password=" + IntegrationTest.ADMIN_PASSWORD})
@Import(TestcontainersConfiguration.class)
public abstract class IntegrationTest {

    protected static final String ISSUER = "http://auth.paylink.test";
    protected static final String TRANSFER_SECRET = "transfer-service-test-secret-0123456789";
    protected static final String ONBOARDING_SECRET = "onboarding-service-test-secret-0123456789";
    protected static final String NOTIFICATION_SECRET = "notification-service-test-secret-0123456789";
    protected static final String PARTNER_SECRET = "demo-partner-test-secret-0123456789abcd";
    protected static final String ADMIN_USERNAME = "ops@paylink.test";
    protected static final String ADMIN_PASSWORD = "admin-test-password";
    protected static final String WEB_CLIENT = "paylink-web";
    protected static final String REDIRECT_URI = "http://localhost:5173/callback";

    /** One Redis for every test class, started once. */
    protected static final RedisWithUsers REDIS = new RedisWithUsers();

    static {
        REDIS.start();
    }

    @DynamicPropertySource
    static void signingKey(DynamicPropertyRegistry registry) {
        registry.add("paylink.auth.signing-key", () -> TestKeys.rsaPemFile().toString());
    }

    @DynamicPropertySource
    static void redis(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", REDIS::port);
        registry.add("spring.data.redis.username", () -> "auth-service");
        registry.add("spring.data.redis.password", () -> RedisWithUsers.password("auth-service"));
    }
}
