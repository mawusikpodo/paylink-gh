package gh.paylink.gateway.partner;

import gh.paylink.common.ErrorCode;
import gh.paylink.common.web.ProblemWriter;
import gh.paylink.gateway.ratelimit.RedisBuckets;
import io.github.bucket4j.BucketConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * #31: each partner's requests per minute, counted in Redis and shared by every gateway instance,
 * and a Micrometer timer per partner. Runs after Spring Security, so it sees only the paths a
 * partner is allowed (see {@code SecurityConfig}). Like the transfer limit it fails open if Redis
 * cannot be asked.
 */
@Component
public class PartnerQuotaFilter extends OncePerRequestFilter {

    public static final String LIMIT_HEADER = "X-RateLimit-Limit";
    public static final String REMAINING_HEADER = "X-RateLimit-Remaining";
    public static final String METRIC = "paylink.partner.requests";
    static final String KEY_PREFIX = "paylink:quota:partner:";
    private static final String PARTNER = "ROLE_PARTNER";

    private final RedisBuckets buckets;
    private final PartnerProperties properties;
    private final MeterRegistry meters;
    private final Map<Long, BucketConfiguration> bucketsByQuota = new ConcurrentHashMap<>();

    public PartnerQuotaFilter(RedisBuckets buckets, PartnerProperties properties, MeterRegistry meters) {
        this.buckets = buckets;
        this.properties = properties;
        this.meters = meters;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication caller = SecurityContextHolder.getContext().getAuthentication();
        if (caller == null || caller.getAuthorities().stream().noneMatch(a -> PARTNER.equals(a.getAuthority()))) {
            chain.doFilter(request, response);
            return;
        }
        String client = caller.getName();
        long perMinute = properties.perMinute(client);
        Timer.Sample sample = Timer.start(meters);
        Optional<RedisBuckets.Decision> decision = buckets.tryConsume(KEY_PREFIX + client, bucket(perMinute));
        String outcome = decision.isEmpty() ? "not_limited" : decision.get().allowed() ? "allowed" : "quota_exceeded";
        try {
            response.setHeader(LIMIT_HEADER, String.valueOf(perMinute));
            decision.ifPresent(d -> response.setHeader(REMAINING_HEADER, String.valueOf(d.remaining())));
            if (decision.isPresent() && !decision.get().allowed()) {
                long seconds = Math.max(1, (decision.get().retryAfter().toMillis() + 999) / 1000);
                response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(seconds));
                ProblemWriter.write(request, response, ErrorCode.RATE_LIMITED,
                        "Quota of " + perMinute + " requests a minute used. Try again in " + seconds + " seconds.");
                return;
            }
            chain.doFilter(request, response);
        } finally {
            sample.stop(Timer.builder(METRIC)
                    .description("Partner requests through the gateway, by partner, quota outcome and HTTP status")
                    .tag("client", client)
                    .tag("outcome", outcome)
                    .tag("status", String.valueOf(response.getStatus()))
                    .register(meters));
        }
    }

    private BucketConfiguration bucket(long perMinute) {
        return bucketsByQuota.computeIfAbsent(perMinute, n -> BucketConfiguration.builder()
                .addLimit(limit -> limit.capacity(n).refillGreedy(n, Duration.ofMinutes(1)))
                .build());
    }
}
