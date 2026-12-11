package gh.paylink.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;

class PayLinkAuthoritiesTest {

    private final TestTokens tokens = TestTokens.generate();
    private final JwtDecoder decoder = tokens.decoder();

    @Test
    void userTokensGiveRolesAndScopes() {
        UUID userId = UUID.randomUUID();

        var authentication = PayLinkAuthorities.authenticationConverter()
                .convert(decoder.decode(tokens.user(userId, "CUSTOMER", "ADMIN")));

        assertThat(authentication.getName()).isEqualTo(userId.toString());
        assertThat(granted(authentication))
                .containsExactlyInAnyOrder("ROLE_CUSTOMER", "ROLE_ADMIN", "SCOPE_openid", "SCOPE_profile");
    }

    @Test
    void serviceTokensGiveScopesOnly() {
        var authentication = PayLinkAuthorities.authenticationConverter()
                .convert(decoder.decode(tokens.service("transfer-service", "internal.postings")));

        assertThat(authentication.getName()).isEqualTo("transfer-service");
        assertThat(granted(authentication)).containsExactly("SCOPE_internal.postings");
    }

    /** Spring Security 7 adds FACTOR_* authorities (how the user authenticated); not ours to test. */
    private static java.util.List<String> granted(org.springframework.security.core.Authentication authentication) {
        return authentication.getAuthorities().stream().map(GrantedAuthority::getAuthority)
                .filter(authority -> !authority.startsWith("FACTOR_"))
                .toList();
    }
}
