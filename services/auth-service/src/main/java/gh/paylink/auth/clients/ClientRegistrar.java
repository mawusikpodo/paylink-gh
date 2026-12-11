package gh.paylink.auth.clients;

import gh.paylink.auth.config.AuthProperties;
import gh.paylink.auth.config.AuthProperties.ServiceClient;
import gh.paylink.auth.config.AuthProperties.PartnerClient;
import gh.paylink.auth.config.AuthProperties.WebClient;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.oidc.OidcScopes;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.stereotype.Component;

/**
 * Writes the configured clients to {@code auth_db} at startup, before the server takes requests.
 * A client that already exists keeps its row id and gets the configured settings, so changing a
 * secret, scope or redirect URI is a config change and a restart.
 */
@Component
public class ClientRegistrar implements InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(ClientRegistrar.class);

    private final RegisteredClientRepository clients;
    private final PasswordEncoder passwordEncoder;
    private final AuthProperties properties;

    public ClientRegistrar(RegisteredClientRepository clients, PasswordEncoder passwordEncoder,
                           AuthProperties properties) {
        this.clients = clients;
        this.passwordEncoder = passwordEncoder;
        this.properties = properties;
    }

    @Override
    public void afterPropertiesSet() {
        for (Map.Entry<String, ServiceClient> entry : properties.clients().entrySet()) {
            String clientId = entry.getKey();
            clients.save(serviceClient(idFor(clientId), clientId, entry.getValue(),
                    passwordEncoder.encode(entry.getValue().secret()), properties.accessTokenTtl()));
            log.info("Service client {} registered with scopes {}", clientId, entry.getValue().scopes());
        }
        for (Map.Entry<String, PartnerClient> entry : properties.partners().entrySet()) {
            String clientId = entry.getKey();
            if (!entry.getValue().enabled()) {
                log.info("Partner client {} not registered: no secret set", clientId);
                continue;
            }
            clients.save(partnerClient(idFor(clientId), clientId, entry.getValue(),
                    passwordEncoder.encode(entry.getValue().secret()), properties.accessTokenTtl()));
            log.info("Partner client {} registered with scopes {}", clientId, entry.getValue().scopes());
        }
        WebClient web = properties.webClient();
        clients.save(webClient(idFor(web.clientId()), web, properties.accessTokenTtl(), properties.refreshTokenTtl()));
        log.info("Web client {} registered for redirect URIs {}", web.clientId(), web.redirectUris());
    }

    private String idFor(String clientId) {
        RegisteredClient existing = clients.findByClientId(clientId);
        return existing == null ? UUID.randomUUID().toString() : existing.getId();
    }

    /** A confidential client that may only use Client Credentials, with HTTP Basic authentication. */
    static RegisteredClient serviceClient(String id, String clientId, ServiceClient client,
                                          String encodedSecret, Duration accessTokenTtl) {
        return credentialsClient(id, clientId, client.scopes(), encodedSecret, accessTokenTtl, ClientType.SERVICE);
    }

    /** Like a service client, but marked as a partner, so its tokens carry {@code roles: [PARTNER]}. */
    static RegisteredClient partnerClient(String id, String clientId, PartnerClient client,
                                          String encodedSecret, Duration accessTokenTtl) {
        return credentialsClient(id, clientId, client.scopes(), encodedSecret, accessTokenTtl, ClientType.PARTNER);
    }

    private static RegisteredClient credentialsClient(String id, String clientId, java.util.Set<String> scopeSet,
                                                      String encodedSecret, Duration accessTokenTtl, ClientType type) {
        return RegisteredClient.withId(id)
                .clientId(clientId)
                .clientName(clientId)
                .clientSecret(encodedSecret)
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .scopes(scopes -> scopes.addAll(scopeSet))
                .clientSettings(ClientSettings.builder().setting(ClientType.SETTING, type.name()).build())
                .tokenSettings(TokenSettings.builder()
                        .accessTokenFormat(OAuth2TokenFormat.SELF_CONTAINED)
                        .accessTokenTimeToLive(accessTokenTtl)
                        .build())
                .build();
    }

    /**
     * A public client (no secret) using Authorization Code with PKCE, exact redirect URIs, and
     * refresh tokens that rotate on every use. No consent screen: it is PayLink's own app.
     */
    static RegisteredClient webClient(String id, WebClient web, Duration accessTokenTtl, Duration refreshTokenTtl) {
        return RegisteredClient.withId(id)
                .clientId(web.clientId())
                .clientName("PayLink web app")
                .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                .redirectUris(uris -> web.redirectUris().stream().map(URI::toString).forEach(uris::add))
                .postLogoutRedirectUris(uris -> web.postLogoutRedirectUris().stream().map(URI::toString).forEach(uris::add))
                .scope(OidcScopes.OPENID)
                .scope(OidcScopes.PROFILE)
                .clientSettings(ClientSettings.builder()
                        .requireProofKey(true)
                        .requireAuthorizationConsent(false)
                        .build())
                .tokenSettings(TokenSettings.builder()
                        .accessTokenFormat(OAuth2TokenFormat.SELF_CONTAINED)
                        .accessTokenTimeToLive(accessTokenTtl)
                        .refreshTokenTimeToLive(refreshTokenTtl)
                        .reuseRefreshTokens(false)
                        .idTokenSignatureAlgorithm(SignatureAlgorithm.RS256)
                        .build())
                .build();
    }
}
