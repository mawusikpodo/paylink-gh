package gh.paylink.notification.kafka;

import gh.paylink.notification.NotificationProperties;
import gh.paylink.notification.event.TransferEvent;
import gh.paylink.notification.service.Notifier;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

/**
 * Handles dead letters again, after their cause is fixed. Reads the dead-letter topic from where the last
 * replay stopped (its own consumer group) up to the end it had when the replay began. Each event goes through
 * {@link Notifier} as if new; one that fails again is written back to the end of the dead-letter topic for
 * the next replay. Done in place, not by publishing to {@code transfer-events}, so other consumers of that
 * topic never see an event twice.
 */
@Component
public class DeadLetterReplay {

    public static final String GROUP = "notification-service-replay";

    private static final Logger log = LoggerFactory.getLogger(DeadLetterReplay.class);
    private static final Duration POLL = Duration.ofMillis(500);
    private static final Duration GIVE_UP = Duration.ofSeconds(30);

    /** {@code replayed}: handled now (sent, or nothing to send); {@code failed}: back on the dead-letter topic. */
    public record Result(int replayed, int failed) {
    }

    private final ConsumerFactory<String, String> consumers;
    private final KafkaTemplate<String, String> kafka;
    private final Notifier notifier;
    private final String topic;

    public DeadLetterReplay(ConsumerFactory<String, String> consumers, KafkaTemplate<String, String> kafka,
                            Notifier notifier, NotificationProperties properties) {
        this.consumers = consumers;
        this.kafka = kafka;
        this.notifier = notifier;
        this.topic = properties.deadLetterTopic();
    }

    /** Dead letters no replay has handled yet. */
    public synchronized long waiting() {
        try (Consumer<String, String> consumer = consumer()) {
            List<TopicPartition> partitions = partitions(consumer);
            Map<TopicPartition, Long> start = start(consumer, partitions);
            Map<TopicPartition, Long> end = consumer.endOffsets(partitions);
            return partitions.stream().mapToLong(p -> end.get(p) - start.get(p)).sum();
        }
    }

    public synchronized Result replay() {
        try (Consumer<String, String> consumer = consumer()) {
            List<TopicPartition> partitions = partitions(consumer);
            if (partitions.isEmpty()) {
                return new Result(0, 0);
            }
            consumer.assign(partitions);
            Map<TopicPartition, Long> end = consumer.endOffsets(partitions);
            start(consumer, partitions).forEach(consumer::seek);
            int replayed = 0;
            int failed = 0;
            long deadline = System.nanoTime() + GIVE_UP.toNanos();
            while (!reachedEnd(consumer, partitions, end)) {
                if (System.nanoTime() > deadline) {
                    log.warn("Dead-letter replay stopped after {}; the rest waits for the next one", GIVE_UP);
                    break;
                }
                for (ConsumerRecord<String, String> record : consumer.poll(POLL)) {
                    TopicPartition partition = new TopicPartition(record.topic(), record.partition());
                    if (record.offset() >= end.get(partition)) {
                        continue; // written after the replay began (a failure of this replay among them)
                    }
                    if (replayOne(record)) {
                        replayed++;
                    } else {
                        failed++;
                    }
                }
            }
            Map<TopicPartition, OffsetAndMetadata> done = new HashMap<>();
            for (TopicPartition partition : partitions) {
                done.put(partition, new OffsetAndMetadata(Math.min(consumer.position(partition), end.get(partition))));
            }
            consumer.commitSync(done);
            log.info("Dead-letter replay: {} handled, {} failed again", replayed, failed);
            return new Result(replayed, failed);
        }
    }

    private boolean replayOne(ConsumerRecord<String, String> record) {
        try {
            TransferEventListener.withCorrelationId(record.headers(),
                    () -> notifier.handle(TransferEvent.parse(record.value())));
            return true;
        } catch (RuntimeException e) {
            log.warn("Dead letter {}-{}@{} for transfer {} failed again: {}", record.topic(), record.partition(),
                    record.offset(), record.key(), e.toString());
            try {
                kafka.send(new ProducerRecord<>(topic, null, record.key(), record.value(), record.headers()))
                        .get(10, TimeUnit.SECONDS);
            } catch (Exception sendFailure) {
                throw new IllegalStateException("Could not write dead letter " + record.offset()
                        + " back; the replay stops there and the next one starts from it", sendFailure);
            }
            return false;
        }
    }

    private Consumer<String, String> consumer() {
        Properties overrides = new Properties();
        overrides.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        overrides.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, "100");
        return consumers.createConsumer(GROUP, null, "-replay", overrides);
    }

    private List<TopicPartition> partitions(Consumer<String, String> consumer) {
        List<PartitionInfo> infos = consumer.partitionsFor(topic);
        return infos == null ? List.of() : infos.stream().map(i -> new TopicPartition(topic, i.partition())).toList();
    }

    /** Where the last replay stopped, or the beginning of the topic. */
    private static Map<TopicPartition, Long> start(Consumer<String, String> consumer, List<TopicPartition> partitions) {
        Map<TopicPartition, OffsetAndMetadata> committed = consumer.committed(Set.copyOf(partitions));
        Map<TopicPartition, Long> beginning = consumer.beginningOffsets(partitions);
        Map<TopicPartition, Long> start = new HashMap<>();
        for (TopicPartition partition : partitions) {
            OffsetAndMetadata offset = committed.get(partition);
            start.put(partition, offset == null ? beginning.get(partition)
                    : Math.max(offset.offset(), beginning.get(partition)));
        }
        return start;
    }

    private static boolean reachedEnd(Consumer<String, String> consumer, List<TopicPartition> partitions,
                                      Map<TopicPartition, Long> end) {
        return partitions.stream().allMatch(p -> consumer.position(p) >= end.get(p));
    }
}
