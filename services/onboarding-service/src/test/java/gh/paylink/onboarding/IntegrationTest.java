package gh.paylink.onboarding;

import java.util.concurrent.ThreadLocalRandom;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Base for integration tests: onboarding-service against real Postgres and auth-service. */
@SpringBootTest(properties = {
        "server.address=127.0.0.1",
        // Never the developer's deploy/.env.
        "spring.config.import=",
        "spring.security.oauth2.client.registration.auth-service.client-secret=" + Containers.ONBOARDING_SERVICE_SECRET,
        "paylink.onboarding.otp.key=" + Containers.OTP_KEY})
@Import(TestSupport.class)
public abstract class IntegrationTest {

    @Autowired
    protected TestSupport.MovableClock clock;

    @Autowired
    protected TestSupport.SentCodes sentCodes;

    @DynamicPropertySource
    static void containers(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", Containers.POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", Containers.POSTGRES::getUsername);
        registry.add("spring.datasource.password", Containers.POSTGRES::getPassword);
        registry.add("paylink.onboarding.auth-service.url", Containers::authServiceUrl);
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", () -> Containers.authServiceUrl() + "/oauth2/jwks");
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> Containers.ISSUER);
        registry.add("spring.security.oauth2.client.provider.paylink-auth.token-uri",
                () -> Containers.authServiceUrl() + "/oauth2/token");
    }

    /** A number no other test uses, so resend limits never cross tests. */
    protected static String newPhoneNumber() {
        return "+2332" + String.format("%08d", ThreadLocalRandom.current().nextInt(100_000_000));
    }
}
