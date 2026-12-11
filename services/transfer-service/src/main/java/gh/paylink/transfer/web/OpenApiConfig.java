package gh.paylink.transfer.web;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class OpenApiConfig {

    @Bean
    OpenAPI transferServiceApi() {
        return new OpenAPI().info(new Info()
                .title("PayLink transfer-service")
                .version("v1")
                .description("Wallet-to-wallet transfers and their status. "
                        + "Errors are RFC 7807 problem responses with a stable `code`."));
    }
}
