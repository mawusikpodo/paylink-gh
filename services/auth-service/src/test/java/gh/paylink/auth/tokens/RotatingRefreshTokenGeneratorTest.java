package gh.paylink.auth.tokens;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.security.oauth2.server.authorization.token.DefaultOAuth2TokenContext;

class RotatingRefreshTokenGeneratorTest {

    private static final Instant NOW = Instant.parse("2026-12-11T08:00:00Z");

    private final RotatingRefreshTokenGenerator generator =
            new RotatingRefreshTokenGenerator(Clock.fixed(NOW, ZoneOffset.UTC));

    private final RegisteredClient publicClient = RegisteredClient.withId("web")
            .clientId("paylink-web")
            .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
            .redirectUri("http://localhost:5173/callback")
            .tokenSettings(TokenSettings.builder().refreshTokenTimeToLive(Duration.ofHours(8)).build())
            .build();

    @Test
    void givesAPublicClientARefreshTokenForTheFullLifetimeAtLogin() {
        OAuth2RefreshToken token = generator.generate(context(publicClient, OAuth2TokenType.REFRESH_TOKEN, null));

        assertThat(token).isNotNull();
        assertThat(token.getIssuedAt()).isEqualTo(NOW);
        assertThat(token.getExpiresAt()).isEqualTo(NOW.plus(Duration.ofHours(8)));
        assertThat(token.getTokenValue()).hasSizeGreaterThanOrEqualTo(128);
    }

    @Test
    void aRotatedTokenKeepsTheLoginsExpiry() {
        Instant loginExpiry = NOW.plus(Duration.ofHours(2));
        OAuth2Authorization current = OAuth2Authorization.withRegisteredClient(publicClient)
                .principalName("+233241234567")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .refreshToken(new OAuth2RefreshToken("old", NOW.minus(Duration.ofHours(6)), loginExpiry))
                .build();

        OAuth2RefreshToken token = generator.generate(context(publicClient, OAuth2TokenType.REFRESH_TOKEN, current));

        assertThat(token.getExpiresAt()).isEqualTo(loginExpiry);
        assertThat(token.getTokenValue()).isNotEqualTo("old");
    }

    @Test
    void makesNothingButRefreshTokens() {
        assertThat(generator.generate(context(publicClient, OAuth2TokenType.ACCESS_TOKEN, null))).isNull();
    }

    @Test
    void givesNoneToAClientWithoutTheRefreshGrant() {
        RegisteredClient service = RegisteredClient.withId("svc")
                .clientId("transfer-service")
                .clientSecret("{noop}x")
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .build();

        assertThat(generator.generate(context(service, OAuth2TokenType.REFRESH_TOKEN, null))).isNull();
    }

    private static DefaultOAuth2TokenContext context(RegisteredClient client, OAuth2TokenType type,
                                                     OAuth2Authorization authorization) {
        DefaultOAuth2TokenContext.Builder builder = DefaultOAuth2TokenContext.builder()
                .registeredClient(client)
                .tokenType(type)
                .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN);
        if (authorization != null) {
            builder.authorization(authorization);
        }
        return builder.build();
    }
}
