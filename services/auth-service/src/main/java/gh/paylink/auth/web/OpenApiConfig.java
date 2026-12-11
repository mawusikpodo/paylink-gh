package gh.paylink.auth.web;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class OpenApiConfig {

    static final String SERVICE_TOKEN = "serviceToken";

    @Bean
    OpenAPI authServiceApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("PayLink auth-service")
                        .version("v1")
                        .description("PayLink's own API on the authorization server. The OAuth 2.0 and OpenID "
                                + "Connect endpoints are standard and listed at /.well-known/openid-configuration. "
                                + "Errors are RFC 7807 problem responses with a stable `code`."))
                .components(new Components().addSecuritySchemes(SERVICE_TOKEN, new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")
                        .description("Access token from the Client Credentials grant")));
    }
}
