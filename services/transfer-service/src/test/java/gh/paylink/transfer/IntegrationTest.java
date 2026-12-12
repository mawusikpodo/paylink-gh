package gh.paylink.transfer;

import gh.paylink.common.security.TestTokens;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Base for integration tests: transfer-service against real Postgres, auth-service and account-service. */
@SpringBootTest(properties = {
        "server.address=127.0.0.1",
        // Short enough that the "account-service hangs" test runs quickly.
        "paylink.account-service.read-timeout=2s",
        // Never the developer's deploy/.env.
        "spring.config.import=",
        // Inline, not dynamic, so a test class can swap it with @DynamicPropertySource.
        "spring.security.oauth2.client.registration.account-service.client-secret="
                + Containers.TRANSFER_SERVICE_SECRET,
        "spring.security.oauth2.client.registration.momo.client-secret=" + Containers.TRANSFER_SERVICE_SECRET,
        "spring.security.oauth2.client.registration.ghipss.client-secret=" + Containers.TRANSFER_SERVICE_SECRET,
        "paylink.rails.momo.webhook-secret=" + Containers.MOMO_WEBHOOK_SECRET})
public abstract class IntegrationTest {

    protected final AccountServiceApi accounts = new AccountServiceApi();

    protected static final TestTokens TOKENS = Containers.TOKENS;

    @DynamicPropertySource
    static void containers(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", Containers.POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", Containers.POSTGRES::getUsername);
        registry.add("spring.datasource.password", Containers.POSTGRES::getPassword);
        registry.add("paylink.account-service.url", Containers::accountServiceUrl);
        // Tokens: validated against the real auth-service's keys; transfer-service's own token is
        // fetched from it.
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", () -> Containers.authServiceUrl() + "/oauth2/jwks");
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> Containers.ISSUER);
        registry.add("spring.security.oauth2.client.provider.paylink-auth.token-uri",
                () -> Containers.authServiceUrl() + "/oauth2/token");
    }
}
