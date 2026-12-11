package gh.paylink.auth.clients;

import gh.paylink.auth.config.AuthProperties;
import gh.paylink.auth.config.AuthProperties.ServiceClient;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.OAuth2TokenFormat;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.stereotype.Component;

/**
 * Writes the configured service clients to {@code auth_db} at startup, before the server takes
 * requests. A client that already exists keeps its row id and gets the configured secret and
 * scopes, so rotating a secret is a config change and a restart.
 */
@Component
public class ServiceClientRegistrar implements InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(ServiceClientRegistrar.class);

    private final RegisteredClientRepository clients;
    private final PasswordEncoder passwordEncoder;
    private final AuthProperties properties;

    public ServiceClientRegistrar(RegisteredClientRepository clients, PasswordEncoder passwordEncoder,
                                  AuthProperties properties) {
        this.clients = clients;
        this.passwordEncoder = passwordEncoder;
        this.properties = properties;
    }

    @Override
    public void afterPropertiesSet() {
        for (Map.Entry<String, ServiceClient> entry : properties.clients().entrySet()) {
            String clientId = entry.getKey();
            RegisteredClient existing = clients.findByClientId(clientId);
            String id = existing == null ? UUID.randomUUID().toString() : existing.getId();
            clients.save(toRegisteredClient(id, clientId, entry.getValue(),
                    passwordEncoder.encode(entry.getValue().secret()), properties.accessTokenTtl()));
            log.info("Service client {} registered with scopes {}", clientId, entry.getValue().scopes());
        }
    }

    /** A confidential client that may only use Client Credentials, with HTTP Basic authentication. */
    static RegisteredClient toRegisteredClient(String id, String clientId, ServiceClient client,
                                               String encodedSecret, Duration accessTokenTtl) {
        return RegisteredClient.withId(id)
                .clientId(clientId)
                .clientName(clientId)
                .clientSecret(encodedSecret)
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .scopes(scopes -> scopes.addAll(client.scopes()))
                .tokenSettings(TokenSettings.builder()
                        .accessTokenFormat(OAuth2TokenFormat.SELF_CONTAINED)
                        .accessTokenTimeToLive(accessTokenTtl)
                        .build())
                .build();
    }
}
