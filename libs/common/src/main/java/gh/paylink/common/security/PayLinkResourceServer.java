package gh.paylink.common.security;

import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;

/**
 * The security rules every PayLink API shares (ADR 003, Phase 2 design note): a JWT on every request,
 * checked by the service itself; no sessions and no CSRF (no cookies); roles and scopes as
 * authorities; 401 and 403 as problem responses. Each service adds only its endpoint rules:
 *
 * <pre>{@code
 * resourceServer.apply(http).authorizeHttpRequests(requests -> requests
 *         .requestMatchers(PayLinkResourceServer.PUBLIC_PATHS).permitAll()
 *         .requestMatchers("/internal/**").hasAuthority("SCOPE_internal.postings")
 *         .anyRequest().authenticated());
 * }</pre>
 */
public class PayLinkResourceServer {

    /** Health, the API docs and the error page. Everything else needs a token. */
    public static final String[] PUBLIC_PATHS = {
            "/actuator/health", "/actuator/health/**", "/actuator/info", "/error",
            "/v3/api-docs", "/v3/api-docs/**", "/v3/api-docs.yaml", "/swagger-ui.html", "/swagger-ui/**"};

    private final AuthenticationEntryPoint entryPoint = ProblemResponses.authenticationEntryPoint();
    private final AccessDeniedHandler accessDenied = ProblemResponses.accessDeniedHandler();

    public HttpSecurity apply(HttpSecurity http) throws Exception {
        return http
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf.disable())
                .oauth2ResourceServer(resourceServer -> resourceServer
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(PayLinkAuthorities.authenticationConverter()))
                        .authenticationEntryPoint(entryPoint)
                        .accessDeniedHandler(accessDenied))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint(entryPoint)
                        .accessDeniedHandler(accessDenied));
    }

    public AuthenticationEntryPoint authenticationEntryPoint() {
        return entryPoint;
    }

    public AccessDeniedHandler accessDeniedHandler() {
        return accessDenied;
    }
}
