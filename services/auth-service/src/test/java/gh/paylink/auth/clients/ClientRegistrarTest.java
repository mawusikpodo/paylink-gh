package gh.paylink.auth.clients;

import static org.assertj.core.api.Assertions.assertThat;

import gh.paylink.auth.config.AuthProperties.ServiceClient;
import gh.paylink.auth.config.AuthProperties.WebClient;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat;

class ClientRegistrarTest {

    @Nested
    class ServiceClients {

        private final RegisteredClient client = ClientRegistrar.serviceClient(
                "row-id", "transfer-service",
                new ServiceClient("s".repeat(32), Set.of("internal.postings")),
                "{bcrypt}hash", Duration.ofMinutes(15));

        @Test
        void mayOnlyUseClientCredentialsWithHttpBasic() {
            assertThat(client.getAuthorizationGrantTypes()).containsExactly(AuthorizationGrantType.CLIENT_CREDENTIALS);
            assertThat(client.getClientAuthenticationMethods())
                    .containsExactly(ClientAuthenticationMethod.CLIENT_SECRET_BASIC);
            assertThat(client.getRedirectUris()).isEmpty();
        }

        @Test
        void getsOnlyItsConfiguredScopes() {
            assertThat(client.getScopes()).containsExactly("internal.postings");
        }

        @Test
        void issuesSelfContainedJwtsForTheConfiguredLifetime() {
            assertThat(client.getTokenSettings().getAccessTokenFormat()).isEqualTo(OAuth2TokenFormat.SELF_CONTAINED);
            assertThat(client.getTokenSettings().getAccessTokenTimeToLive()).isEqualTo(Duration.ofMinutes(15));
        }

        @Test
        void storesTheEncodedSecretNeverTheRawOne() {
            assertThat(client.getId()).isEqualTo("row-id");
            assertThat(client.getClientId()).isEqualTo("transfer-service");
            assertThat(client.getClientSecret()).isEqualTo("{bcrypt}hash");
        }
    }

    @Nested
    class WebApp {

        private final RegisteredClient client = ClientRegistrar.webClient("row-id",
                new WebClient("paylink-web", List.of(URI.create("http://localhost:5173/callback")),
                        List.of(URI.create("http://localhost:5173/")), "http://localhost:5173"),
                Duration.ofMinutes(15), Duration.ofHours(8));

        @Test
        void isAPublicClientWithoutASecret() {
            assertThat(client.getClientAuthenticationMethods()).containsExactly(ClientAuthenticationMethod.NONE);
            assertThat(client.getClientSecret()).isNull();
        }

        @Test
        void usesAuthorizationCodeWithPkceAndRefreshTokensOnly() {
            assertThat(client.getAuthorizationGrantTypes()).containsExactlyInAnyOrder(
                    AuthorizationGrantType.AUTHORIZATION_CODE, AuthorizationGrantType.REFRESH_TOKEN);
            assertThat(client.getClientSettings().isRequireProofKey()).isTrue();
            assertThat(client.getClientSettings().isRequireAuthorizationConsent()).isFalse();
        }

        @Test
        void redirectsOnlyToItsExactUris() {
            assertThat(client.getRedirectUris()).containsExactly("http://localhost:5173/callback");
            assertThat(client.getPostLogoutRedirectUris()).containsExactly("http://localhost:5173/");
        }

        @Test
        void accessTokensLast15MinutesAndRefreshTokensRotate() {
            assertThat(client.getTokenSettings().getAccessTokenTimeToLive()).isEqualTo(Duration.ofMinutes(15));
            assertThat(client.getTokenSettings().getRefreshTokenTimeToLive()).isEqualTo(Duration.ofHours(8));
            assertThat(client.getTokenSettings().isReuseRefreshTokens()).isFalse();
        }

        @Test
        void asksForOpenIdAndProfileOnly() {
            assertThat(client.getScopes()).containsExactlyInAnyOrder("openid", "profile");
        }
    }
}
