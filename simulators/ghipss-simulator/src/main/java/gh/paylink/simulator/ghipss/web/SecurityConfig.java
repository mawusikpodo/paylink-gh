package gh.paylink.simulator.ghipss.web;

import gh.paylink.common.security.PayLinkResourceServer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

/**
 * The API needs a Client Credentials token with the scope {@code ghipss}. {@code /admin/**} (health and
 * fault settings) is served only on the management port, which listens on localhost.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

    @Bean
    SecurityFilterChain api(HttpSecurity http, PayLinkResourceServer resourceServer) throws Exception {
        resourceServer.apply(http).authorizeHttpRequests(requests -> requests
                .requestMatchers(PayLinkResourceServer.PUBLIC_PATHS).permitAll()
                .requestMatchers("/admin/**").permitAll()
                .anyRequest().hasAuthority("SCOPE_ghipss"));
        return http.build();
    }
}
