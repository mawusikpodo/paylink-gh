package gh.paylink.transfer.rail.momo;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.time.Duration;
import java.util.UUID;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * @param url               momo-simulator's API
 * @param connectTimeout    how long to wait for a connection
 * @param readTimeout       how long to wait for an answer; past it the payout's outcome is unknown
 * @param webhookSecret     shared with the rail; signs its callbacks
 * @param callbackTolerance how far a callback's timestamp may be from now (replay protection)
 * @param clearingAccount   account-service's MOMO_CLEARING account, where payouts wait
 */
@Validated
@ConfigurationProperties("paylink.rails.momo")
public record MomoProperties(@NotNull URI url, @NotNull Duration connectTimeout, @NotNull Duration readTimeout,
                             @NotBlank String webhookSecret, @NotNull Duration callbackTolerance,
                             @NotNull UUID clearingAccount) {
}
