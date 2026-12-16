package gh.paylink.auth.sessions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.lettuce.core.RedisConnectionException;
import jakarta.servlet.ServletException;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** Which failures become the 503 "try again" (#147), and which are left alone. */
class SessionStoreUnavailableFilterTest {

    private final SessionStoreUnavailableFilter filter = new SessionStoreUnavailableFilter();
    private final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/login");
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    @Test
    void redisFoundAnywhereInTheCausesIsRedis() {
        assertThat(SessionStoreUnavailableFilter.fromRedis(new RedisConnectionFailureException("down"))).isTrue();
        assertThat(SessionStoreUnavailableFilter.fromRedis(
                new IllegalStateException("wrapped", new RedisConnectionException("refused")))).isTrue();
        assertThat(SessionStoreUnavailableFilter.fromRedis(
                new IllegalStateException("not redis", new IOException("disk")))).isFalse();
    }

    @Test
    void whatTheClientSentIsLoggedWithoutLineBreaks() {
        assertThat(SessionStoreUnavailableFilter.forLog("/login\r\n{\"level\":\"ERROR\"}"))
                .isEqualTo("/login__{\"level\":\"ERROR\"}");
        assertThat(SessionStoreUnavailableFilter.forLog(null)).isNull();
    }

    @Test
    void aBrowserGetsAPageSayingToTryAgain() throws Exception {
        request.addHeader("Accept", "text/html,application/xhtml+xml");

        filter.doFilter(request, response, (req, res) -> {
            throw new RedisConnectionFailureException("down");
        });

        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getHeader("Retry-After")).isEqualTo("60");
        assertThat(response.getContentType()).startsWith("text/html");
        assertThat(response.getContentAsString()).contains("try again in a minute");
    }

    @Test
    void anythingElseGetsAProblem() throws Exception {
        filter.doFilter(request, response, (req, res) -> {
            throw new ServletException(new RedisConnectionFailureException("down"));
        });

        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getContentType()).startsWith("application/problem+json");
        assertThat(response.getContentAsString()).contains("\"code\":\"SERVICE_UNAVAILABLE\"");
    }

    @Test
    void otherFailuresAreLeftToTheUsualHandling() {
        IllegalStateException bug = new IllegalStateException("a bug");

        assertThatThrownBy(() -> filter.doFilter(request, response, (req, res) -> {
            throw bug;
        })).isSameAs(bug);
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void aResponseAlreadyUnderwayIsNotRewritten() throws Exception {
        RedisConnectionFailureException down = new RedisConnectionFailureException("down");

        assertThatThrownBy(() -> filter.doFilter(request, response, (req, res) -> {
            res.getWriter().write("partial");
            res.flushBuffer();
            throw down;
        })).isSameAs(down);
        assertThat(response.getContentAsString()).isEqualTo("partial");
    }
}
