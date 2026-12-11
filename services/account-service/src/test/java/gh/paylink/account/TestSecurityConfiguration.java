package gh.paylink.account;

import gh.paylink.common.security.TestTokens;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.security.oauth2.jwt.JwtDecoder;

/**
 * Replaces the JWKS lookup with {@link #TOKENS}' key, so tests send real signed tokens and the
 * whole check (signature, issuer, expiry, roles) runs. Talking to a real auth-service is tested in
 * transfer-service.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestSecurityConfiguration {

    public static final TestTokens TOKENS = TestTokens.generate();

    @Bean
    JwtDecoder jwtDecoder() {
        return TOKENS.decoder();
    }
}
