package gh.paylink.common.security;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;

/**
 * Shared resource-server pieces for every servlet service that brings Spring Security's resource
 * server: the {@link PayLinkResourceServer} helper, method security ({@code @PreAuthorize}) and 403
 * problems for refusals inside controllers. It defines no filter chain: each service writes its own
 * endpoint rules.
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass(BearerTokenAuthenticationEntryPoint.class)
@EnableMethodSecurity
@Import(SecurityExceptionAdvice.class)
public class PayLinkSecurityAutoConfiguration {

    @Bean
    PayLinkResourceServer payLinkResourceServer() {
        return new PayLinkResourceServer();
    }
}
