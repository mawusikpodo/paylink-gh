package gh.paylink.transfer.web;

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
    OpenAPI transferServiceApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("PayLink transfer-service")
                        .version("v1")
                        .description("Wallet-to-wallet transfers and their status. "
                                + "Every call needs a customer's (or, for reads, an ADMIN's) bearer JWT from "
                                + "auth-service; customers see only transfers touching their own wallets. "
                                + "Errors are RFC 7807 problem responses with a stable `code`."))
                .components(new Components().addSecuritySchemes(BEARER, new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList(BEARER));
    }
}
