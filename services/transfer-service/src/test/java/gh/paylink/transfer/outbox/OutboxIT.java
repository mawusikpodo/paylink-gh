package gh.paylink.transfer.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import gh.paylink.common.correlation.CorrelationId;
import gh.paylink.transfer.Containers;
import gh.paylink.transfer.IntegrationTest;
import gh.paylink.transfer.domain.Transfer;
import gh.paylink.transfer.domain.TransferRepository;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.StringDeserializer;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * #56: each transfer state change is an outbox row written with the change, and reaches the Kafka
 * topic {@code transfer-events} in order, keyed by transfer id, with the correlation ID as a header.
 * While Kafka is down, transfers still work and their events wait.
 */
@AutoConfigureMockMvc
class OutboxIT extends IntegrationTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private OutboxPublisher publisher;

    @Autowired
    private TransferRepository transfers;

    @Autowired
    private TransactionTemplate transaction;

    @Autowired
    private MeterRegistry meters;

    private final UUID amaLogin = UUID.randomUUID();
    private KafkaConsumer<String, String> consumer;

    @BeforeEach
    void consumer() {
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, Containers.KAFKA.getBootstrapServers());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "outbox-it-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        consumer = new KafkaConsumer<>(props);
        consumer.subscribe(List.of("transfer-events"));
    }

    @AfterEach
    void close() {
        consumer.close();
        if (Containers.KAFKA.getDockerClient().inspectContainerCmd(Containers.KAFKA.getContainerId()).exec()
                .getState().getPaused()) {
            Containers.KAFKA.getDockerClient().unpauseContainerCmd(Containers.KAFKA.getContainerId()).exec();
        }
    }

    @Test
    void eachStatusChangeReachesKafkaInOrderKeyedByTransferWithTheCorrelationId() {
        UUID ama = accounts.newWallet(amaLogin, "100.00");
        UUID kofi = accounts.newWallet();
        String correlationId = "outbox-" + UUID.randomUUID();

        String id = walletTransfer(ama, kofi, "25.00", correlationId);

        assertThat(statuses(id)).containsExactly("PENDING", "DEBITED", "SENT", "COMPLETED");
        List<ConsumerRecord<String, String>> received = receive(List.of(id), 4);
        assertThat(received).allSatisfy(record -> {
            assertThat(record.key()).isEqualTo(id);
            assertThat(header(record, CorrelationId.HEADER)).isEqualTo(correlationId);
        });
        List<JsonNode> events = received.stream().map(r -> JSON.readTree(r.value())).toList();
        assertThat(events).extracting(e -> e.get("status").asString())
                .containsExactly("PENDING", "DEBITED", "SENT", "COMPLETED");
        assertThat(events).extracting(e -> e.get("previousStatus").isNull() ? null : e.get("previousStatus").asString())
                .containsExactly(null, "PENDING", "DEBITED", "SENT");
        assertThat(events.getLast().get("amount").asString()).isEqualTo("25.00");
        assertThat(events.getLast().get("sourceAccountId").asString()).isEqualTo(ama.toString());
        assertThat(events).extracting(e -> e.get("eventId").asString()).containsExactlyElementsOf(eventIds(id));
        assertThat(events.getLast().get("destinationAccountId").asString()).isEqualTo(kofi.toString());
        awaitTrue(() -> unsent(id) == 0, "rows marked sent");
    }

    @Test
    void aRefusedTransferEmitsPendingThenFailed() {
        UUID ama = accounts.newWallet(amaLogin, "5.00");

        String id = walletTransfer(ama, accounts.newWallet(), "50.00", "outbox-" + UUID.randomUUID());

        assertThat(statuses(id)).containsExactly("PENDING", "FAILED");
        assertThat(receive(List.of(id), 2)).extracting(r -> JSON.readTree(r.value()).get("status").asString())
                .containsExactly("PENDING", "FAILED");
    }

    @Test
    void whileKafkaIsDownTransfersCompleteAndEventsWaitThenGoOutInOrder() {
        UUID ama = accounts.newWallet(amaLogin, "100.00");
        UUID kofi = accounts.newWallet();
        Containers.KAFKA.getDockerClient().pauseContainerCmd(Containers.KAFKA.getContainerId()).exec();

        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            ids.add(walletTransfer(ama, kofi, "10.00", "outbox-" + UUID.randomUUID()));
        }
        sleep(Duration.ofSeconds(4)); // longer than a send's timeout: at least one round has failed
        assertThat(ids).allSatisfy(id -> assertThat(unsent(id)).as("waiting in the outbox").isEqualTo(4));
        // What an alert watches (Phase 5): the backlog and how long its oldest row has waited.
        assertThat(gauge("paylink.outbox.pending")).isGreaterThanOrEqualTo(12);
        assertThat(gauge("paylink.outbox.oldest.age")).isGreaterThanOrEqualTo(3);

        Containers.KAFKA.getDockerClient().unpauseContainerCmd(Containers.KAFKA.getContainerId()).exec();

        // A send that timed out during the outage may still have reached Kafka, so an event can arrive
        // twice (at least once). A consumer drops repeats by eventId; what it then sees is in order.
        List<ConsumerRecord<String, String>> received = withoutRepeats(receive(ids, 12));
        Map<String, List<String>> byTransfer = received.stream().collect(Collectors.groupingBy(ConsumerRecord::key,
                Collectors.mapping(r -> JSON.readTree(r.value()).get("status").asString(), Collectors.toList())));
        assertThat(ids).allSatisfy(id -> assertThat(byTransfer.get(id))
                .as("transfer %s's events, in order", id)
                .containsExactly("PENDING", "DEBITED", "SENT", "COMPLETED"));
        awaitTrue(() -> ids.stream().allMatch(id -> unsent(id) == 0), "rows marked sent");
        awaitTrue(() -> gauge("paylink.outbox.pending") == 0 && gauge("paylink.outbox.oldest.age") == 0,
                "the backlog gauges back to zero");
    }

    @Test
    void oneInstanceSendsAtATime() throws SQLException {
        UUID ama = accounts.newWallet(amaLogin, "100.00");
        try (Connection other = DriverManager.getConnection(Containers.POSTGRES.getJdbcUrl(),
                Containers.POSTGRES.getUsername(), Containers.POSTGRES.getPassword())) {
            // Another instance's publisher holds the lock.
            other.createStatement().execute("SELECT pg_advisory_lock(" + OutboxPublisher.LOCK_KEY + ")");

            String id = walletTransfer(ama, accounts.newWallet(), "1.00", "outbox-" + UUID.randomUUID());

            assertThat(publisher.publishBatch()).isZero();
            assertThat(unsent(id)).isEqualTo(4);

            other.createStatement().execute("SELECT pg_advisory_unlock(" + OutboxPublisher.LOCK_KEY + ")");
            awaitTrue(() -> unsent(id) == 0, "sent once the lock is free");
        }
    }

    @Test
    void aChangeThatRollsBackLeavesNoEvent() {
        Transfer transfer = Transfer.walletToWallet(UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("1.00"), null);

        transaction.executeWithoutResult(status -> {
            transfers.save(transfer);
            status.setRollbackOnly();
        });

        assertThat(transfers.findById(transfer.getId())).isEmpty();
        assertThat(statuses(transfer.getId().toString())).isEmpty();
    }

    @Test
    void sentRowsPastSevenDaysAreRemovedAndUnsentOnesKept() {
        String id = walletTransfer(accounts.newWallet(amaLogin, "10.00"), accounts.newWallet(), "1.00",
                "outbox-" + UUID.randomUUID());
        awaitTrue(() -> unsent(id) == 0, "rows marked sent");
        jdbc.sql("UPDATE outbox SET sent_at = :old WHERE aggregate_id = :id AND event_type = 'TransferStatusChanged' "
                        + "AND payload->>'status' IN ('PENDING', 'DEBITED')")
                .param("old", Timestamp.from(Instant.now().minus(Duration.ofDays(8))))
                .param("id", UUID.fromString(id)).update();
        jdbc.sql("UPDATE outbox SET sent_at = NULL WHERE aggregate_id = :id AND payload->>'status' = 'COMPLETED'")
                .param("id", UUID.fromString(id)).update();
        UUID unsentLongAgo = jdbc.sql("SELECT event_id FROM outbox WHERE aggregate_id = :id AND payload->>'status' = 'COMPLETED'")
                .param("id", UUID.fromString(id)).query(UUID.class).single();
        jdbc.sql("UPDATE outbox SET created_at = :old WHERE event_id = :e")
                .param("old", Timestamp.from(Instant.now().minus(Duration.ofDays(30)))).param("e", unsentLongAgo).update();

        assertThat(publisher.removeSent()).isGreaterThanOrEqualTo(2);

        assertThat(statuses(id)).doesNotContain("PENDING", "DEBITED").contains("SENT");
        // The unsent one is never deleted, whatever its age; the publisher sends it.
        awaitTrue(() -> statuses(id).contains("COMPLETED") && unsent(id) == 0, "the old unsent row is sent, not deleted");
    }

    private String walletTransfer(UUID source, UUID destination, String amount, String correlationId) {
        MvcTestResult result = mvc.post().uri("/transfers")
                .header(CorrelationId.HEADER, correlationId)
                .header("Authorization", "Bearer " + TOKENS.customer(amaLogin))
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"sourceAccountId": "%s", "destinationAccountId": "%s", "amount": %s}"""
                        .formatted(source, destination, amount))
                .exchange();
        assertThat(result.getResponse().getStatus()).isIn(201, 422);
        JsonNode body = JSON.readTree(result.getResponse().getContentAsByteArray());
        // 201 carries the transfer; a refusal (422) is a problem naming it.
        return (body.has("id") ? body.get("id") : body.get("transferId")).asString();
    }

    private List<String> statuses(String transferId) {
        return jdbc.sql("SELECT payload->>'status' FROM outbox WHERE aggregate_id = :id ORDER BY id")
                .param("id", UUID.fromString(transferId)).query(String.class).list();
    }

    private List<String> eventIds(String transferId) {
        return jdbc.sql("SELECT event_id::text FROM outbox WHERE aggregate_id = :id ORDER BY id")
                .param("id", UUID.fromString(transferId)).query(String.class).list();
    }

    private long unsent(String transferId) {
        return jdbc.sql("SELECT count(*) FROM outbox WHERE aggregate_id = :id AND sent_at IS NULL")
                .param("id", UUID.fromString(transferId)).query(Long.class).single();
    }

    /**
     * Records for these transfers in the order Kafka delivered them, repeats included, once {@code count}
     * different events have arrived.
     */
    private List<ConsumerRecord<String, String>> receive(List<String> transferIds, int count) {
        List<ConsumerRecord<String, String>> received = new ArrayList<>();
        Instant deadline = Instant.now().plus(Duration.ofSeconds(30));
        while (withoutRepeats(received).size() < count && Instant.now().isBefore(deadline)) {
            consumer.poll(Duration.ofMillis(500)).forEach(record -> {
                if (transferIds.contains(record.key())) {
                    received.add(record);
                }
            });
        }
        assertThat(withoutRepeats(received)).as("events received for %s", transferIds).hasSize(count);
        return received;
    }

    /** What an idempotent consumer keeps: the first delivery of each eventId. */
    private static List<ConsumerRecord<String, String>> withoutRepeats(List<ConsumerRecord<String, String>> records) {
        java.util.Set<String> seen = new java.util.HashSet<>();
        return records.stream().filter(r -> seen.add(JSON.readTree(r.value()).get("eventId").asString())).toList();
    }

    private static String header(ConsumerRecord<String, String> record, String name) {
        Header header = record.headers().lastHeader(name);
        return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }

    private double gauge(String name) {
        return meters.get(name).gauge().value();
    }

    private static void awaitTrue(BooleanSupplier condition, String what) {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(30));
        while (!condition.getAsBoolean()) {
            assertThat(Instant.now()).as(what).isBefore(deadline);
            sleep(Duration.ofMillis(200));
        }
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
