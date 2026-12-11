package gh.paylink.account.web;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class OpenApiConfig {

    @Bean
    OpenAPI accountServiceApi() {
        return new OpenAPI().info(new Info()
                .title("PayLink account-service")
                .version("v1")
                .description("Customers, GHS wallets and the double-entry ledger. "
                        + "Errors are RFC 7807 problem responses with a stable `code`."));
    }
}
