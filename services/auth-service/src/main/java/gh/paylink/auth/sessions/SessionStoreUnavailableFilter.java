package gh.paylink.auth.sessions;

import gh.paylink.common.ErrorCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Redis down means no login can start or finish (#147, decided in docs/design/login-sessions.md):
 * the request gets a clean 503 that says to try again, not a 500, and there is no fallback to
 * in-memory sessions. Requests that need no session (tokens for services, refresh, the JWKS) never
 * reach Redis and keep working.
 */
final class SessionStoreUnavailableFilter extends OncePerRequestFilter {

    static final int RETRY_AFTER_SECONDS = 60;
    private static final Logger log = LoggerFactory.getLogger(SessionStoreUnavailableFilter.class);

    private static final String PAGE = """
            <!DOCTYPE html>
            <html lang="en"><head><meta charset="utf-8"><title>PayLink login unavailable</title></head>
            <body><h1>The PayLink login is unavailable for a moment</h1>
            <p>Please try again in a minute.</p></body></html>
            """;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            chain.doFilter(request, response);
        } catch (ServletException | IOException | RuntimeException e) {
            if (!fromRedis(e) || response.isCommitted()) {
                throw e;
            }
            log.warn("Session store (Redis) unavailable, {} {} answered 503: {}",
                    forLog(request.getMethod()), forLog(request.getRequestURI()), rootOf(e).toString());
            response.reset();
            response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
            response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(RETRY_AFTER_SECONDS));
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            if (wantsHtml(request)) {
                response.setContentType(MediaType.TEXT_HTML_VALUE);
                response.getWriter().write(PAGE);
            } else {
                ErrorCode code = ErrorCode.SERVICE_UNAVAILABLE;
                response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
                response.getWriter().write("""
                        {"type":"about:blank","title":"%s","status":503,\
                        "detail":"The login is unavailable for a moment. Try again in a minute.","code":"%s"}"""
                        .formatted(code.title(), code.name()));
            }
        }
    }

    /**
     * The method and path come from the client: anything but printable ASCII becomes {@code _}, so a
     * request can't forge a log line (CodeQL java/log-injection; as the gateway's RequestLogFilter).
     */
    static String forLog(String value) {
        return value == null ? null : value.replaceAll("[^\\x20-\\x7E]", "_");
    }

    /** Lettuce, or Spring Data Redis's translation of it, anywhere in the chain of causes. */
    static boolean fromRedis(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String name = t.getClass().getName();
            if (name.startsWith("org.springframework.data.redis.") || name.startsWith("io.lettuce.core.")) {
                return true;
            }
        }
        return false;
    }

    private static boolean wantsHtml(HttpServletRequest request) {
        String accept = request.getHeader(HttpHeaders.ACCEPT);
        return accept != null && accept.contains(MediaType.TEXT_HTML_VALUE);
    }

    private static Throwable rootOf(Throwable e) {
        Throwable root = e;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        return root;
    }
}
