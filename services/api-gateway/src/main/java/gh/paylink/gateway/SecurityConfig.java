package gh.paylink.gateway;

import gh.paylink.common.correlation.CorrelationId;
import gh.paylink.common.security.PayLinkResourceServer;
import gh.paylink.gateway.ratelimit.TransferRateLimitFilter;
import java.time.Duration;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthenticatedAuthorizationManager;
import org.springframework.security.authorization.AuthorityAuthorizationManager;
import org.springframework.security.authorization.AuthorizationManagers;
import org.springframework.http.HttpHeaders;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/**
 * The gateway checks every API call's JWT itself, so a bad token stops here; the services check it
 * again (ADR 003). Anything outside {@code /api/v1} is not routed and falls through to 404, which is
 * what {@code /internal/**} must give.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

    @Bean
    SecurityFilterChain gateway(HttpSecurity http, PayLinkResourceServer resourceServer) throws Exception {
        resourceServer.apply(http)
                .cors(cors -> { })
                .authorizeHttpRequests(requests -> requests
                        // A new customer has no token yet: sign-up and its code check are open (#27).
                        .requestMatchers(HttpMethod.POST, "/api/v1/onboarding/signups",
                                "/api/v1/onboarding/signups/*/verify").permitAll()
                        // A partner (#31) may make a name enquiry and nothing else.
                        .requestMatchers(HttpMethod.GET, "/api/v1/accounts/*/holder").authenticated()
                        .requestMatchers("/api/v1/**").access(AuthorizationManagers.allOf(
                                AuthenticatedAuthorizationManager.authenticated(),
                                AuthorizationManagers.not(AuthorityAuthorizationManager.hasRole("PARTNER"))))
                        .anyRequest().permitAll());
        return http.build();
    }

    /** #52: the web app sends a key with each transfer and reads whether the answer was a replay. */
    static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    static final String IDEMPOTENT_REPLAYED = "Idempotent-Replayed";

    /** Only the web app's origin; bearer tokens, so no cookies or credentials. */
    @Bean
    CorsConfigurationSource corsConfigurationSource(CorsProperties properties) {
        CorsConfiguration cors = new CorsConfiguration();
        cors.setAllowedOrigins(properties.allowedOrigins());
        cors.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE"));
        cors.setAllowedHeaders(List.of(HttpHeaders.AUTHORIZATION, HttpHeaders.CONTENT_TYPE, CorrelationId.HEADER,
                IDEMPOTENCY_KEY));
        cors.setExposedHeaders(List.of(CorrelationId.HEADER, HttpHeaders.LOCATION, HttpHeaders.RETRY_AFTER,
                TransferRateLimitFilter.REMAINING_HEADER, IDEMPOTENT_REPLAYED));
        cors.setAllowCredentials(false);
        cors.setMaxAge(Duration.ofHours(1));
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/v1/**", cors);
        return source;
    }
}
