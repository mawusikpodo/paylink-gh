package gh.paylink.gateway;

import jakarta.validation.constraints.NotEmpty;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** The browser origins allowed to call the API: only the web app. */
@Validated
@ConfigurationProperties("paylink.gateway.cors")
public record CorsProperties(@NotEmpty List<String> allowedOrigins) {
}
