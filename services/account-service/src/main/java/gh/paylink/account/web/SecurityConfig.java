package gh.paylink.account.web;

import gh.paylink.common.security.PayLinkResourceServer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Every request needs a JWT from auth-service. {@code /internal/postings} is for services holding the
 * {@code internal.postings} scope, {@code /internal/accounts/{id}/contact} for {@code accounts.contact}
 * (#57), and nothing else under {@code /internal}; the account endpoints check owner or ADMIN with
 * {@code @PreAuthorize} on {@link AccountController}.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

    @Bean
    SecurityFilterChain api(HttpSecurity http, PayLinkResourceServer resourceServer) throws Exception {
        resourceServer.apply(http).authorizeHttpRequests(requests -> requests
                .requestMatchers(PayLinkResourceServer.PUBLIC_PATHS).permitAll()
                .requestMatchers("/internal/postings", "/internal/postings/**").hasAuthority("SCOPE_internal.postings")
                // #57: notification-service reads a wallet holder's phone number, nothing else.
                .requestMatchers("/internal/accounts/*/contact").hasAuthority("SCOPE_accounts.contact")
                .requestMatchers("/internal/**").denyAll()
                .anyRequest().authenticated());
        return http.build();
    }
}
