package gh.paylink.notification.kafka;

import gh.paylink.common.correlation.CorrelationId;
import gh.paylink.notification.contact.NoContactException;
import gh.paylink.notification.event.TransferEvent;
import gh.paylink.notification.event.UnreadableEventException;
import gh.paylink.notification.service.Notifier;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.Headers;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.kafka.annotation.BackOff;
import org.springframework.kafka.annotation.DltHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.annotation.RetryableTopic;
import org.springframework.kafka.retrytopic.TopicSuffixingStrategy;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.stereotype.Component;

/**
 * Reads {@code transfer-events}. A failure is not retried in place, which would hold up every event behind
 * it: the record moves to {@code transfer-events-retry-0}, {@code -1}, {@code -2} (waits of 1 s, 10 s, 60 s),
 * then to {@code transfer-events-dlt}. An unreadable event or an account with no customer goes straight to the
 * dead-letter topic: a retry cannot fix either. {@link DeadLetterReplay} handles dead letters again.
 */
@Component
public class TransferEventListener {

    public static final String GROUP = "notification-service";

    private static final Logger log = LoggerFactory.getLogger(TransferEventListener.class);

    private final Notifier notifier;
    private final MeterRegistry meters;

    public TransferEventListener(Notifier notifier, MeterRegistry meters) {
        this.notifier = notifier;
        this.meters = meters;
    }

    @RetryableTopic(
            attempts = "${paylink.notifications.retry.attempts}",
            backOff = @BackOff(delayString = "${paylink.notifications.retry.delay-ms}",
                    multiplierString = "${paylink.notifications.retry.multiplier}",
                    maxDelayString = "${paylink.notifications.retry.max-delay-ms}"),
            numPartitions = "${paylink.notifications.topic-partitions}",
            replicationFactor = "${paylink.notifications.topic-replicas}",
            topicSuffixingStrategy = TopicSuffixingStrategy.SUFFIX_WITH_INDEX_VALUE,
            exclude = {UnreadableEventException.class, NoContactException.class},
            traversingCauses = "true")
    @KafkaListener(topics = "${paylink.notifications.topic}", groupId = GROUP)
    public void onEvent(ConsumerRecord<String, String> record) {
        withCorrelationId(record.headers(), () -> notifier.handle(TransferEvent.parse(record.value())));
    }

    /** Counts and logs the dead letter; the record stays on the topic for {@link DeadLetterReplay}. */
    @DltHandler
    public void onDeadLetter(ConsumerRecord<String, String> record) {
        meters.counter("paylink.notifications.dead_letters").increment();
        withCorrelationId(record.headers(), () -> log.error("Transfer event for transfer {} dead-lettered at {}-{}@{}: {}",
                record.key(), record.topic(), record.partition(), record.offset(),
                header(record.headers(), KafkaHeaders.EXCEPTION_MESSAGE)));
    }

    static void withCorrelationId(Headers headers, Runnable work) {
        String correlationId = header(headers, CorrelationId.HEADER);
        if (correlationId != null) {
            MDC.put(CorrelationId.MDC_KEY, correlationId);
        }
        try {
            work.run();
        } finally {
            MDC.remove(CorrelationId.MDC_KEY);
        }
    }

    static @Nullable String header(Headers headers, String name) {
        Header header = headers.lastHeader(name);
        return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }
}
