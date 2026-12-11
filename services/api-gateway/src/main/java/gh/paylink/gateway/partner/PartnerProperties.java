package gh.paylink.gateway.partner;

import jakarta.validation.constraints.Min;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Per-partner quotas (#31).
 *
 * @param defaultPerMinute requests a minute for a partner with no quota of its own
 * @param quotas           requests a minute by partner client id
 */
@Validated
@ConfigurationProperties("paylink.gateway.partners")
public record PartnerProperties(@Min(1) long defaultPerMinute, Map<String, @Min(1) Long> quotas) {

    public PartnerProperties {
        quotas = quotas == null ? Map.of() : Map.copyOf(quotas);
    }

    public long perMinute(String clientId) {
        return quotas.getOrDefault(clientId, defaultPerMinute);
    }
}
