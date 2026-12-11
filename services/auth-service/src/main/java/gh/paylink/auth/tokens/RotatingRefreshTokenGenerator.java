package gh.paylink.auth.tokens;

import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import org.springframework.security.crypto.keygen.Base64StringKeyGenerator;
import org.springframework.security.crypto.keygen.StringKeyGenerator;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;

/**
 * Refresh tokens for every client allowed the refresh_token grant, public clients included.
 *
 * <p>Spring Authorization Server's own generator never gives a public client a refresh token.
 * PayLink does, for {@code paylink-web} (ADR 003, amended 2026-12-11), on two conditions RFC 9700
 * section 4.14.2 asks for: the token rotates on every use (the client's {@code reuseRefreshTokens}
 * is false, so the old one stops working), and it expires. A rotated token keeps the first one's
 * expiry, so a login lasts at most the refresh-token lifetime however often the app refreshes.
 */
public class RotatingRefreshTokenGenerator implements OAuth2TokenGenerator<OAuth2RefreshToken> {

    private final StringKeyGenerator keys = new Base64StringKeyGenerator(Base64.getUrlEncoder().withoutPadding(), 96);
    private final Clock clock;

    public RotatingRefreshTokenGenerator(Clock clock) {
        this.clock = clock;
    }

    @Override
    public OAuth2RefreshToken generate(OAuth2TokenContext context) {
        if (!OAuth2TokenType.REFRESH_TOKEN.equals(context.getTokenType())
                || !context.getRegisteredClient().getAuthorizationGrantTypes().contains(AuthorizationGrantType.REFRESH_TOKEN)) {
            return null;
        }
        Instant now = clock.instant();
        Instant expiresAt = now.plus(context.getRegisteredClient().getTokenSettings().getRefreshTokenTimeToLive());
        Instant loginExpiry = currentExpiry(context.getAuthorization());
        if (loginExpiry != null && loginExpiry.isBefore(expiresAt)) {
            expiresAt = loginExpiry;
        }
        return new OAuth2RefreshToken(keys.generateKey(), now, expiresAt);
    }

    private static Instant currentExpiry(OAuth2Authorization authorization) {
        if (authorization == null || authorization.getRefreshToken() == null) {
            return null;
        }
        return authorization.getRefreshToken().getToken().getExpiresAt();
    }
}
