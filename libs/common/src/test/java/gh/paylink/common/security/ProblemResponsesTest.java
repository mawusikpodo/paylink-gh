package gh.paylink.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.InsufficientAuthenticationException;

class ProblemResponsesTest {

    private final PayLinkResourceServer resourceServer = new PayLinkResourceServer();

    @Test
    void missingTokenIs401ProblemWithBearerChallenge() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        resourceServer.authenticationEntryPoint().commence(new MockHttpServletRequest("GET", "/accounts/1"), response,
                new InsufficientAuthenticationException("no token"));

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getHeader("WWW-Authenticate")).startsWith("Bearer");
        assertThat(response.getContentType()).isEqualTo("application/problem+json");
        assertThat(response.getContentAsString())
                .contains("\"code\":\"UNAUTHENTICATED\"", "\"status\":401", "\"instance\":\"/accounts/1\"")
                .doesNotContain("no token");
    }

    @Test
    void refusalIs403Problem() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();

        resourceServer.accessDeniedHandler().handle(new MockHttpServletRequest("POST", "/internal/postings"), response,
                new AccessDeniedException("denied"));

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString()).contains("\"code\":\"FORBIDDEN\"", "\"status\":403");
    }
}
