package gh.paylink.transfer.outbox;

import gh.paylink.common.correlation.CorrelationId;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Sends unsent outbox rows to Kafka, oldest first, keyed by transfer id, then marks them sent (#56).
 *
 * <ul>
 *   <li>One instance at a time: each round holds a Postgres advisory lock for its transaction, so two
 *       instances never send the same rows in parallel or out of order.</li>
 *   <li>A round stops at the first row Kafka does not acknowledge. That row and every later one wait
 *       for the next round, so a transfer's events never overtake each other.</li>
 *   <li>At least once: a crash between Kafka's acknowledgement and the commit sends rows again.
 *       Consumers drop repeats by {@code eventId}.</li>
 *   <li>Kafka is not needed for transfers: while it is down, rows wait here.</li>
 * </ul>
 *
 * Metrics: {@code paylink.outbox.published}, {@code paylink.outbox.send.failures},
 * {@code paylink.outbox.pending} (rows waiting) and {@code paylink.outbox.oldest.age} (seconds the
 * oldest has waited). Runbook: docs/runbooks/kafka-outage.md.
 */
@Component
public class OutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);

    /** Advisory lock key for the publisher: "outbox" as a number, unique within transfer_db. */
    static final long LOCK_KEY = 0x6f7574626f78L;

    record Row(long id, UUID aggregateId, String topic, String payload, @Nullable String correlationId) {
    }

    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final KafkaTemplate<String, String> kafka;
    private final KafkaAdmin admin;
    private final OutboxProperties properties;
    private final Clock clock;
    private final Counter published;
    private final Counter failures;

    private volatile boolean topicReady;
    private volatile boolean kafkaHealthy = true;

    public OutboxPublisher(JdbcClient jdbc, TransactionTemplate transaction, KafkaTemplate<String, String> kafka,
                           KafkaAdmin admin, OutboxProperties properties, Clock clock, MeterRegistry meters) {
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.kafka = kafka;
        this.admin = admin;
        this.properties = properties;
        this.clock = clock;
        this.published = meters.counter("paylink.outbox.published");
        this.failures = meters.counter("paylink.outbox.send.failures");
        Gauge.builder("paylink.outbox.pending", this, OutboxPublisher::pending)
                .description("Outbox rows not yet sent to Kafka").register(meters);
        Gauge.builder("paylink.outbox.oldest.age", this, OutboxPublisher::oldestAgeSeconds)
                .description("Seconds the oldest unsent outbox row has waited").baseUnit("seconds").register(meters);
    }

    @Scheduled(fixedDelayString = "${paylink.outbox.poll-interval}")
    public void publishPending() {
        int sent;
        do {
            sent = publishBatch();
        } while (sent == properties.batchSize());
    }

    /** One round: up to {@code batchSize} rows. Returns how many were sent. */
    public int publishBatch() {
        if (!topicReady && !createTopic()) {
            return 0;
        }
        Integer sent = transaction.execute(status -> {
            boolean locked = jdbc.sql("SELECT pg_try_advisory_xact_lock(:key)").param("key", LOCK_KEY)
                    .query(Boolean.class).single();
            if (!locked) {
                return 0;
            }
            List<Row> rows = jdbc.sql("""
                            SELECT id, aggregate_id, topic, payload::text AS payload, correlation_id
                            FROM outbox WHERE sent_at IS NULL ORDER BY id LIMIT :limit""")
                    .param("limit", properties.batchSize())
                    .query(Row.class).list();
            List<Long> done = new ArrayList<>();
            for (Row row : rows) {
                if (!send(row)) {
                    break;
                }
                done.add(row.id());
            }
            if (!done.isEmpty()) {
                jdbc.sql("UPDATE outbox SET sent_at = :now WHERE id IN (:ids)")
                        .param("now", Timestamp.from(clock.instant()))
                        .param("ids", done)
                        .update();
            }
            return done.size();
        });
        return sent == null ? 0 : sent;
    }

    /** Deletes sent rows past their retention. Safe on every instance: one statement. */
    @Scheduled(fixedDelayString = "${paylink.outbox.cleanup-interval}",
            initialDelayString = "${paylink.outbox.cleanup-interval}")
    public int removeSent() {
        int removed = jdbc.sql("DELETE FROM outbox WHERE sent_at < :before")
                .param("before", Timestamp.from(clock.instant().minus(properties.retention())))
                .update();
        if (removed > 0) {
            log.info("Removed {} sent outbox rows", removed);
        }
        return removed;
    }

    private boolean send(Row row) {
        ProducerRecord<String, String> record = new ProducerRecord<>(row.topic(), row.aggregateId().toString(),
                row.payload());
        if (row.correlationId() != null) {
            record.headers().add(CorrelationId.HEADER, row.correlationId().getBytes(StandardCharsets.UTF_8));
            MDC.put(CorrelationId.MDC_KEY, row.correlationId());
        }
        try {
            kafka.send(record).get(properties.sendTimeout().toMillis(), TimeUnit.MILLISECONDS);
            published.increment();
            if (!kafkaHealthy) {
                kafkaHealthy = true;
                log.info("Kafka takes transfer events again; sending the outbox");
            }
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException | TimeoutException | RuntimeException e) {
            failures.increment();
            if (kafkaHealthy) {
                kafkaHealthy = false;
                log.warn("Kafka did not take outbox row {} ({}); transfer events wait in the outbox", row.id(),
                        rootCause(e));
            }
            return false;
        } finally {
            MDC.remove(CorrelationId.MDC_KEY);
        }
    }

    private static String rootCause(Throwable e) {
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root.toString();
    }

    /** Creates the topic if it is missing; false while Kafka cannot be reached. */
    private boolean createTopic() {
        try {
            admin.createOrModifyTopics(new NewTopic(properties.topic(), properties.partitions(), properties.replicas()));
            topicReady = true;
            return true;
        } catch (RuntimeException e) {
            if (kafkaHealthy) {
                kafkaHealthy = false;
                log.warn("Kafka unavailable, topic {} not checked; transfer events wait in the outbox: {}",
                        properties.topic(), e.toString());
            }
            return false;
        }
    }

    private long pending() {
        return jdbc.sql("SELECT count(*) FROM outbox WHERE sent_at IS NULL").query(Long.class).single();
    }

    private double oldestAgeSeconds() {
        Timestamp oldest = jdbc.sql("SELECT min(created_at) FROM outbox WHERE sent_at IS NULL")
                .query(Timestamp.class).optional().orElse(null);
        return oldest == null ? 0 : Math.max(0, clock.millis() - oldest.getTime()) / 1000.0;
    }
}
