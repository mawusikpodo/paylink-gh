package gh.paylink.notification.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import gh.paylink.notification.Containers;
import gh.paylink.notification.IntegrationTest;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.web.client.RestClient;

/**
 * #57: what cannot be handled goes to the dead-letter topic, straight away when a retry cannot help and after
 * the retry topics when account-service is down; the replay tool sends it once the cause is fixed. The only
 * test that makes dead letters, so the counts are exact.
 */
class DeadLetterIT extends IntegrationTest {

    private static final String DLT = "transfer-events-dlt";

    @Autowired
    private MeterRegistry meters;

    @Value("${local.management.port}")
    private int managementPort;

    @Test
    void deadLettersWaitUntilTheReplayAndThoseThatStillFailWaitForTheNextOne() throws Exception {
        Wallet ama = newWallet();
        UUID unreadable = UUID.randomUUID();
        UUID noCustomer = UUID.randomUUID();
        UUID whileDown = UUID.randomUUID();

        // A retry cannot fix these two: no retry topic, straight to the dead-letter topic.
        publish(unreadable, "{\"eventType\": \"TransferStatusChanged\", \"schemaVersion\": 99}");
        publish(noCustomer, event(UUID.randomUUID(), noCustomer, "MOMO", "COMPLETED", UUID.randomUUID(), null,
                Instant.now()));
        Map<String, ConsumerRecord<String, String>> dead = awaitDeadLetters(List.of(unreadable, noCustomer));
        assertThat(header(dead.get(unreadable.toString()), "kafka_original-topic")).isEqualTo("transfer-events");
        assertThat(attemptsMade(dead.get(noCustomer.toString()))).as("not retried").isOne();
        assertThat(header(dead.get(noCustomer.toString()), "kafka_original-topic")).isEqualTo("transfer-events");
        assertThat(exceptions(dead.get(noCustomer.toString()))).contains("NoContactException");

        // account-service stops answering: the retry topics, then the dead-letter topic.
        var docker = Containers.ACCOUNT_SERVICE.getDockerClient();
        String accountService = Containers.ACCOUNT_SERVICE.getContainerId();
        docker.pauseContainerCmd(accountService).exec();
        try {
            publish(whileDown, event(UUID.randomUUID(), whileDown, "MOMO", "COMPLETED", ama.id(), null, Instant.now()));
            ConsumerRecord<String, String> down = awaitDeadLetters(List.of(whileDown)).get(whileDown.toString());
            assertThat(exceptions(down)).contains("ContactUnavailableException");
            assertThat(header(down, "kafka_original-topic")).isEqualTo("transfer-events");
            assertThat(attemptsMade(down)).as("the first try and three retries").isEqualTo(4);
            assertThat(sms(whileDown)).isEmpty();
        } finally {
            docker.unpauseContainerCmd(accountService).exec();
        }
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(
                meters.counter("paylink.notifications.dead_letters").count()).isEqualTo(3));

        // The replay tool: GET counts, POST handles them again.
        assertThat(waiting()).isEqualTo(3);
        assertThat(replay()).containsEntry("replayed", 1).containsEntry("failed", 2);
        assertThat(sms(whileDown)).extracting(Sms::kind).containsExactly("SENT");
        assertThat(waiting()).as("the two that failed again, written back").isEqualTo(2);

        assertThat(replay()).containsEntry("replayed", 0).containsEntry("failed", 2);
        assertThat(sms(whileDown)).as("not sent twice").hasSize(1);
    }

    private RestClient admin() {
        return RestClient.create("http://127.0.0.1:" + managementPort + "/admin/deadletters");
    }

    private long waiting() {
        return ((Number) admin().get().retrieve().body(Map.class).get("waiting")).longValue();
    }

    private Map<String, Object> replay() {
        return admin().post().retrieve().body(new ParameterizedTypeReference<>() {
        });
    }

    /** Reads the dead-letter topic from the start with a group of its own until every key is there. */
    private Map<String, ConsumerRecord<String, String>> awaitDeadLetters(List<UUID> keys) {
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, Containers.KAFKA.getBootstrapServers());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "dead-letter-it-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        Map<String, ConsumerRecord<String, String>> found = new java.util.HashMap<>();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props)) {
            consumer.subscribe(List.of(DLT));
            List<String> wanted = new ArrayList<>(keys.stream().map(UUID::toString).toList());
            long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
            while (!found.keySet().containsAll(wanted) && System.nanoTime() < deadline) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(500))) {
                    if (wanted.contains(record.key())) {
                        found.put(record.key(), record);
                    }
                }
            }
        }
        assertThat(found.keySet()).as("dead letters").containsAll(keys.stream().map(UUID::toString).toList());
        return found;
    }

    private static String header(ConsumerRecord<String, String> record, String name) {
        Header header = record.headers().lastHeader(name);
        return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }

    /** Spring Kafka's {@code retry_topic-attempts} holds the next attempt's number, a 4-byte int. */
    private static int attemptsMade(ConsumerRecord<String, String> record) {
        Header header = record.headers().lastHeader("retry_topic-attempts");
        return header == null ? 1 : java.nio.ByteBuffer.wrap(header.value()).getInt() - 1;
    }

    private static String exceptions(ConsumerRecord<String, String> record) {
        return header(record, "kafka_exception-fqcn") + " " + header(record, "kafka_exception-cause-fqcn");
    }
}
