package gh.paylink.auth.tokens;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.InMemoryRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

class PublicClientRefreshAuthenticationTest {

    private final PublicClientRefreshAuthenticationConverter converter =
            new PublicClientRefreshAuthenticationConverter("/oauth2/token", "/oauth2/revoke");

    private final RegisteredClient web = RegisteredClient.withId("web")
            .clientId("paylink-web")
            .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
            .redirectUri("http://localhost:5173/callback")
            .build();
    private final RegisteredClient service = RegisteredClient.withId("svc")
            .clientId("transfer-service")
            .clientSecret("{noop}secret")
            .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
            .build();
    private final PublicClientRefreshAuthenticationProvider provider =
            new PublicClientRefreshAuthenticationProvider(new InMemoryRegisteredClientRepository(web, service));

    @Test
    void recognisesARefreshWithOnlyAClientId() {
        Authentication result = converter.convert(post("/oauth2/token", "grant_type", "refresh_token", "client_id", "paylink-web"));

        assertThat(result).isInstanceOfSatisfying(OAuth2ClientAuthenticationToken.class, token -> {
            assertThat(token.getPrincipal()).isEqualTo("paylink-web");
            assertThat(token.getClientAuthenticationMethod()).isEqualTo(ClientAuthenticationMethod.NONE);
        });
    }

    @Test
    void recognisesARevocationWithOnlyAClientId() {
        assertThat(converter.convert(post("/oauth2/revoke", "token", "abc", "client_id", "paylink-web"))).isNotNull();
    }

    @Test
    void leavesEverythingElseToTheStandardConverters() {
        assertThat(converter.convert(post("/oauth2/token", "grant_type", "authorization_code", "client_id", "paylink-web")))
                .as("the PKCE code exchange").isNull();
        assertThat(converter.convert(post("/oauth2/introspect", "token", "abc", "client_id", "paylink-web")))
                .as("introspection").isNull();
        assertThat(converter.convert(post("/oauth2/token", "grant_type", "refresh_token")))
                .as("no client id").isNull();
        assertThat(converter.convert(post("/oauth2/token", "grant_type", "refresh_token",
                "client_id", "transfer-service", "client_secret", "x")))
                .as("a confidential client").isNull();

        MockHttpServletRequest basic = post("/oauth2/token", "grant_type", "refresh_token", "client_id", "paylink-web");
        basic.addHeader("Authorization", "Basic eDp5");
        assertThat(converter.convert(basic)).as("HTTP Basic").isNull();

        MockHttpServletRequest twoIds = post("/oauth2/token", "grant_type", "refresh_token", "client_id", "paylink-web");
        twoIds.addParameter("client_id", "other");
        assertThat(converter.convert(twoIds)).as("two client ids").isNull();
    }

    @Test
    void acceptsAPublicClientAllowedToRefresh() {
        Authentication result = provider.authenticate(converter.convert(
                post("/oauth2/token", "grant_type", "refresh_token", "client_id", "paylink-web")));

        assertThat(result.isAuthenticated()).isTrue();
        assertThat(((OAuth2ClientAuthenticationToken) result).getRegisteredClient().getClientId()).isEqualTo("paylink-web");
    }

    @Test
    void refusesAConfidentialClientTryingToSkipItsSecret() {
        Authentication request = converter.convert(
                post("/oauth2/token", "grant_type", "refresh_token", "client_id", "transfer-service"));

        assertThatThrownBy(() -> provider.authenticate(request))
                .isInstanceOfSatisfying(OAuth2AuthenticationException.class,
                        e -> assertThat(e.getError().getErrorCode()).isEqualTo("invalid_client"));
    }

    @Test
    void refusesAnUnknownClient() {
        Authentication request = converter.convert(
                post("/oauth2/token", "grant_type", "refresh_token", "client_id", "nobody"));

        assertThatThrownBy(() -> provider.authenticate(request)).isInstanceOf(OAuth2AuthenticationException.class);
    }

    @Test
    void ignoresPublicClientTokensFromOtherConverters() {
        OAuth2ClientAuthenticationToken pkce = new OAuth2ClientAuthenticationToken("paylink-web",
                ClientAuthenticationMethod.NONE, null, Map.of("code_verifier", "v"));

        assertThat(provider.authenticate(pkce)).isNull();
    }

    private static MockHttpServletRequest post(String path, String... params) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        request.setServletPath(path);
        for (int i = 0; i < params.length; i += 2) {
            request.addParameter(params[i], params[i + 1]);
        }
        return request;
    }
}
