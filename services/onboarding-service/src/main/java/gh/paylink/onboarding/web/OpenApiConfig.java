package gh.paylink.onboarding.web;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class OpenApiConfig {

    private static final String BEARER = "bearerToken";

    @Bean
    OpenAPI onboardingServiceApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("PayLink onboarding-service")
                        .version("v1")
                        .description("Sign-up with a one-time code, then KYC and approval. Sign-up and its code "
                                + "check are open; other calls need a bearer JWT from auth-service. "
                                + "Errors are RFC 7807 problem responses with a stable `code`."))
                .components(new Components().addSecuritySchemes(BEARER, new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList(BEARER));
    }
}
