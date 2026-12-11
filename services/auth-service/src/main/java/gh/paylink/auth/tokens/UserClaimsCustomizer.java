package gh.paylink.auth.tokens;

import gh.paylink.auth.clients.ClientType;
import gh.paylink.auth.users.Role;
import gh.paylink.auth.users.UserAccount;
import gh.paylink.auth.users.UserRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenCustomizer;
import org.springframework.stereotype.Component;

/**
 * Shapes user tokens (ADR 003): {@code sub} is the user's UUID instead of the username (a phone
 * number), and access tokens carry {@code roles}. The user is read from the database for every
 * token, so a disabled user cannot refresh and a role change shows up at the next refresh.
 * Service tokens (Client Credentials) are left as they are.
 */
@Component
public class UserClaimsCustomizer implements OAuth2TokenCustomizer<JwtEncodingContext> {

    public static final String ROLES = "roles";

    private final UserRepository users;

    public UserClaimsCustomizer(UserRepository users) {
        this.users = users;
    }

    @Override
    public void customize(JwtEncodingContext context) {
        AuthorizationGrantType grant = context.getAuthorizationGrantType();
        if (AuthorizationGrantType.CLIENT_CREDENTIALS.equals(grant)) {
            Object type = context.getRegisteredClient().getClientSettings().getSetting(ClientType.SETTING);
            if (ClientType.PARTNER.name().equals(type)) {
                context.getClaims().claim(ROLES, new ArrayList<>(List.of("PARTNER")));
            }
            return;
        }
        if (!AuthorizationGrantType.AUTHORIZATION_CODE.equals(grant) && !AuthorizationGrantType.REFRESH_TOKEN.equals(grant)) {
            return;
        }
        UserAccount user = users.findByUsername(context.getPrincipal().getName())
                .filter(UserAccount::enabled)
                .orElseThrow(() -> new OAuth2AuthenticationException(new OAuth2Error(
                        OAuth2ErrorCodes.INVALID_GRANT, "The user no longer exists or is disabled", null)));
        context.getClaims().subject(user.id().toString());
        if (OAuth2TokenType.ACCESS_TOKEN.equals(context.getTokenType())) {
            // An ArrayList on purpose: claims are stored as JSON with the authorization and read back
            // on refresh through an allowlist of types, which does not include Stream.toList()'s list.
            List<String> roles = user.roles().stream().map(Role::name).sorted()
                    .collect(Collectors.toCollection(ArrayList::new));
            context.getClaims().claim(ROLES, roles);
        }
    }
}
