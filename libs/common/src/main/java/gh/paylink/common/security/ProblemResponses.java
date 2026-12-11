package gh.paylink.common.security;

import gh.paylink.common.ErrorCode;
import gh.paylink.common.web.ProblemWriter;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.oauth2.server.resource.web.access.BearerTokenAccessDeniedHandler;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;

/**
 * 401 and 403 from the security filters, as the same RFC 7807 problems every PayLink endpoint
 * returns. The standard bearer handlers still set the status and the {@code WWW-Authenticate}
 * header (RFC 6750); only a body is added.
 */
final class ProblemResponses {

    private ProblemResponses() {
    }

    static AuthenticationEntryPoint authenticationEntryPoint() {
        BearerTokenAuthenticationEntryPoint bearer = new BearerTokenAuthenticationEntryPoint();
        return (request, response, exception) -> {
            bearer.commence(request, response, exception);
            ProblemWriter.write(request, response, ErrorCode.UNAUTHENTICATED, "A valid bearer token is required");
        };
    }

    static AccessDeniedHandler accessDeniedHandler() {
        BearerTokenAccessDeniedHandler bearer = new BearerTokenAccessDeniedHandler();
        return (request, response, exception) -> {
            bearer.handle(request, response, exception);
            ProblemWriter.write(request, response, ErrorCode.FORBIDDEN, ErrorCode.FORBIDDEN.title());
        };
    }
}
