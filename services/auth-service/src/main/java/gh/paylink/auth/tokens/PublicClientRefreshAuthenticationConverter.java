package gh.paylink.auth.tokens;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.web.authentication.AuthenticationConverter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

/**
 * Recognises a public client (no secret) using its refresh token, or revoking one at logout.
 * Spring Authorization Server only recognises public clients on the PKCE code exchange.
 *
 * <p>Only these two requests are matched: a public client cannot use introspection or any other
 * endpoint that needs a client secret.
 */
public class PublicClientRefreshAuthenticationConverter implements AuthenticationConverter {

    /** Marks the tokens this converter made, so only {@link PublicClientRefreshAuthenticationProvider} accepts them. */
    static final String MARKER = "paylink.public_client_refresh";

    private final RequestMatcher tokenEndpoint;
    private final RequestMatcher revocationEndpoint;

    public PublicClientRefreshAuthenticationConverter(String tokenEndpoint, String revocationEndpoint) {
        this.tokenEndpoint = PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, tokenEndpoint);
        this.revocationEndpoint = PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, revocationEndpoint);
    }

    @Override
    public Authentication convert(HttpServletRequest request) {
        boolean refresh = tokenEndpoint.matches(request)
                && AuthorizationGrantType.REFRESH_TOKEN.getValue().equals(request.getParameter(OAuth2ParameterNames.GRANT_TYPE));
        boolean revoke = revocationEndpoint.matches(request);
        if (!refresh && !revoke) {
            return null;
        }
        // Anything that looks like a confidential client is left to the standard converters.
        if (request.getHeader(HttpHeaders.AUTHORIZATION) != null
                || request.getParameter(OAuth2ParameterNames.CLIENT_SECRET) != null) {
            return null;
        }
        String[] clientIds = request.getParameterValues(OAuth2ParameterNames.CLIENT_ID);
        if (clientIds == null || clientIds.length != 1 || clientIds[0].isBlank()) {
            return null;
        }
        return new OAuth2ClientAuthenticationToken(clientIds[0], ClientAuthenticationMethod.NONE, null,
                Map.of(MARKER, true));
    }
}
