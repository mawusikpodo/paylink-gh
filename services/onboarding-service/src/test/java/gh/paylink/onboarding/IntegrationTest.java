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
        "spring.security.oauth2.client.registration.account-service.client-secret=" + Containers.ONBOARDING_SERVICE_SECRET,
        "paylink.onboarding.otp.key=" + Containers.OTP_KEY})
@Import(TestSupport.class)
public abstract class IntegrationTest {

    @Autowired
    protected TestSupport.MovableClock clock;

    @Autowired
    protected TestSupport.SentCodes sentCodes;

    @Autowired
    private gh.paylink.onboarding.service.SignupService signupService;

    /** Signs up and verifies a new customer. Returns their login id: the {@code sub} of their tokens. */
    protected java.util.UUID verifiedCustomer(String fullName, String phoneNumber) {
        java.util.UUID signup = signupService.start(fullName, phoneNumber).getId();
        return signupService.verify(signup, sentCodes.codeFor(signup), "correct-horse-battery").getAuthUserId();
    }

    /** Selfies written during the run; one directory for every test context. */
    private static final java.nio.file.Path DOCUMENTS = documentsDir();

    protected static final gh.paylink.common.security.TestTokens TOKENS = Containers.TOKENS;

    @DynamicPropertySource
    static void containers(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", Containers.POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", Containers.POSTGRES::getUsername);
        registry.add("spring.datasource.password", Containers.POSTGRES::getPassword);
        registry.add("paylink.onboarding.auth-service.url", Containers::authServiceUrl);
        registry.add("paylink.onboarding.account-service.url", Containers::accountServiceUrl);
        registry.add("paylink.onboarding.documents.dir", () -> DOCUMENTS.toString());
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", () -> Containers.authServiceUrl() + "/oauth2/jwks");
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> Containers.ISSUER);
        registry.add("spring.security.oauth2.client.provider.paylink-auth.token-uri",
                () -> Containers.authServiceUrl() + "/oauth2/token");
    }

    private static java.nio.file.Path documentsDir() {
        try {
            return java.nio.file.Files.createTempDirectory("onboarding-documents-it");
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    /** A Ghana Card number no other test uses. */
    protected static String newGhanaCard() {
        return "GHA-" + String.format("%09d", ThreadLocalRandom.current().nextInt(1_000_000_000)) + "-"
                + ThreadLocalRandom.current().nextInt(10);
    }

    /** A number no other test uses, so resend limits never cross tests. */
    protected static String newPhoneNumber() {
        return "+2332" + String.format("%08d", ThreadLocalRandom.current().nextInt(100_000_000));
    }
}
