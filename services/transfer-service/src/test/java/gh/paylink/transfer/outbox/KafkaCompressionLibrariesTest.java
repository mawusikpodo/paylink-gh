package gh.paylink.transfer.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.apache.kafka.common.compress.Compression;
import org.apache.kafka.common.record.internal.MemoryRecords;
import org.apache.kafka.common.record.internal.Record;
import org.apache.kafka.common.record.internal.SimpleRecord;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The parent POM overrides lz4-java and snappy-java over kafka-clients' own versions, to close high
 * CVEs (#84, docs/security.md). This proves kafka-clients still compresses and reads back a record
 * batch with each, so a consumer would not fail on a compressed batch. snappy-java loads a native
 * library, which is what most often breaks. Kafka's record classes are internal: if this stops
 * compiling after a Kafka upgrade, check whether the overrides are still needed.
 */
class KafkaCompressionLibrariesTest {

    @ParameterizedTest
    @ValueSource(strings = {"lz4", "snappy"})
    void kafkaCompressesAndReadsBackABatchWithTheOverriddenLibrary(String codec) {
        MemoryRecords batch = MemoryRecords.withRecords(Compression.of(codec).build(),
                new SimpleRecord("transfer-1".getBytes(StandardCharsets.UTF_8),
                        "{\"status\":\"COMPLETED\"}".repeat(50).getBytes(StandardCharsets.UTF_8)),
                new SimpleRecord("transfer-2".getBytes(StandardCharsets.UTF_8),
                        "{\"status\":\"REVERSED\"}".getBytes(StandardCharsets.UTF_8)));

        List<String> values = new ArrayList<>();
        for (Record record : batch.records()) {
            values.add(StandardCharsets.UTF_8.decode(record.value()).toString());
        }

        assertThat(batch.sizeInBytes()).isLessThan(50 * "{\"status\":\"COMPLETED\"}".length());
        assertThat(values).containsExactly("{\"status\":\"COMPLETED\"}".repeat(50), "{\"status\":\"REVERSED\"}");
    }
}
