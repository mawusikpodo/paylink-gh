package gh.paylink.transfer.outbox;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * The transactional outbox (#56).
 *
 * @param topic          the Kafka topic for transfer events
 * @param partitions     partitions when transfer-service creates the topic
 * @param replicas       replication factor when transfer-service creates the topic
 * @param pollInterval   how often unsent rows are looked for
 * @param batchSize      the most rows sent in one round; a full round is followed at once by another
 * @param sendTimeout    how long one send may take before the round stops and the rest wait
 * @param retention      how long sent rows are kept
 * @param cleanupInterval how often sent rows past {@code retention} are deleted
 */
@Validated
@ConfigurationProperties("paylink.outbox")
public record OutboxProperties(
        @NotBlank String topic,
        @Min(1) int partitions,
        @Min(1) short replicas,
        @NotNull Duration pollInterval,
        @Min(1) int batchSize,
        @NotNull Duration sendTimeout,
        @NotNull Duration retention,
        @NotNull Duration cleanupInterval) {
}
