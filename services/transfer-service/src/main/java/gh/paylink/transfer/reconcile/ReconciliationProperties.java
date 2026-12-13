package gh.paylink.transfer.reconcile;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Reconciliation of stuck transfers (#58, ADR 004 point 9).
 *
 * @param interval     how often the job runs
 * @param pendingAfter a PENDING transfer older than this has its debit posted again
 * @param sentAfter    a SENT transfer older than this has its rail asked for the result
 * @param flagAfter    a SENT transfer still without a result after this is flagged for an admin
 * @param batchSize    the most transfers of each kind handled in one run
 */
@Validated
@ConfigurationProperties("paylink.reconciliation")
public record ReconciliationProperties(
        @NotNull Duration interval,
        @NotNull Duration pendingAfter,
        @NotNull Duration sentAfter,
        @NotNull Duration flagAfter,
        @Min(1) int batchSize) {
}
