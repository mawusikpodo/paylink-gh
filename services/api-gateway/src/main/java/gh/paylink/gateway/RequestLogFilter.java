package gh.paylink.gateway;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * One line per request at the gateway, where every call starts: method, path (no query string),
 * status and time, as JSON fields next to {@code correlationId}. It runs inside the correlation
 * filter, so the ID is in MDC, and outside Spring Security, so 401s and 429s are logged too.
 * Health checks are not logged.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class RequestLogFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RequestLogFilter.class);

    /**
     * The method and path come from the client. Anything but printable ASCII becomes {@code _}, so a
     * request can't forge a log line (CodeQL java/log-injection, #83). A valid request line is
     * printable ASCII already (other bytes arrive percent-encoded), Tomcat refuses raw line breaks
     * and the logs are JSON; this keeps it true if any of that changes.
     */
    static String forLog(String value) {
        return value == null ? null : value.replaceAll("[^\\x20-\\x7E]", "_");
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return request.getRequestURI().startsWith("/actuator/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long started = System.nanoTime();
        try {
            chain.doFilter(request, response);
        } finally {
            long millis = (System.nanoTime() - started) / 1_000_000;
            String method = forLog(request.getMethod());
            String path = forLog(request.getRequestURI());
            log.atInfo()
                    .addKeyValue("method", method)
                    .addKeyValue("path", path)
                    .addKeyValue("status", response.getStatus())
                    .addKeyValue("durationMs", millis)
                    .log("{} {} {} {} ms", method, path, response.getStatus(), millis);
        }
    }
}
