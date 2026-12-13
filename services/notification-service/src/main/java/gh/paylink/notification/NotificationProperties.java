package gh.paylink.notification;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * @param topic          the transfer events (transfer-service's outbox writes them)
 * @param topicPartitions partitions of the retry and dead-letter topics, the same as the main topic's
 * @param topicReplicas   their replication factor
 * @param maxAge         an event older than this sends nothing: a text days late is noise (first start, late replay)
 * @param retry          the retry topics' attempts and back-off; read by {@code TransferEventListener}'s annotation
 * @param accountService where the phone numbers come from
 */
@Validated
@ConfigurationProperties(prefix = "paylink.notifications")
public record NotificationProperties(
        @NotBlank String topic,
        @Min(1) int topicPartitions,
        @Min(1) short topicReplicas,
        @NotNull Duration maxAge,
        @Valid @NotNull Retry retry,
        @Valid @NotNull AccountService accountService) {

    /** Attempts in all (the first one included), then a dead letter. Waits grow from delay by multiplier, up to maxDelay. */
    public record Retry(@Min(1) int attempts, @Min(1) long delayMs, @Min(1) double multiplier, @Min(1) long maxDelayMs) {
    }

    public record AccountService(@NotNull URI url) {
    }

    /** Where events go when they cannot be handled: Spring Kafka's default suffix. */
    public String deadLetterTopic() {
        return topic + "-dlt";
    }
}
