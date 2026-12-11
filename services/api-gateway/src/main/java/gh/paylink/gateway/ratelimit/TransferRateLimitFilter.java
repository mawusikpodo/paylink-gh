package gh.paylink.gateway.ratelimit;

import gh.paylink.common.ErrorCode;
import gh.paylink.common.web.ProblemWriter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * At most N transfer requests ({@code POST /api/v1/transfers}) per customer per period (#26).
 * Runs after Spring Security, so the caller is known; reads are not limited. The answer to the
 * N+1th is 429 {@code RATE_LIMITED} with {@code Retry-After} in whole seconds.
 */
@Component
public class TransferRateLimitFilter extends OncePerRequestFilter {

    public static final String REMAINING_HEADER = "X-RateLimit-Remaining";

    private static final RequestMatcher TRANSFER_REQUESTS = new OrRequestMatcher(
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/v1/transfers"),
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/v1/transfers/"));

    private final TransferRateLimiter limiter;

    public TransferRateLimitFilter(TransferRateLimiter limiter) {
        this.limiter = limiter;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !TRANSFER_REQUESTS.matches(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication caller = SecurityContextHolder.getContext().getAuthentication();
        if (caller == null || !caller.isAuthenticated()) {
            chain.doFilter(request, response); // security has already answered 401
            return;
        }
        Optional<TransferRateLimiter.Decision> decision = limiter.tryTransfer(caller.getName());
        if (decision.isEmpty()) {
            chain.doFilter(request, response);
            return;
        }
        response.setHeader(REMAINING_HEADER, String.valueOf(decision.get().remaining()));
        if (decision.get().allowed()) {
            chain.doFilter(request, response);
            return;
        }
        long seconds = Math.max(1, (decision.get().retryAfter().toMillis() + 999) / 1000);
        response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(seconds));
        ProblemWriter.write(request, response, ErrorCode.RATE_LIMITED,
                "Too many transfer requests. Try again in " + seconds + " seconds.");
    }
}
