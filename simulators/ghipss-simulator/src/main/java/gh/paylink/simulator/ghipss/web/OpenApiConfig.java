package gh.paylink.simulator.ghipss.web;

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
    OpenAPI ghipssSimulatorApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("PayLink ghipss-simulator")
                        .version("v1")
                        .description("A simulated interbank rail for tests, not part of PayLink's API. Name enquiry "
                                + "answers for a few made-up banks. Transfers are accepted (202) and settle later; "
                                + "clients ask for the status, as no callback is sent. A client's reference is acted "
                                + "on once. Calls need a Client Credentials token with the scope `ghipss`. Faults are "
                                + "set on the management port at `/admin/faults`."))
                .components(new Components().addSecuritySchemes(BEARER, new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList(BEARER));
    }
}
