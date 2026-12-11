package gh.paylink.account.web;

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
    OpenAPI accountServiceApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("PayLink account-service")
                        .version("v1")
                        .description("Customers, GHS wallets and the double-entry ledger. "
                                + "Every call needs a bearer JWT from auth-service: customers read their own "
                                + "accounts, ADMIN reads any, services use their scopes. "
                                + "Errors are RFC 7807 problem responses with a stable `code`."))
                .components(new Components().addSecuritySchemes(BEARER, new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList(BEARER));
    }
}
