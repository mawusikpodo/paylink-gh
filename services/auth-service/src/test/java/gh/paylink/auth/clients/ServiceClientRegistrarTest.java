package gh.paylink.auth.clients;

import static org.assertj.core.api.Assertions.assertThat;

import gh.paylink.auth.config.AuthProperties.ServiceClient;
import java.time.Duration;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat;

class ServiceClientRegistrarTest {

    private final RegisteredClient client = ServiceClientRegistrar.toRegisteredClient(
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
