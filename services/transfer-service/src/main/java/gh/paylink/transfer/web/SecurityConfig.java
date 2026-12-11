package gh.paylink.transfer.web;

import gh.paylink.common.security.PayLinkResourceServer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Only a customer sends money; a customer or an ADMIN reads. Whether the customer owns the wallet
 * is asked of account-service with their own token, in {@link TransferController}.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

    @Bean
    SecurityFilterChain api(HttpSecurity http, PayLinkResourceServer resourceServer) throws Exception {
        resourceServer.apply(http).authorizeHttpRequests(requests -> requests
                .requestMatchers(PayLinkResourceServer.PUBLIC_PATHS).permitAll()
                .requestMatchers(HttpMethod.POST, "/transfers").hasRole("CUSTOMER")
                .requestMatchers(HttpMethod.GET, "/transfers", "/transfers/*").hasAnyRole("CUSTOMER", "ADMIN")
                .anyRequest().denyAll());
        return http.build();
    }
}
