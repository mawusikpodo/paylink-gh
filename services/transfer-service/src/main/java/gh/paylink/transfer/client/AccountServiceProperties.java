package gh.paylink.transfer.client;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("paylink.account-service")
public record AccountServiceProperties(URI url, Duration connectTimeout, Duration readTimeout) {
}
