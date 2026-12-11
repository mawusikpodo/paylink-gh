package gh.paylink.onboarding.web;

import gh.paylink.common.security.PayLinkResourceServer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Sign-up and its code check are open (no login exists yet). KYC and the customer's own status need
 * a CUSTOMER; the review queue, selfies and decisions need an ADMIN.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

    @Bean
    SecurityFilterChain api(HttpSecurity http, PayLinkResourceServer resourceServer) throws Exception {
        resourceServer.apply(http).authorizeHttpRequests(requests -> requests
                .requestMatchers(PayLinkResourceServer.PUBLIC_PATHS).permitAll()
                .requestMatchers(HttpMethod.POST, "/onboarding/signups", "/onboarding/signups/*/verify").permitAll()
                .requestMatchers(HttpMethod.POST, "/onboarding/kyc").hasRole("CUSTOMER")
                .requestMatchers(HttpMethod.GET, "/onboarding/me").hasRole("CUSTOMER")
                .requestMatchers("/onboarding/signups", "/onboarding/signups/**").hasRole("ADMIN")
                .anyRequest().authenticated());
        return http.build();
    }
}
