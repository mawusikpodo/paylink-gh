package gh.paylink.transfer.rail.ghipss;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.time.Duration;
import java.util.UUID;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * @param url             ghipss-simulator's API
 * @param connectTimeout  how long to wait for a connection
 * @param readTimeout     how long to wait for an answer; past it the transfer's outcome is unknown
 * @param pollInterval    how often SENT bank transfers are checked (GhIPSS sends no callbacks)
 * @param clearingAccount account-service's GHIPSS_CLEARING account, where bank transfers wait
 * @param statusBatchSize  SENT bank transfers read per query when checking them
 * @param statusMaxPerRound most bank transfers checked in one round, so a round ends
 */
@Validated
@ConfigurationProperties("paylink.rails.ghipss")
public record GhipssProperties(@NotNull URI url, @NotNull Duration connectTimeout, @NotNull Duration readTimeout,
                               @NotNull Duration pollInterval, @NotNull UUID clearingAccount,
                               @Min(1) int statusBatchSize, @Min(1) int statusMaxPerRound) {
}
