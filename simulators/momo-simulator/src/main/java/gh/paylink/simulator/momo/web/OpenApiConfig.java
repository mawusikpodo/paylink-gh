package gh.paylink.simulator.momo.web;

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
    OpenAPI momoSimulatorApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("PayLink momo-simulator")
                        .version("v1")
                        .description("A simulated mobile-money operator for tests, not part of PayLink's API. "
                                + "Requests are accepted (202) and settle later; each result is sent to the "
                                + "callback URL with an `X-Momo-Signature` header (`t=<unix seconds>,v1=<hex "
                                + "HMAC-SHA256 of \"t.body\">`). A client's reference is acted on once. Calls "
                                + "need a Client Credentials token with the scope `momo`. Faults are set on the "
                                + "management port at `/admin/faults`."))
                .components(new Components().addSecuritySchemes(BEARER, new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList(BEARER));
    }
}
